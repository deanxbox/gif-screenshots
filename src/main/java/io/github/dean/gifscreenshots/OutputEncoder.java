package io.github.dean.gifscreenshots;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

/** Post-recording conversion; capture settings are never modified by the size search. */
public final class OutputEncoder {
	/** Quality is the search fidelity rank, not a measured perceptual score. */
	public record Result(long bytes, boolean targetMet, int width, int fps, int quality, int attempts) {}

	private OutputEncoder() {}

	public static Result convert(OutputFormat format, String ffmpeg, Path input, Path output,
			long targetBytes, int width, int fps, EncodingMode mode) throws IOException, InterruptedException {
		return convert(format, ffmpeg, input, output, targetBytes, width, fps, mode, -1);
	}

	public static Result convert(OutputFormat format, String ffmpeg, Path input, Path output,
			long targetBytes, int width, int fps, EncodingMode mode, int nvencDevice) throws IOException, InterruptedException {
		return convert(format, ffmpeg, input, output, targetBytes, width, fps, mode, nvencDevice, 0, null);
	}

	/** Percent is frame progress for this pass, not elapsed time or overall smart-size search progress. */
	public static Result convert(OutputFormat format, String ffmpeg, Path input, Path output,
			long targetBytes, int width, int fps, EncodingMode mode, int nvencDevice, int sourceFrames,
			java.util.function.BiConsumer<Integer, Integer> progress) throws IOException, InterruptedException {
		if (format == OutputFormat.BOTH) throw new IllegalArgumentException("Convert each output separately");
		if (targetBytes < 0 || width < 2 || fps < 1 || (progress != null && sourceFrames < 1)) throw new IllegalArgumentException("Invalid conversion settings");
		if (Files.isDirectory(output)) throw new IOException("Output is a directory: " + output);
		Path candidate = Files.createTempFile("gif-screenshots-candidate-", "." + format.extension());
		Path best = null;
		try {
			best = Files.createTempFile("gif-screenshots-best-", "." + format.extension());
			Result chosen = null;
			int low = -1, high = 100, score = 100;
			int attempts = 0, passes = 0;
			for (int attempt = 1; attempt <= 16; attempt++) {
				attempts = attempt;
				int pass = ++passes;
				if (progress != null) progress.accept(0, pass);
				int w = score >= 70 ? width : Math.max(Math.min(160, width), (int) (width * (0.2 + 0.8 * score / 70))) & ~1;
				int rate = score >= 55 ? fps : Math.max(1, (int) Math.round(fps * score / 55.0));
				var command = format.conversionCommand(ffmpeg, input, candidate, mode, nvencDevice);
				if (score == 100 && targetBytes > 0 && format == OutputFormat.WEBP && mode == EncodingMode.LOSSLESS) {
					command.addAll(command.size() - 3, List.of("-compression_level", "6", "-quality", "100"));
				}
				if (score < 100) {
					String filter = "fps=" + rate + ":eof_action=pass,scale=" + w + ":-2:flags=lanczos";
					if (format == OutputFormat.WEBP) {
						command.set(command.indexOf("-lossless") + 1, "0");
						command.set(command.indexOf("-pix_fmt") + 1, "yuv420p");
						command.addAll(command.size() - 3, List.of("-vf", filter));
						String quality = Integer.toString(mode.webpQuality(score));
						if (command.contains("-quality")) command.set(command.indexOf("-quality") + 1, quality);
						else command.addAll(command.size() - 3, List.of("-quality", quality));
					} else if (format == OutputFormat.AVIF) {
						if (command.contains("-aom-params")) command.set(command.indexOf("-aom-params") + 1, "lossless=0");
						command.set(command.indexOf(command.contains("-cq") ? "-cq" : "-crf") + 1, Integer.toString(mode.avifCrf(score)));
						command.set(command.indexOf("-pix_fmt") + 1, "yuv420p");
						command.set(command.indexOf("-vf") + 1, filter);
					} else {
						int colors = 16 + 240 * score / 100;
						command.set(command.indexOf("-vf") + 1, filter + ",split[a][b];[a]palettegen=max_colors=" + colors
							+ ":stats_mode=diff[p];[b][p]paletteuse=dither=sierra2_4a:diff_mode=rectangle");
					}
				}
				try {
					long expectedFrames = Math.max(1, (long) Math.ceil((double) sourceFrames * rate / fps));
					long durationUs = Math.max(1, Math.round((double) sourceFrames * 1_000_000 / fps));
					run(command, expectedFrames, durationUs,
						progress == null ? null : percent -> progress.accept(percent, pass));
				} catch (IOException hardwareFailure) {
					if (!command.contains("av1_nvenc")) throw hardwareFailure;
					System.getLogger(OutputEncoder.class.getName()).log(System.Logger.Level.WARNING,
						"AVIF NVENC GPU " + nvencDevice + " failed; retrying this and remaining size-search attempts with CPU", hardwareFailure);
					nvencDevice = -1;
					attempt--;
					continue;
				}
				long bytes = Files.size(candidate);
				if (bytes == 0) throw new IOException("ffmpeg produced an empty " + format + " file");
				boolean fits = targetBytes == 0 || bytes <= targetBytes;
				if (chosen == null || (fits && (!chosen.targetMet() || score > chosen.quality()))
						|| (!fits && !chosen.targetMet() && bytes < chosen.bytes())) {
					Files.copy(candidate, best, StandardCopyOption.REPLACE_EXISTING);
					chosen = new Result(bytes, fits, w, rate, score, attempt);
				}
				if (targetBytes == 0 || (score == 100 && fits)) break;
				// shortcut: bounded search can miss non-monotonic fits; use perceptual ranking if needed.
				if (fits) low = Math.max(low, score);
				else high = Math.min(high, score);
				if (low >= 0) {
					if (high - low <= 1) break;
					score = (low + high) / 2;
				} else {
					if (score == 0) break;
					score = Math.max(0, score - 15);
				}
			}
			Files.move(best, output); // never replace: an existing recording must survive
			if (progress != null) progress.accept(100, passes);
			return new Result(chosen.bytes(), chosen.targetMet(), chosen.width(), chosen.fps(), chosen.quality(), attempts);
		} finally {
			Files.deleteIfExists(candidate);
			if (best != null) Files.deleteIfExists(best);
		}
	}

