"""Exercise the real coordinator with a fake framebuffer; not Minecraft visual proof."""
import json
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "src/main/java/io/github/dean/gifscreenshots"
files = {
    "com/mojang/blaze3d/pipeline/RenderTarget.java": """
package com.mojang.blaze3d.pipeline;
public class RenderTarget {
    public int width=100, height=100;
    public boolean badges;
    public Object texture=new Object();
    public Object getColorTexture() { return texture; }
}""",
    "com/mojang/blaze3d/platform/NativeImage.java": """
package com.mojang.blaze3d.platform;
public record NativeImage(boolean badges, int downscale) {}""",
    "com/mojang/blaze3d/systems/RenderSystem.java": """
package com.mojang.blaze3d.systems;
public class RenderSystem {
    public static boolean renderThread=true;
    public static boolean isOnRenderThread() { return renderThread; }
}""",
    "net/minecraft/client/Minecraft.java": """
package net.minecraft.client;
import com.mojang.blaze3d.pipeline.RenderTarget;
public class Minecraft {
    static final Minecraft INSTANCE=new Minecraft();
    public Renderer gameRenderer=new Renderer();
    public static Minecraft getInstance() { return INSTANCE; }
    public RenderTarget getMainRenderTarget() { return gameRenderer.target; }
    public static class Renderer {
        final RenderTarget target=new RenderTarget();
        public RenderTarget mainRenderTarget() { return target; }
    }
}""",
    "net/minecraft/client/Screenshot.java": """
package net.minecraft.client;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import io.github.dean.gifscreenshots.CleanScreenshots;
import java.util.function.Consumer;
public class Screenshot {
    public static void takeScreenshot(RenderTarget t,int d,Consumer<NativeImage> c) {
        if (CleanScreenshots.defer(t,d,c)) return;
        if (d<1 || t.width%d!=0 || t.height%d!=0 || t.getColorTexture()==null)
            throw new IllegalArgumentException();
        c.accept(new NativeImage(t.badges,d));
    }
}""",
    "io/github/dean/gifscreenshots/GifScreenshotsClient.java": """
package io.github.dean.gifscreenshots;
public class GifScreenshotsClient {
    public static final Logger LOGGER=new Logger();
    public static class Logger {
        public int warnings;
        public void warn(String s,RuntimeException e) { warnings++; }
        public void warn(String s,Object o) { }
    }
}""",
    "CleanScreenshotsCheck.java": """
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import io.github.dean.gifscreenshots.*;
import net.minecraft.client.*;
import java.util.*;
public class CleanScreenshotsCheck {
    static final RenderTarget target=Minecraft.getInstance().gameRenderer.mainRenderTarget();
    static final List<NativeImage> images=new ArrayList<>();
    static void check(boolean b) { if (!b) throw new AssertionError(); }
    static void badges() { target.badges=true; CleanScreenshots.badgesDrawn(); }
    static void capture() { Screenshot.takeScreenshot(target,1,images::add); }
    static void clean(Runnable recording) {
        target.badges=false;
        CleanScreenshots.captureBeforeBadges(recording);
    }
    public static void main(String[] args) {
        capture(); check(images.size()==1); images.clear();
        badges(); capture();
        Screenshot.takeScreenshot(target,2,images::add);
        check(images.isEmpty());
        clean(() -> capture());
        check(images.size()==3);
        check(images.stream().noneMatch(NativeImage::badges));
        check(images.get(2).downscale()==2);
        badges(); check(target.badges); images.clear();
        // Offscreen and off-thread requests retain their original immediate behaviour.
        check(!CleanScreenshots.defer(new RenderTarget(),1,images::add));
        RenderSystem.renderThread=false;
        check(!CleanScreenshots.defer(target,1,images::add));
        RenderSystem.renderThread=true;
        for (int d : new int[]{0,-1,3}) {
            try { Screenshot.takeScreenshot(target,d,images::add); throw new AssertionError(); }
            catch (IllegalArgumentException expected) {}
        }
        target.texture=null; check(!CleanScreenshots.defer(target,1,images::add));
        target.texture=new Object();
        // One failed request must not strand the next, even when recording has stopped.
        Screenshot.takeScreenshot(target,1,img -> { throw new IllegalStateException(); });
        capture(); clean(() -> {});
        check(images.size()==1 && !images.getFirst().badges());
        check(GifScreenshotsClient.LOGGER.warnings==1);
        images.clear(); badges(); capture(); CleanScreenshots.clearPending();
        clean(() -> {}); check(images.isEmpty());
        // Restore the reentrancy flag even when recording itself fails.
        try { clean(() -> { throw new IllegalStateException(); }); }
        catch (IllegalStateException expected) {}
        badges(); capture(); check(images.isEmpty()); clean(() -> {});
        check(images.size()==1 && !images.getFirst().badges());
        System.out.println("PASS clean screenshots: clean capture ordering, live badges, multiple callbacks, downscale, bypasses, validation, failure isolation and shutdown");
    }
}""",
}
files["io/github/dean/gifscreenshots/CleanScreenshots.java"] = (SOURCE / "CleanScreenshots.java").read_text()

# Guard the actual integration, not just the coordinator's standalone behaviour.
recorder = (SOURCE / "GifRecorder.java").read_text()
hook = recorder[recorder.index("public static void captureThenBadge("):recorder.index("public static void onFrame()")]
assert hook.index("CleanScreenshots.captureBeforeBadges(GifRecorder::onFrame)") < hook.index("return;")
assert hook.index("renderer.render(") < hook.index("CleanScreenshots.badgesDrawn();")
config = json.loads((ROOT / "src/main/resources/gif-screenshots.mixins.json").read_text())
assert "ScreenshotMixin" in config["client"]
assert "CleanScreenshots.clearPending();" in (SOURCE / "GifScreenshotsClient.java").read_text()

with tempfile.TemporaryDirectory(prefix="clean-screenshots-") as directory:
    paths = []
    for name, content in files.items():
        path = Path(directory) / name
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8")
        paths.append(str(path))
    subprocess.run(["javac", "-d", directory, *paths], check=True)
    subprocess.run(["java", "-cp", directory, "CleanScreenshotsCheck"], check=True)
