package io.github.dean.gifscreenshots;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** Resolves the existing PCI-ordered UI selection against the configured FFmpeg's NVENC list. */
public final class GpuDevices {
	private static final Pattern GPU = Pattern.compile("\\[ GPU #(\\d+) - < (.*?) >");
	// Match Config.gpus(): successful inventory remains stable until restart.
	private static final HashMap<String, String> INVENTORIES = new HashMap<>();

	private GpuDevices() {}

	/** Returns -1 for CPU, an absent GPU, or an unprovable mapping; never uses NVENC's automatic choice. */
	public static synchronized int nvencIndex(String ffmpeg, int selection, List<String> names) {
		if (selection < 0 || selection >= names.size()) return -1;
		String cached = INVENTORIES.get(ffmpeg);
		if (cached != null) return matchIndex(names, selection, cached);
		Process p = null;
		try {
			ProcessBuilder pb = new ProcessBuilder(ffmpeg, "-nostdin", "-hide_banner", "-loglevel", "verbose",
				"-f", "lavfi", "-i", "color=size=320x240:rate=1", "-frames:v", "1",
				"-c:v", "h264_nvenc", "-gpu", "list", "-f", "null", "-").redirectErrorStream(true);
			pb.environment().put("CUDA_DEVICE_ORDER", "PCI_BUS_ID");
			p = pb.start();
			final Process probe = p;
			var killer = new Thread(() -> { // read while waiting: a full pipe must not look like a hang
				try { if (!probe.waitFor(3, TimeUnit.SECONDS)) probe.destroyForcibly(); } catch (InterruptedException ignored) { /* done */ }
			}, "GIF-GpuProbe");
			killer.setDaemon(true);
			killer.start();
			try (var out = p.getInputStream()) {
				p.getOutputStream().close();
				// -gpu list intentionally exits nonzero after printing the device inventory.
				byte[] log = out.readNBytes(65536);
				killer.interrupt();
				if (!p.waitFor(1, TimeUnit.SECONDS)) return -1;
				if (log.length == 65536) return -1;
				String inventory = new String(log, StandardCharsets.UTF_8);
				int index = matchIndex(names, selection, inventory);
				if (index >= 0) INVENTORIES.put(ffmpeg, inventory);
				return index;
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} catch (IOException ignored) { /* unavailable FFmpeg/NVENC: CPU only */ }
		finally { if (p != null && p.isAlive()) p.destroyForcibly(); }
		return -1;
	}

	static int matchIndex(List<String> names, int selection, String log) {
		if (selection < 0 || selection >= names.size()) return -1;
		String name = names.get(selection);
		// Names cannot disambiguate identical models; do not silently choose one of those cards.
		if (names.stream().filter(name::equals).count() != 1) return -1;
		var devices = new HashMap<Integer, String>();
		var matcher = GPU.matcher(log);
		while (matcher.find()) {
			try {
				int index = Integer.parseInt(matcher.group(1));
				String previous = devices.putIfAbsent(index, matcher.group(2).trim());
				if (previous != null && !previous.equals(matcher.group(2).trim())) return -1;
			} catch (NumberFormatException ignored) { return -1; }
		}
		int index = -1;
		for (var entry : devices.entrySet()) {
			if (name.equals(entry.getValue())) {
				if (index >= 0) return -1;
				index = entry.getKey();
			}
		}
		return index;
	}
}