	/** Sequential exports run in ticket order. */
	private static final Object TURN = new Object();
	private static long issued, serving;

	public static long takeTicket() { synchronized (TURN) { return issued++; } }

	public static void awaitTurn(long ticket) throws InterruptedException {
		synchronized (TURN) { while (serving != ticket) TURN.wait(); }
	}

	/** Always releases the ticket, even when the job failed before its turn. */
	public static void finishTurn(long ticket) {
		boolean interrupted = false;
		synchronized (TURN) {
			while (serving < ticket) {
				try { TURN.wait(); } catch (InterruptedException e) { interrupted = true; }
			}
			if (serving == ticket) { serving++; TURN.notifyAll(); }
		}
		if (interrupted) Thread.currentThread().interrupt();
	}

	/** Proves the actual stage-1 settings open an NVENC session on the mapped GPU. */
	public static boolean nvencUsable(String ffmpeg, int nvencDevice, int width, int height) {
		Process p = null;
		try {
			var pb = new ProcessBuilder(ffmpeg, "-nostdin", "-hide_banner", "-loglevel", "error", "-f", "lavfi",
				"-i", "color=size=" + width + "x" + height + ":rate=15", "-frames:v", "2", "-pix_fmt", "yuv444p",
				"-c:v", "h264_nvenc", "-gpu", Integer.toString(nvencDevice), "-preset", "p1", "-rc", "constqp", "-qp", "10",
				"-f", "null", "-").redirectErrorStream(true);
			pb.environment().put("CUDA_DEVICE_ORDER", "PCI_BUS_ID");
			p = pb.start();
			final Process probe = p;
			var killer = new Thread(() -> {
				try { if (!probe.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) probe.destroyForcibly(); } catch (InterruptedException ignored) { /* done */ }
			}, "GIF-NvencProbe");
			killer.setDaemon(true);
			killer.start();
			byte[] log = p.getInputStream().readNBytes(8192);
			boolean ok = p.waitFor() == 0;
			killer.interrupt();
			return ok;
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return false;
		} catch (IOException e) {
			return false;
		} finally {
			if (p != null && p.isAlive()) p.destroyForcibly();
		}
	}

