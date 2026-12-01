package io.github.dean.gifscreenshots;

import com.mojang.blaze3d.platform.NativeImage;
import java.io.File;
import java.io.OutputStream;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.network.chat.Component;
import org.lwjgl.system.MemoryUtil;

/**
 * Render thread only copies raw pixels. A worker pipes them to ffmpeg, which records a near-lossless
 * temp video; that is then converted to the selected image formats, off the game's threads.
 */
public final class GifRecorder {
	private record Frame(byte[] rgba, long ns) {}
	private static final Frame END = new Frame(null, 0);
	private static final int POOL = 12; // raw frames in flight; buffers are reused so the GC never sees 8 MB per frame
	private static volatile boolean recording;
	private static Object preparing, preparationLevel;
	private static java.util.concurrent.CompletableFuture<Boolean> preparationReady;
	private static final java.util.concurrent.ConcurrentMap<BlockingQueue<Frame>, String> exports =
		new java.util.concurrent.ConcurrentHashMap<>();
	private static boolean capture; // latched at frame start so the badge is skipped on captured frames
	private static long nextFrameNs, endNs, intervalNs;
	private static BlockingQueue<Frame> queue;
	private static BlockingQueue<byte[]> free;
	private static int srcW, srcH;
	// Readbacks finish asynchronously; END is only sent once every submitted one has completed (or a deadline passes).
	private static final Object READS = new Object();
	private static int reads;
	private static boolean ending, endSent;
	private static long endDeadlineNs;

	private GifRecorder() {}

