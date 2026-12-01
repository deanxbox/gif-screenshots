package io.github.dean.gifscreenshots.gametest;

import io.github.dean.gifscreenshots.Config;
import io.github.dean.gifscreenshots.GifRecorder;
import io.github.dean.gifscreenshots.OutputFormat;
import java.io.File;
import java.util.EnumSet;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;

/** Real client: records 1 s as GIF + WebP + AVIF on CPU through the production recorder and checks the files and cleanup. */
public final class GifScreenshotsTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		Config c = Config.INSTANCE;
		c.seconds = 1; c.fps = 10; c.width = 320; c.device = -1; c.indicator = true;
		c.formats = EnumSet.of(OutputFormat.GIF, OutputFormat.WEBP, OutputFormat.AVIF);
		c.clamp();
		try (var world = context.worldBuilder().create()) {
			context.waitTicks(40);
			context.runOnClient(GifRecorder::start);
			File dir = context.computeOnClient(mc -> new File(mc.gameDirectory, "screenshots"));
			long deadline = System.currentTimeMillis() + 120_000;
			while (System.currentTimeMillis() < deadline) {
				context.waitTicks(20);
				if (!context.computeOnClient(mc -> GifRecorder.isRecording()) && GifRecorder.processingFormats() == null
					&& count(dir) >= 3) break;
			}
			context.takeScreenshot("gif_screenshots_hud");
			for (String ext : new String[] {"gif", "webp", "avif"}) {
				File[] f = dir.listFiles((x, n) -> n.endsWith("." + ext));
				if (f == null || f.length != 1 || f[0].length() < 100)
					throw new AssertionError("missing/empty ." + ext + " output in " + dir);
			}
			if (GifRecorder.processingFormats() != null) throw new AssertionError("export still running");
		}
	}

	private static int count(File dir) {
		File[] f = dir.listFiles((x, n) -> n.endsWith(".gif") || n.endsWith(".webp") || n.endsWith(".avif"));
		return f == null ? 0 : f.length;
	}
}