	/** Running FFmpeg children, killed on client shutdown. */
	public static final java.util.Set<Process> LIVE = java.util.concurrent.ConcurrentHashMap.newKeySet();

	private static void run(List<String> command, long frames, long durationUs, java.util.function.IntConsumer progress)
			throws IOException, InterruptedException {
		try {
			run(command, frames, durationUs, progress, true);
		} catch (IOException unsupported) {
			// Older FFmpeg builds lack per-input-frame stats; their normal progress can update less often.
			if (progress == null || !unsupported.getMessage().contains("Unrecognized option 'stats_enc_pre")) throw unsupported;
			run(command, frames, durationUs, progress, false);
		}
	}

	private static void run(List<String> command, long frames, long durationUs, java.util.function.IntConsumer progress,
			boolean frameStats) throws IOException, InterruptedException {
		var monitored = new java.util.ArrayList<>(command);
		if (progress != null) {
			monitored.addAll(monitored.size() - 1, frameStats ? List.of("-stats_enc_pre", "pipe:1", "-stats_enc_pre_fmt", "gif_frame={n}")
				: List.of("-progress", "pipe:1"));
		}
		ProcessBuilder builder = new ProcessBuilder(monitored).redirectErrorStream(true);
		// Match the device ordering used by GPU enumeration and intermediate recording.
		builder.environment().put("CUDA_DEVICE_ORDER", "PCI_BUS_ID");
		Process process = builder.start();
		LIVE.add(process);
		// Watchdog: a hung encoder must not block later exports forever.
		var timedOut = new java.util.concurrent.atomic.AtomicBoolean();
		var watchdog = new Thread(() -> {
			try { if (!process.waitFor(300 + frames * 4, java.util.concurrent.TimeUnit.SECONDS)) { timedOut.set(true); process.destroyForcibly(); } }
			catch (InterruptedException ignored) { /* process finished */ }
		}, "GIF-Watchdog");
		watchdog.setDaemon(true);
		watchdog.start();
		try {
			StringBuilder diagnostics = new StringBuilder();
			int percent = 0;
			try (var lines = new java.io.BufferedReader(new java.io.InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
				String line;
				while ((line = lines.readLine()) != null) {
					int update = progressPercent(line, frames, durationUs);
					if (progress != null && update > percent) { percent = update; progress.accept(percent); }
					if (diagnostics.length() < 65536) diagnostics.append(line, 0, Math.min(line.length(), 65536 - diagnostics.length())).append('\n');
				}
			}
			if (process.waitFor() != 0) throw new IOException((timedOut.get() ? "ffmpeg timed out: " : "ffmpeg conversion failed: ") + diagnostics.toString().trim());
		} finally {
			watchdog.interrupt();
			LIVE.remove(process);
			if (process.isAlive()) process.destroyForcibly();
		}
	}

	static int progressPercent(String line, long frames, long durationUs) {
		int separator = line.indexOf('=');
		if (separator < 0) return -1;
		String key = line.substring(0, separator);
		long total = switch (key) {
			case "gif_frame", "frame" -> frames;
			case "out_time_us" -> durationUs;
			default -> 0;
		};
		if (total <= 0) return -1;
		try {
			long value = Long.parseLong(line.substring(separator + 1).trim());
			// Reserve 100% for successful output validation and publication, not just frames submitted to an encoder.
			return value < 0 ? -1 : (int) Math.min(99, 100.0 * value / total);
		} catch (NumberFormatException ignored) { return -1; }
	}
}