	public static void start(Minecraft mc) {
		if (recording || preparing != null) return;
		Config c = Config.INSTANCE;
		var formats = c.selectedFormats();
		int sw = mc.getWindow().getWidth(), sh = mc.getWindow().getHeight();
		if (sw <= 0 || sh <= 0) return;
		int fps = c.fps, width = c.width, device = c.device, seconds = c.seconds;
		String ffmpeg = c.ffmpeg;
		long interval = 1_000_000_000L / fps;
		long targetBytes = c.smartTarget ? c.targetMb * 1_000_000L : 0;
		EncodingMode mode = c.encodingMode;
		boolean sequential = c.sequentialExports;
		var q = new ArrayBlockingQueue<Frame>(POOL + 1);
		var fr = new ArrayBlockingQueue<byte[]>(POOL);
		for (int i = 0; i < POOL; i++) fr.add(new byte[0]); // sized lazily on first use
		File dir = new File(mc.gameDirectory, Screenshot.SCREENSHOT_DIR);
		dir.mkdirs();
		OutputFormat firstFormat = formats.getFirst();
		String prefix = formats.size() > 1 ? "recording" : firstFormat.extension();
		File output = new File(dir, prefix + "_" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH.mm.ss")) + "." + firstFormat.extension());
		Object request = new Object(), level = mc.level;
		preparing = request;
		preparationLevel = level;
		var ready = new java.util.concurrent.CompletableFuture<Boolean>();
		preparationReady = ready;
		message(mc, Component.translatable("gif-screenshots.preparing"));
		Thread t = new Thread(() -> {
			try {
				encode(mc, q, fr, sw, sh, output, formats, fps, width, ffmpeg, device, interval, targetBytes, mode, sequential, () -> {
					mc.execute(() -> {
						if (preparing != request || mc.level != level) { ready.complete(false); return; }
						if (mc.getWindow().getWidth() != sw || mc.getWindow().getHeight() != sh) {
							cancelPreparation();
							message(mc, Component.translatable("gif-screenshots.preparing.resized"));
							ready.complete(false);
							return;
						}
						queue = q; free = fr; srcW = sw; srcH = sh; intervalNs = interval;
						nextFrameNs = System.nanoTime();
						endNs = nextFrameNs + seconds * 1_000_000_000L;
						exports.put(q, "");
						synchronized (READS) { reads = 0; ending = false; endSent = false; }
						recording = true;
						preparing = null;
						preparationLevel = null;
						preparationReady = null;
						ready.complete(true);
						message(mc, Component.translatable("gif-screenshots.recording", formats.stream().map(Enum::name).collect(java.util.stream.Collectors.joining(" + "))));
					});
					return ready.join();
				});
			} finally {
				mc.execute(() -> { if (preparing == request) cancelPreparation(); });
			}
		}, "GIF-Encoder");
		t.setDaemon(true);
		t.start();
	}

	/** Client thread: a pending request must not follow the player into another world. */
	public static void cancelStalePreparation(Minecraft mc) {
		if (preparing != null && mc.level != preparationLevel) cancelPreparation();
	}

	/** Client shutdown: end capture, give exports a bounded moment, then reap FFmpeg children. */
	public static void shutdown() {
		cancelPreparation();
		recording = false;
		forceEnd();
		long deadline = System.nanoTime() + 5_000_000_000L;
		while (!exports.isEmpty() && System.nanoTime() < deadline) {
			try { Thread.sleep(50); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
		}
		if (!exports.isEmpty()) GifScreenshotsClient.LOGGER.warn("Quitting with {} unfinished export(s); working files stay in the temp directory", exports.size());
		OutputEncoder.LIVE.forEach(Process::destroyForcibly);
	}

	public static void cancelPreparation() {
		preparing = null;
		preparationLevel = null;
		if (preparationReady != null) preparationReady.complete(false);
		preparationReady = null;
	}

	/** Render thread, start of each frame: decide now whether this frame is captured. */
	public static void beginFrame() {
		long now = System.nanoTime();
		if (ending && now > endDeadlineNs) forceEnd(); // a readback never returned: do not hang FFmpeg
		capture = recording && now < endNs && now >= nextFrameNs;
	}

	public static boolean isRecording() { return recording; }

	/** One immutable phase snapshot per background job; the active recording has its own REC row. */
	public static java.util.List<String> processingJobs() {
		return exports.entrySet().stream().filter(e -> !recording || e.getKey() != queue)
			.map(java.util.Map.Entry::getValue).sorted().toList();
	}

	/** Null when idle, empty while finishing the video, otherwise the active export formats. */
	public static String processingFormats() {
		if (exports.isEmpty()) return null;
		return exports.values().stream().filter(s -> !s.isEmpty()).distinct().sorted()
			.collect(java.util.stream.Collectors.joining(" + "));
	}

	/** True when the REC badge should be drawn (never on a frame that ends up in the GIF). */
	public static boolean showIndicator() {
		return false; // drawn in captureThenBadge every frame, above other overlays (e.g. AFKCinematics letterbox bars)
	}

	/** Render thread, after the GUI pass: capture, then draw badges so they stay out of screenshots and recordings. */
	public static void captureThenBadge(net.minecraft.client.renderer.GameRenderer gr, net.minecraft.client.gui.render.GuiRenderer renderer, com.mojang.blaze3d.buffers.GpuBufferSlice fog) {
		
		CleanScreenshots.captureBeforeBadges(GifRecorder::onFrame);
		if ((!recording && exports.isEmpty()) || !Config.INSTANCE.indicator) return;
		Minecraft mc = Minecraft.getInstance();
		var state = gr.getGameRenderState().guiRenderState;
		GifScreenshotsClient.draw(new net.minecraft.client.gui.GuiGraphicsExtractor(mc, state,
			mc.getWindow().getGuiScaledWidth(), mc.getWindow().getGuiScaledHeight()));
		renderer.render(fog);
		CleanScreenshots.badgesDrawn();
	}

	/** Render thread, end of each frame. */
	public static void onFrame() {
		if (!recording) return;
		long now = System.nanoTime();
		if (now >= endNs) { recording = false; requestEnd(); return; }
		if (!capture) return;
		capture = false;
		now = System.nanoTime();
		nextFrameNs += intervalNs;
		if (nextFrameNs < now) nextFrameNs = now + intervalNs; // fell behind: skip, don't burst
		BlockingQueue<Frame> q = queue;
		long stamp = now;
		BlockingQueue<byte[]> fr = free;
		int size = srcW * srcH * 4;
		synchronized (READS) { reads++; }
		Screenshot.takeScreenshot(Minecraft.getInstance().getMainRenderTarget(), img -> {
			try {
				byte[] buf = fr.poll(); // none free: encoder behind, frame dropped
				if (buf == null) return;
				if (img.getWidth() * img.getHeight() * 4 != size) { fr.offer(buf); return; } // window resized mid-recording
				if (buf.length != size) buf = new byte[size];
				MemoryUtil.memByteBuffer(img.getPointer(), size).get(buf); // NativeImage is RGBA in memory: no per-pixel work
				q.offer(new Frame(buf, stamp));
			} finally {
				img.close();
				readDone(q);
			}
		});
	}

	private static void requestEnd() {
		synchronized (READS) {
			ending = true;
			endDeadlineNs = System.nanoTime() + 2_000_000_000L;
			if (reads == 0) forceEnd();
		}
	}

	private static void readDone(BlockingQueue<Frame> q) {
		synchronized (READS) {
			reads--;
			if (ending && reads <= 0 && q == queue) forceEnd();
		}
	}

	private static void forceEnd() {
		synchronized (READS) {
			ending = true;
			if (!endSent && queue != null) { endSent = true; queue.offer(END); } // capacity POOL+1 always has room
		}
	}

	private static void encode(Minecraft mc, BlockingQueue<Frame> q, BlockingQueue<byte[]> free, int srcW, int srcH, File output, java.util.List<OutputFormat> formats, int fps, int width, String ffmpeg, int device, long intervalNs, long targetBytes, EncodingMode mode, boolean sequential, java.util.function.BooleanSupplier begin) {
		File tmp = null;
		boolean started = false, drained = false, converted = false;
		long ticket = -1;
		Process p = null;
		try {
			tmp = java.nio.file.Files.createTempFile("gif-screenshots-", ".mkv").toFile();
			int w = Math.min(width, srcW) & ~1;
			// Stage 1: near-lossless intermediate, scaled once here so the encoder handles fewer pixels. Constant fps; late frames repeat the previous one so playback stays real-time.
			var gpuNames = device < 0 ? java.util.List.<String>of() : Config.gpus();
			int nvencDevice = GpuDevices.nvencIndex(ffmpeg, device, gpuNames);
			int h = Math.max(2, (int) Math.round((double) srcH * w / srcW) & ~1);
			// A listed GPU may still reject the real capture settings: prove them before REC starts.
			if (nvencDevice >= 0 && !OutputEncoder.nvencUsable(ffmpeg, nvencDevice, w, h)) {
				GifScreenshotsClient.LOGGER.warn("NVENC GPU {} rejected the capture settings; recording with CPU", nvencDevice);
				nvencDevice = -1;
			}
			boolean gpu = nvencDevice >= 0;
			if (gpu) {
				GifScreenshotsClient.LOGGER.info("Recording encoder: UI GPU {} ({}) -> FFmpeg NVENC GPU {}",
					device, gpuNames.get(device), nvencDevice);
			} else if (device >= 0) {
				GifScreenshotsClient.LOGGER.warn("Cannot prove NVENC mapping for UI GPU {} ({}); recording with CPU",
					device, device < gpuNames.size() ? gpuNames.get(device) : "absent");
			} else {
				GifScreenshotsClient.LOGGER.info("Recording encoder: CPU");
			}
			ProcessBuilder pb = new ProcessBuilder(ffmpeg, "-y", "-loglevel", "error", "-f", "rawvideo", "-pix_fmt", "rgba",
				"-s", srcW + "x" + srcH, "-framerate", Integer.toString(fps), "-i", "-",
				"-vf", "scale=" + w + ":-2:flags=bicubic", "-pix_fmt", "yuv444p");
			// NVENC: constant-QP near-lossless on the chosen GPU; libx264: capped threads so the game keeps its cores.
			if (gpu) pb.command().addAll(java.util.List.of("-c:v", "h264_nvenc", "-gpu", Integer.toString(nvencDevice), "-preset", "p1", "-rc", "constqp", "-qp", "10"));
			else pb.command().addAll(java.util.List.of("-c:v", "libx264", "-preset", "ultrafast", "-crf", "10",
				"-threads", Integer.toString(Math.max(2, Runtime.getRuntime().availableProcessors() / 4))));
			pb.command().add(tmp.getPath());
			pb.environment().put("CUDA_DEVICE_ORDER", "PCI_BUS_ID");
			p = pb.redirectErrorStream(true).start();
			final Process proc = p;
			var diag = new StringBuffer(); // bounded FFmpeg output so a failure is explainable
			var drainer = new Thread(() -> {
				try (var in = proc.getInputStream()) {
					byte[] buf = new byte[1024];
					int n;
					while ((n = in.read(buf)) > 0) if (diag.length() < 4096) diag.append(new String(buf, 0, n, java.nio.charset.StandardCharsets.UTF_8));
				} catch (java.io.IOException ignored) { /* process ended */ }
			}, "GIF-FFmpeg-Log");
			drainer.setDaemon(true);
			drainer.start();
			// Discovery and process launch must finish before capture can consume its frame budget.
			if (!begin.getAsBoolean()) return;
			started = true;
			Frame first = q.take();
			if (first == END) { drained = true; throw new IllegalStateException("no frames captured"); }
			int frames = 0;
			try (OutputStream out = p.getOutputStream()) {
				for (Frame f = first; f != END; f = q.take()) {
					long due = Math.max(1, Math.round((double) (f.ns - first.ns) / intervalNs) + 1);
					do { out.write(f.rgba); frames++; } while (frames < due);
					free.offer(f.rgba);
				}
				drained = true;
			} catch (java.io.IOException e) {
				p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS);
				drainer.join(500);
				throw new IllegalStateException("ffmpeg recording failed" + (diag.length() > 0 ? ": " + diag.toString().trim() : ""), e);
			}
			// Ticket order = capture-completion order (recordings never overlap), not FFmpeg finalization order.
			if (sequential) ticket = OutputEncoder.takeTicket();
			free.clear(); // release raw frame buffers before the long export
			if (p.waitFor() != 0) { drainer.join(500); throw new IllegalStateException("ffmpeg recording failed" + (diag.length() > 0 ? ": " + diag.toString().trim() : "")); }
			if (ticket >= 0) OutputEncoder.awaitTurn(ticket);
			// Stage 2 shares this one intermediate across selected formats and all size-search attempts.
			var notice = Component.empty();
			Exception failure = null;
			for (OutputFormat part : formats) {
				String name = output.getName();
				String stem = name.substring(0, name.lastIndexOf('.'));
				File destination = new File(output.getParentFile(), stem + "." + part.extension());
				for (int n = 1; destination.isFile(); n++) // never overwrite an existing recording
					destination = new File(output.getParentFile(), stem + "_" + n + "." + part.extension());
				try {
					exports.put(q, part.name());
					if (part == OutputFormat.AVIF) GifScreenshotsClient.LOGGER.info("AVIF export encoder: {}",
						gpu && mode != EncodingMode.LOSSLESS ? "av1_nvenc GPU " + nvencDevice : "libaom-av1 CPU");
					var result = OutputEncoder.convert(part, ffmpeg, tmp.toPath(), destination.toPath(), targetBytes, w, fps, mode, nvencDevice,
						frames, (percent, pass) -> exports.put(q, Component.translatable(
							targetBytes > 0 || pass > 1 ? "gif-screenshots.export.progress.pass" : "gif-screenshots.export.progress",
							part.name(), percent, pass).getString()));
					if (targetBytes > 0) {
						String size = String.format(java.util.Locale.ROOT, "%.2f", result.bytes() / 1_000_000.0);
						notice.append(Component.translatable("gif-screenshots.saved.target", destination.getName(), size,
							Component.translatable(result.targetMet() ? "gif-screenshots.target.met" : "gif-screenshots.target.missed")));
					} else {
						notice.append(Component.translatable("gif-screenshots.saved", destination.getName()));
					}
					notice.append(" ");
				} catch (Exception e) {
					if (failure == null) failure = e;
					else failure.addSuppressed(e);
				}
			}
			if (failure != null) throw new java.io.IOException(notice.getString() + failure.getMessage(), failure);
			converted = true;
			message(mc, notice);
		} catch (Exception e) {
			GifScreenshotsClient.LOGGER.error("{} encoding failed (check ffmpeg and encoder support)", formats, e);
			if (started && !drained) {
				try { while (q.take() != END) { /* drain so the render thread never blocks on a full queue */ } }
				catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
			}
			var failure = Component.translatable("gif-screenshots.failed", String.valueOf(e.getMessage()));
			if (drained && tmp != null && tmp.isFile() && tmp.length() > 0) {
				GifScreenshotsClient.LOGGER.warn("Intermediate recording retained at {}", tmp.getAbsolutePath());
				failure.append(" ").append(Component.translatable("gif-screenshots.recovery", tmp.getAbsolutePath()));
			}
			message(mc, failure);
		} finally {
			if (ticket >= 0) OutputEncoder.finishTurn(ticket);
			if (p != null && p.isAlive()) {
				p.destroyForcibly();
				try { p.waitFor(); }
				catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
			}
			exports.remove(q);
			if (tmp != null && (converted || !drained || tmp.length() == 0)) tmp.delete();
		}
	}

	private static void message(Minecraft mc, Component c) {
		mc.execute(() -> { if (mc.player != null) mc.player.sendOverlayMessage(c); });
	}
}
