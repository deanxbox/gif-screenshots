package io.github.dean.gifscreenshots;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

/** Standalone checks: javac -d <temp> GpuDevices.java tests/GpuDevicesCheck.java, then java -cp <temp> io.github.dean.gifscreenshots.GpuDevicesCheck. */
public final class GpuDevicesCheck {
	public static void main(String[] args) throws Exception {
		if (args.length > 0) {
			System.out.println(GpuDevices.nvencIndex(args[0], Integer.parseInt(args[1]),
				Arrays.asList(args).subList(2, args.length)));
			return;
		}
		var names = List.of("NVIDIA GeForce RTX 5070 Ti", "NVIDIA GeForce RTX 4060 Ti");
		String normal = line(0, names.get(0)) + line(1, names.get(1));
		String reversed = line(0, names.get(1)) + line(1, names.get(0));
		check(0, names, 0, normal);
		check(1, names, 1, normal);
		check(1, names, 0, reversed);
		check(0, names, 1, reversed);
		check(-1, names, -1, normal);
		check(-1, names, 2, normal);
		check(-1, names, 1, line(0, names.get(0)));
		check(7, names, 1, line(7, names.get(1)));
		check(-1, names, 1, "unsupported FFmpeg log");
		check(-1, names, 1, line(0, names.get(1)) + line(1, names.get(1)));
		check(-1, List.of(names.get(1), names.get(1)), 0, line(0, names.get(1)));
		check(-1, names, 1, line(0, names.get(0)) + line(0, names.get(1)));
		check(-1, names, 1, "[ GPU #999999999999999 - < " + names.get(1) + " >");
		check(1, names, 1, normal + normal);
		if (GpuDevices.nvencIndex("missing-ffmpeg-executable", -1, names) != -1
			|| GpuDevices.nvencIndex("missing-ffmpeg-executable", 0, names) != -1)
			throw new AssertionError("CPU / unavailable executable fallback");
		System.out.println("PASS: 16 GPU mapping / safe CPU fallback checks");
		cacheChecks(names);
	}

	private static void cacheChecks(List<String> names) throws Exception {
		Path tmp = Files.createTempDirectory("gpu cache checks ");
		try {
			Path count = tmp.resolve("calls.txt");
			Path probe = fakeProbe(tmp, "first", count, line(0, names.get(1)) + line(1, names.get(0)));
			if (GpuDevices.nvencIndex(probe.toString(), -1, names) != -1
				|| GpuDevices.nvencIndex(probe.toString(), 2, names) != -1 || Files.exists(count))
				throw new AssertionError("CPU / invalid selection must not probe");
			try (var pool = java.util.concurrent.Executors.newFixedThreadPool(4)) {
				var calls = new java.util.ArrayList<java.util.concurrent.Future<Integer>>();
				for (int i = 0; i < 4; i++) calls.add(pool.submit(() -> GpuDevices.nvencIndex(probe.toString(), 1, names)));
				for (var result : calls) if (result.get() != 0) throw new AssertionError("concurrent mapping");
			}
			if (GpuDevices.nvencIndex(probe.toString(), 0, names) != 1 || Files.readAllLines(count).size() != 1)
				throw new AssertionError("one inventory must serve repeated recordings and both selections");
			Path other = fakeProbe(tmp, "second", count, line(0, names.get(0)) + line(1, names.get(1)));
			if (GpuDevices.nvencIndex(other.toString(), 1, names) != 1 || Files.readAllLines(count).size() != 2)
				throw new AssertionError("different executable needs its own inventory");
			Path unknown = fakeProbe(tmp, "unknown", count, "unrecognized output\n");
			for (int i = 0; i < 2; i++)
				if (GpuDevices.nvencIndex(unknown.toString(), 1, names) != -1) throw new AssertionError("unknown must use CPU");
			if (Files.readAllLines(count).size() != 4) throw new AssertionError("failed inventory must not be cached");
			Path absent = fakeProbe(tmp, "absent", count, line(0, names.get(0)));
			for (int i = 0; i < 2; i++)
				if (GpuDevices.nvencIndex(absent.toString(), 1, names) != -1) throw new AssertionError("absent must use CPU");
			if (Files.readAllLines(count).size() != 6) throw new AssertionError("absent mapping must not be cached");
			System.out.println("PASS: concurrent inventory cache, executable isolation, CPU bypass, unknown/absent results uncached");
		} finally {
			try (var files = Files.list(tmp)) { for (Path file : files.toList()) Files.delete(file); }
			Files.delete(tmp);
		}
	}

	private static Path fakeProbe(Path tmp, String name, Path count, String log) throws Exception {
		boolean windows = System.getProperty("os.name").startsWith("Windows");
		Path script = tmp.resolve(name + (windows ? ".cmd" : ".sh"));
		String text = windows ? "@echo off\r\necho called>>\"" + count + "\"\r\n"
			: "#!/bin/sh\nprintf 'called\\n' >> '" + count + "'\n";
		for (String line : log.split("\n")) text += windows
			? "echo " + line.replace("<", "^<").replace(">", "^>") + "\r\n"
			: "printf '%s\\n' '" + line + "'\n";
		Files.writeString(script, text + (windows ? "exit /b 1\r\n" : "exit 1\n"));
		if (!windows && !script.toFile().setExecutable(true)) throw new AssertionError("fixture executable permission");
		return script;
	}

	private static String line(int index, String name) {
		return "[h264_nvenc @ 0x123] [ GPU #" + index + " - < " + name + " > has Compute SM 8.9 ]\n";
	}

	private static void check(int expected, List<String> names, int selection, String log) {
		int actual = GpuDevices.matchIndex(names, selection, log);
		if (actual != expected) throw new AssertionError("selection " + selection + ": " + actual + " != " + expected);
	}
}
