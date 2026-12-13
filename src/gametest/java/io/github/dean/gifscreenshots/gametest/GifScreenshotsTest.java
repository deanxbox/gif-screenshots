package io.github.dean.gifscreenshots.gametest;

import com.mojang.blaze3d.platform.NativeImage;
import io.github.dean.gifscreenshots.CleanScreenshots;
import io.github.dean.gifscreenshots.Config;
import io.github.dean.gifscreenshots.EncodingMode;
import io.github.dean.gifscreenshots.GifRecorder;
import io.github.dean.gifscreenshots.GpuDevices;
import io.github.dean.gifscreenshots.OutputEncoder;
import io.github.dean.gifscreenshots.OutputFormat;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import org.lwjgl.system.MemoryUtil;

/** Real-client checks of the production recorder: formats, readback end, ordering, shutdown, NVENC, clean screenshots, config. */
public final class GifScreenshotsTest implements FabricClientGameTest {
	private static final Set<String> tempBefore = tempMkvs();

	@Override
	public void runTest(ClientGameTestContext ctx) {
		Config c = Config.INSTANCE;
		defaults(c);
		configRecovery();
		try (var world = ctx.worldBuilder().create()) {
			ctx.waitTicks(40);
			File dir = ctx.computeOnClient(mc -> new File(mc.gameDirectory, "screenshots"));
			formatsAndFrames(ctx, dir);
			noOverwrite(ctx, dir);
			cleanScreenshots(ctx, dir);
			sequentialOrder(ctx, dir);
			nvenc(ctx, dir);
			if (System.getenv("GIF_SKIP_RESIZE") == null) resizeMidRecording(ctx, dir);
			shutdownDuringCapture(ctx, dir);
			shutdownDuringExport(ctx, dir);
		}
	}

	private static void defaults(Config c) {
		c.seconds = 1; c.fps = 10; c.width = 320; c.device = -1; c.indicator = true; c.corner = 1;
		c.sequentialExports = true; c.smartTarget = false; c.encodingMode = EncodingMode.BALANCED;
		c.formats = EnumSet.of(OutputFormat.GIF);
		c.clamp();
	}

	private static void formatsAndFrames(ClientGameTestContext ctx, File dir) {
		clear(dir);
		Config c = Config.INSTANCE;
		c.formats = EnumSet.of(OutputFormat.GIF, OutputFormat.WEBP, OutputFormat.AVIF);
		record(ctx);
		File gif = only(dir, "gif"), webp = only(dir, "webp"), avif = only(dir, "avif");
		int gifFrames = probe(gif, "stream=nb_read_frames", true);
		if (gifFrames < 9) throw new AssertionError("GIF dropped the tail: " + gifFrames + " frames at 10 fps for 1 s");
		long anmf = count(webp, "ANMF");
		if (anmf < 9) throw new AssertionError("WebP has " + anmf + " frames");
		if (probe(avif, "stream=width", false) != 320) throw new AssertionError("AVIF not 320 wide");
		if (!tempMkvs().equals(tempBefore)) throw new AssertionError("leaked temp files: " + tempMkvs());
		clear(dir);
	}

	private static void noOverwrite(ClientGameTestContext ctx, File dir) throws RuntimeException {
		clear(dir);
		Config.INSTANCE.formats = EnumSet.of(OutputFormat.GIF);
		var fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH.mm.ss");
		LocalDateTime now = LocalDateTime.now();
		Set<File> seeds = new HashSet<>();
		try {
			dir.mkdirs();
			for (int i = -2; i <= 40; i++) {
				File f = new File(dir, "gif_" + now.plusSeconds(i).format(fmt) + ".gif");
				Files.writeString(f.toPath(), "x");
				seeds.add(f);
			}
		} catch (java.io.IOException e) { throw new AssertionError(e); }
		record(ctx);
		for (File f : seeds) {
			try { if (!Files.readString(f.toPath()).equals("x")) throw new AssertionError("overwrote " + f); }
			catch (java.io.IOException e) { throw new AssertionError(e); }
		}
		File[] fresh = dir.listFiles(f -> f.getName().endsWith(".gif") && f.length() > 1);
		if (fresh == null || fresh.length != 1 || !fresh[0].getName().matches("gif_.*_\\d+\\.gif"))
			throw new AssertionError("expected one numbered new file, got " + java.util.Arrays.toString(fresh));
		clear(dir);
	}

