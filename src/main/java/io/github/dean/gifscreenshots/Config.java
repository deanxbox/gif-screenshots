package io.github.dean.gifscreenshots;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import net.fabricmc.loader.api.FabricLoader;

public class Config {
	public static final int MAX_SECONDS = 30, MAX_FPS = 30, MIN_WIDTH = 160, MAX_WIDTH = 1920;
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
	private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("gif-screenshots.json");
	public static Config INSTANCE = load();

	public int seconds = 5;
	public int fps = 15;
	/** Output width in px; height follows the window aspect ratio. */
	public int width = 1280;
	/** ffmpeg executable (full path or name on PATH). */
	public String ffmpeg = "ffmpeg";
	/** Encoding device: index of an NVIDIA GPU (NVENC), or -1 for CPU (libx264). Falls back to CPU if that GPU is absent. */
	public int device = 0;
	public OutputFormat format = OutputFormat.GIF;
	public EnumSet<OutputFormat> formats;
	public EncodingMode encodingMode = EncodingMode.BALANCED;
	public boolean smartTarget = false;
	public int targetMb = 10;
	/** true: finished recordings export one at a time, in order; false: all at once. */
	public boolean sequentialExports = true;

	private static java.util.List<String> gpus;

	/** Stable PCI-ordered UI choices; resolve to FFmpeg indices with GpuDevices.nvencIndex. */
	public static synchronized java.util.List<String> gpus() {
		if (gpus == null) {
			gpus = java.util.List.of();
			Process p = null;
			try {
				p = new ProcessBuilder("nvidia-smi", "--query-gpu=pci.bus_id,name", "--format=csv,noheader")
					.redirectError(ProcessBuilder.Redirect.DISCARD).start();
				if (p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS) && p.exitValue() == 0) {
					try (var r = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()))) {
						gpus = r.lines().filter(l -> l.contains(",")).sorted()
							.map(l -> l.substring(l.indexOf(',') + 1).trim()).toList();
					}
				}
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			} catch (java.io.IOException ignored) { /* no NVIDIA driver: CPU only */ }
			finally { if (p != null && p.isAlive()) p.destroyForcibly(); }
		}
		return gpus;
	}
	/** Red recording / amber processing badge; never part of the recording. */
	public boolean indicator = true;
	/** 0 top-left, 1 top-right, 2 bottom-left, 3 bottom-right. */
	public int corner = 1;

	private static Config load() {
		try {
			var json = com.google.gson.JsonParser.parseString(Files.readString(FILE)).getAsJsonObject();
			// Drop unknown format names so one bad entry cannot discard every setting.
			if (json.get("formats") instanceof com.google.gson.JsonArray names) {
				var valid = new com.google.gson.JsonArray();
				for (var e : names) if (e.isJsonPrimitive() && isFormat(e.getAsString())) valid.add(e);
				json.add("formats", valid);
			}
			Config c = GSON.fromJson(json, Config.class);
			if (c != null) { c.clamp(); return c; }
		} catch (java.nio.file.NoSuchFileException firstRun) { /* defaults */ }
		catch (Exception corrupt) {
			GifScreenshotsClient.LOGGER.warn("Unreadable config; using defaults and keeping a .bak copy", corrupt);
			try { Files.copy(FILE, FILE.resolveSibling("gif-screenshots.json.bak"), java.nio.file.StandardCopyOption.REPLACE_EXISTING); }
			catch (Exception ignored) { /* best effort */ }
		}
		Config c = new Config();
		c.clamp();
		return c;
	}

	private static boolean isFormat(String name) {
		try { OutputFormat.valueOf(name); return true; } catch (IllegalArgumentException e) { return false; }
	}

	public void clamp() {
		seconds = Math.clamp(seconds, 1, MAX_SECONDS);
		fps = Math.clamp(fps, 1, MAX_FPS);
		width = Math.clamp(width, MIN_WIDTH, MAX_WIDTH);
		corner = Math.clamp(corner, 0, 3);
		device = Math.max(-1, device);
		if (formats == null) {
			formats = EnumSet.noneOf(OutputFormat.class);
			formats.addAll((format == null ? OutputFormat.GIF : format).formats());
		}
		if (formats.remove(OutputFormat.BOTH)) formats.addAll(OutputFormat.BOTH.formats());
		if (formats.isEmpty()) formats.add(OutputFormat.GIF);
		format = null;
		if (encodingMode == null) encodingMode = EncodingMode.BALANCED;
		targetMb = Math.clamp(targetMb, 1, 100);
	}

	public List<OutputFormat> selectedFormats() {
		clamp();
		return List.copyOf(formats);
	}

	public void save() {
		clamp();
		try {
			Path tmp = FILE.resolveSibling(FILE.getFileName() + ".tmp");
			Files.writeString(tmp, GSON.toJson(this));
			try { Files.move(tmp, FILE, java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING); }
			catch (java.nio.file.AtomicMoveNotSupportedException e) { Files.move(tmp, FILE, java.nio.file.StandardCopyOption.REPLACE_EXISTING); }
		}
		catch (Exception e) { GifScreenshotsClient.LOGGER.warn("Could not save config", e); }
	}
}
