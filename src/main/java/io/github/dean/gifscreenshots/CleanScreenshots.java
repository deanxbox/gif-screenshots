package io.github.dean.gifscreenshots;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import java.util.ArrayDeque;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;

/** Render-thread screenshot requests wait for the next clean GUI pass, not a second world render. */
public final class CleanScreenshots {
	private static final ArrayDeque<Runnable> pending = new ArrayDeque<>();
	private static boolean cleanPhase, badgesPresent, worldPass;

	private CleanScreenshots() {}

	public static boolean defer(RenderTarget target, int downscale, Consumer<NativeImage> callback) {
		if (!RenderSystem.isOnRenderThread() || cleanPhase || worldPass || !badgesPresent
				|| target != Minecraft.getInstance().gameRenderer.mainRenderTarget()) return false;
		// Leave invalid requests to vanilla so their synchronous validation/error behaviour is unchanged.
		if (downscale < 1 || target.width % downscale != 0 || target.height % downscale != 0
				|| target.getColorTexture() == null) return false;
		pending.add(() -> Screenshot.takeScreenshot(target, downscale, callback));
		return true;
	}

	/** Mid-render captures (world thumbnails, other mods) see this frame's own pixels, so they are never deferred. */
	public static void frameStarted() { worldPass = true; }

	public static void frameEnded() { worldPass = false; }

	public static void captureBeforeBadges(Runnable recordingCapture) {
		worldPass = false;
		badgesPresent = false;
		cleanPhase = true;
		try {
			recordingCapture.run();
			while (!pending.isEmpty()) {
				try { pending.removeFirst().run(); }
				catch (RuntimeException failure) { GifScreenshotsClient.LOGGER.warn("Could not capture clean screenshot", failure); }
			}
		} finally {
			cleanPhase = false;
		}
	}

	public static void badgesDrawn() { badgesPresent = true; }

	public static void clearPending() {
		if (!pending.isEmpty()) GifScreenshotsClient.LOGGER.warn("Dropping {} pending screenshot(s) at shutdown", pending.size());
		pending.clear();
		badgesPresent = false;
	}
}