	private static void cleanScreenshots(ClientGameTestContext ctx, File dir) {
		clear(dir);
		Config c = Config.INSTANCE;
		c.seconds = 6; c.formats = EnumSet.of(OutputFormat.GIF);
		ctx.runOnClient(GifRecorder::start);
		waitUntil(ctx, GifRecorder::isRecording, 90, "recording start");
		ctx.waitTicks(20); // badges drawn at least once
		// F2-style capture while badges are on screen must not contain the red REC square.
		int clean = shoot(ctx, false);
		// Positive control: a capture that bypasses deferral reads the real framebuffer, which does show the badge.
		int control = shoot(ctx, true);
		if (control <= 0) throw new AssertionError("control capture shows no REC badge: test cannot prove anything");
		if (clean != 0) throw new AssertionError("clean screenshot still contains " + clean + " badge pixels");
		waitIdle(ctx);
		c.seconds = 1;
		clear(dir);
	}

	private static int shoot(ClientGameTestContext ctx, boolean bypass) {
		var result = new AtomicInteger(-1);
		ctx.runOnClient(mc -> {
			if (bypass) CleanScreenshots.frameStarted(); // looks like a mid-render capture, so it is not deferred
			Screenshot.takeScreenshot(Minecraft.getInstance().gameRenderer.mainRenderTarget(), 1, img -> {
				try { result.set(red(img)); } finally { img.close(); }
			});
			if (bypass) CleanScreenshots.frameEnded();
		});
		waitUntil(ctx, () -> result.get() >= 0, 30, "screenshot callback");
		return result.get();
	}

	private static int red(NativeImage img) {
		ByteBuffer b = MemoryUtil.memByteBuffer(img.getPointer(), img.getWidth() * img.getHeight() * 4);
		int n = 0;
		for (int i = 0; i + 3 < b.capacity(); i += 4)
			if (Math.abs((b.get(i) & 0xFF) - 0xE0) <= 2 && Math.abs((b.get(i + 1) & 0xFF) - 0x20) <= 2 && Math.abs((b.get(i + 2) & 0xFF) - 0x20) <= 2) n++;
		return n;
	}

	private static void sequentialOrder(ClientGameTestContext ctx, File dir) {
		clear(dir);
		Config c = Config.INSTANCE;
		c.sequentialExports = true;
		// First recording: slow lossless AVIF export. Second: instant GIF. Sequential mode must publish them in capture order.
		c.seconds = 5; c.fps = 30; c.width = 1920; c.encodingMode = EncodingMode.LOSSLESS; c.formats = EnumSet.of(OutputFormat.AVIF);
		ctx.runOnClient(GifRecorder::start);
		waitUntil(ctx, GifRecorder::isRecording, 90, "first recording");
		waitUntil(ctx, () -> !GifRecorder.isRecording(), 60, "first capture end");
		c.seconds = 1; c.fps = 10; c.width = 320; c.encodingMode = EncodingMode.BALANCED; c.formats = EnumSet.of(OutputFormat.GIF);
		ctx.runOnClient(GifRecorder::start);
		waitUntil(ctx, GifRecorder::isRecording, 90, "second recording");
		waitUntil(ctx, () -> !GifRecorder.isRecording(), 60, "second capture end");
		long secondCaptureEnd = System.currentTimeMillis();
		waitIdle(ctx);
		File avif = only(dir, "avif"), gif = only(dir, "gif");
		if (avif.lastModified() < secondCaptureEnd) throw new AssertionError("fixture too fast: first export ended before the second capture, order is unproven");
		if (gif.lastModified() < avif.lastModified()) throw new AssertionError("second clip published before the first");
		clear(dir);
		c.encodingMode = EncodingMode.BALANCED; c.width = 320; c.fps = 10; c.seconds = 1;
	}

	private static void resizeMidRecording(ClientGameTestContext ctx, File dir) {
		clear(dir);
		Config c = Config.INSTANCE;
		defaults(c);
		c.seconds = 3; c.formats = EnumSet.of(OutputFormat.GIF);
		int[] before = ctx.computeOnClient(mc -> new int[] {mc.getWindow().getWidth(), mc.getWindow().getHeight()});
		ctx.runOnClient(GifRecorder::start);
		waitUntil(ctx, GifRecorder::isRecording, 90, "recording start");
		ctx.waitTicks(20);
		ctx.runOnClient(mc -> setSize(mc, before[0] / 2, before[1] / 2));
		ctx.waitTicks(10);
		int[] after = ctx.computeOnClient(mc -> new int[] {mc.getWindow().getWidth(), mc.getWindow().getHeight()});
		if (after[0] == before[0] && after[1] == before[1]) throw new AssertionError("window did not resize: " + after[0] + "x" + after[1]);
		try {
			waitIdle(ctx);
			File gif = only(dir, "gif");
			if (probe(gif, "stream=nb_read_frames", true) < 3) throw new AssertionError("export after resize has too few frames");
			if (!tempMkvs().equals(tempBefore)) throw new AssertionError("leaked temp files after resize: " + tempMkvs());
		} finally {
			ctx.runOnClient(mc -> setSize(mc, before[0], before[1]));
			ctx.waitTicks(10);
			clear(dir);
		}
	}

	private static void setSize(net.minecraft.client.Minecraft mc, int w, int h) {
		mc.getWindow().setWindowed(w, h);
	}

	private static void nvenc(ClientGameTestContext ctx, File dir) {
		var names = Config.gpus();
		if (names.isEmpty()) throw new AssertionError("no NVIDIA GPU visible to nvidia-smi: NVENC cannot be verified here");
		Config c = Config.INSTANCE;
		c.width = 640; c.formats = EnumSet.of(OutputFormat.AVIF); c.encodingMode = EncodingMode.BALANCED;
		for (int i = 0; i < names.size(); i++) {
			clear(dir);
			c.device = i;
			if (GpuDevices.nvencIndex(c.ffmpeg, i, names) < 0) throw new AssertionError("GPU " + i + " (" + names.get(i) + ") has no provable NVENC mapping");
			record(ctx);
			File avif = only(dir, "avif");
			if (!codec(avif).equals("av1")) throw new AssertionError("not AV1: " + codec(avif));
		}
		ctx.waitTicks(40);
		String log = log(ctx);
		for (int i = 0; i < names.size(); i++)
			if (!log.contains("Recording encoder: UI GPU " + i + " (" + names.get(i) + ")")) throw new AssertionError("GPU " + i + " was not used for capture; log lacks its line");
		if (!log.contains("AVIF export encoder: av1_nvenc GPU")) throw new AssertionError("AVIF export never used av1_nvenc");
		if (log.contains("rejected the capture settings")) throw new AssertionError("NVENC probe rejected a mapped GPU");
		c.device = -1; c.width = 320;
		clear(dir);
	}

	private void shutdownDuringCapture(ClientGameTestContext ctx, File dir) {
		clear(dir);
		Config c = Config.INSTANCE;
		c.seconds = 20; c.formats = EnumSet.of(OutputFormat.GIF);
		ctx.runOnClient(GifRecorder::start);
		waitUntil(ctx, GifRecorder::isRecording, 90, "recording start");
		ctx.waitTicks(30);
		long t0 = System.nanoTime();
		ctx.runOnClient(mc -> GifRecorder.shutdown());
		long ms = (System.nanoTime() - t0) / 1_000_000;
		if (ms > 9000) throw new AssertionError("shutdown took " + ms + " ms");
		if (GifRecorder.isRecording()) throw new AssertionError("still recording after shutdown");
		waitUntil(ctx, () -> GifRecorder.processingFormats() == null, 40, "exports drained after shutdown");
		assertNoFfmpeg(ctx);
		cleanTemp();
		c.seconds = 1;
		clear(dir);
	}

	private void shutdownDuringExport(ClientGameTestContext ctx, File dir) {
		clear(dir);
		Config c = Config.INSTANCE;
		c.seconds = 20; c.fps = 60; c.width = 1920; c.encodingMode = EncodingMode.LOSSLESS; c.formats = EnumSet.of(OutputFormat.AVIF);
		ctx.runOnClient(GifRecorder::start);
		waitUntil(ctx, GifRecorder::isRecording, 90, "recording start");
		waitUntil(ctx, () -> !OutputEncoder.LIVE.isEmpty(), 90, "export ffmpeg running");
		long t0 = System.nanoTime();
		ctx.runOnClient(mc -> GifRecorder.shutdown());
		long ms = (System.nanoTime() - t0) / 1_000_000;
		if (ms > 9000) throw new AssertionError("shutdown took " + ms + " ms");
		waitUntil(ctx, OutputEncoder.LIVE::isEmpty, 10, "ffmpeg children reaped after shutdown");
		waitUntil(ctx, () -> GifRecorder.processingFormats() == null, 40, "worker finished after kill");
		assertNoFfmpeg(ctx);
		Set<String> kept = tempMkvs(); kept.removeAll(tempBefore);
		if (kept.isEmpty()) throw new AssertionError("recovery video was not kept after a killed export");
		cleanTemp();
		c.seconds = 1; c.fps = 10; c.width = 320; c.encodingMode = EncodingMode.BALANCED; c.formats = EnumSet.of(OutputFormat.GIF);
		clear(dir);
	}

	private static void configRecovery() {
		Path file = FabricLoader.getInstance().getConfigDir().resolve("gif-screenshots.json");
		Path bak = file.resolveSibling("gif-screenshots.json.bak");
		try {
			byte[] original = Files.exists(file) ? Files.readAllBytes(file) : null;
			var load = Config.class.getDeclaredMethod("load");
			load.setAccessible(true);
			Files.writeString(file, "{\"formats\":[\"GIF\",\"BOGUS\",\"WEBP\"],\"device\":3,\"seconds\":9}");
			Config a = (Config) load.invoke(null);
			if (a.seconds != 9 || a.device != 3 || !a.formats.equals(EnumSet.of(OutputFormat.GIF, OutputFormat.WEBP)))
				throw new AssertionError("bad format entry reset the config: " + a.formats + " seconds=" + a.seconds);
			Files.deleteIfExists(bak);
			Files.writeString(file, "{not json");
			Config b = (Config) load.invoke(null);
			if (b.seconds != 5 || !Files.exists(bak)) throw new AssertionError("corrupt config not backed up/defaulted");
			Config.INSTANCE.save();
			if (Files.exists(file.resolveSibling("gif-screenshots.json.tmp"))) throw new AssertionError("temp config left behind");
			if (original != null) Files.write(file, original); else Files.deleteIfExists(file);
			Files.deleteIfExists(bak);
		} catch (ReflectiveOperationException | java.io.IOException e) { throw new AssertionError(e); }
	}

	// ---- helpers ----
	private static void record(ClientGameTestContext ctx) {
		ctx.runOnClient(GifRecorder::start);
		waitUntil(ctx, GifRecorder::isRecording, 90, "recording start");
		waitIdle(ctx);
	}

	private static void waitIdle(ClientGameTestContext ctx) {
		waitUntil(ctx, () -> !GifRecorder.isRecording() && GifRecorder.processingFormats() == null, 240, "exports idle");
	}

	private static void waitUntil(ClientGameTestContext ctx, BooleanSupplier ok, int seconds, String what) {
		long end = System.currentTimeMillis() + seconds * 1000L;
		while (!ok.getAsBoolean()) {
			if (System.currentTimeMillis() > end) throw new AssertionError("timeout: " + what);
			ctx.waitTicks(5);
		}
	}

	private static void clear(File dir) {
		File[] all = dir.listFiles();
		if (all != null) for (File f : all) if (f.isFile()) f.delete();
	}

	private static File only(File dir, String ext) {
		File[] f = dir.listFiles((x, n) -> n.endsWith("." + ext));
		if (f == null || f.length != 1 || f[0].length() < 100) throw new AssertionError("expected one ." + ext + " in " + dir + ", got " + (f == null ? 0 : f.length));
		return f[0];
	}

	private static int probe(File f, String entry, boolean frames) {
		var cmd = new java.util.ArrayList<>(java.util.List.of("ffprobe", "-v", "error"));
		if (frames) cmd.add("-count_frames");
		cmd.addAll(java.util.List.of("-select_streams", "v:0", "-show_entries", entry, "-of", "csv=p=0", f.getPath()));
		return Integer.parseInt(run(cmd).trim().split("[,\\s]+")[0]);
	}

	private static String codec(File f) {
		return run(java.util.List.of("ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries", "stream=codec_name", "-of", "csv=p=0", f.getPath())).trim();
	}

	private static String run(java.util.List<String> cmd) {
		try {
			Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
			String out = new String(p.getInputStream().readAllBytes());
			if (!p.waitFor(30, java.util.concurrent.TimeUnit.SECONDS) || p.exitValue() != 0) throw new AssertionError(cmd + " failed: " + out);
			return out;
		} catch (java.io.IOException | InterruptedException e) { throw new AssertionError(e); }
	}

	private static long count(File f, String marker) {
		try {
			String s = new String(Files.readAllBytes(f.toPath()), java.nio.charset.StandardCharsets.ISO_8859_1);
			return s.split(marker, -1).length - 1;
		} catch (java.io.IOException e) { throw new AssertionError(e); }
	}

	private static String log(ClientGameTestContext ctx) {
		try { return Files.readString(ctx.computeOnClient(mc -> mc.gameDirectory.toPath().resolve("logs/latest.log"))); }
		catch (java.io.IOException e) { throw new AssertionError(e); }
	}

	private static void assertNoFfmpeg(ClientGameTestContext ctx) {
		waitUntil(ctx, () -> ProcessHandle.current().descendants().noneMatch(p -> p.info().command().map(s -> s.toLowerCase().contains("ffmpeg")).orElse(false)), 15, "ffmpeg processes gone");
	}

	private static Set<String> tempMkvs() {
		File[] f = new File(System.getProperty("java.io.tmpdir")).listFiles((x, n) -> n.startsWith("gif-screenshots-") && n.endsWith(".mkv"));
		Set<String> s = new HashSet<>();
		if (f != null) for (File x : f) s.add(x.getName());
		return s;
	}

	private void cleanTemp() {
		Set<String> extra = tempMkvs(); extra.removeAll(tempBefore);
		for (String n : extra) new File(System.getProperty("java.io.tmpdir"), n).delete();
	}
}

