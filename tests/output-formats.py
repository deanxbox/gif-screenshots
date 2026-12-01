"""Real encoder checks using production commands. Requires Java 25, FFmpeg and Pillow.

Run: python tests/output-formats.py [--ffmpeg path]
"""

import argparse
import base64
import hashlib
import subprocess
import tempfile
from pathlib import Path

from PIL import Image


def run(*args):
    result = subprocess.run(args, capture_output=True, timeout=60)
    if result.returncode:
        raise RuntimeError(result.stdout.decode(errors="replace") + result.stderr.decode(errors="replace"))
    return result.stdout


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--ffmpeg", default="ffmpeg")
    ffmpeg = parser.parse_args().ffmpeg
    root = Path(__file__).resolve().parents[1]
    with tempfile.TemporaryDirectory(prefix="output formats ") as directory:
        tmp = Path(directory)
        # Compile the production normalization methods without loading Fabric/Minecraft.
        config = (root / "src/main/java/io/github/dean/gifscreenshots/Config.java").read_text()
        assert "public EncodingMode encodingMode = EncodingMode.BALANCED;" in config, "new and legacy config default"
        methods = config[config.index("\tpublic void clamp()") : config.index("\tpublic void save()")]
        check = tmp / "ConfigFormatsCheck.java"
        check.write_text('''
import io.github.dean.gifscreenshots.OutputFormat;
import io.github.dean.gifscreenshots.EncodingMode;
import io.github.dean.gifscreenshots.GpuDevices;
import java.util.*;
public class ConfigFormatsCheck {
    static final int MAX_SECONDS=30, MAX_FPS=30, MIN_WIDTH=160, MAX_WIDTH=1920;
    int seconds=5, fps=15, width=1280, corner=1, device=0, targetMb=10;
    OutputFormat format=OutputFormat.GIF;
    EncodingMode encodingMode=EncodingMode.BALANCED;
    EnumSet<OutputFormat> formats;
''' + methods + '''
    public static void main(String[] args) {
        var c = new ConfigFormatsCheck();
        if (!c.selectedFormats().equals(List.of(OutputFormat.GIF)) || c.encodingMode != EncodingMode.BALANCED)
            throw new AssertionError("default");
        c.encodingMode = null; c.clamp();
        if (c.encodingMode != EncodingMode.BALANCED) throw new AssertionError("null mode fallback");
        for (var legacy : OutputFormat.values()) {
            c = new ConfigFormatsCheck(); c.format = legacy;
            if (!c.selectedFormats().equals(legacy.formats()) || c.format != null)
                throw new AssertionError("migration: " + legacy);
        }
        c.formats = EnumSet.of(OutputFormat.BOTH, OutputFormat.AVIF);
        if (!c.selectedFormats().equals(List.of(OutputFormat.GIF, OutputFormat.WEBP, OutputFormat.AVIF)))
            throw new AssertionError("normalize BOTH");
        var snapshot = c.selectedFormats();
        c.formats.clear();
        if (!c.selectedFormats().equals(List.of(OutputFormat.GIF)) || snapshot.size() != 3)
            throw new AssertionError("empty fallback or snapshot");
        c.formats = EnumSet.of(OutputFormat.AVIF); c.format = OutputFormat.BOTH;
        if (!c.selectedFormats().equals(List.of(OutputFormat.AVIF))) throw new AssertionError("new selection priority");
    }
}
''', encoding="utf-8")
        harness = tmp / "FormatCommand.java"
        harness.write_text('''
import io.github.dean.gifscreenshots.OutputFormat;
import io.github.dean.gifscreenshots.EncodingMode;
import io.github.dean.gifscreenshots.GpuDevices;
import io.github.dean.gifscreenshots.OutputEncoder;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
public class FormatCommand {
    public static void main(String[] args) {
        var format = OutputFormat.valueOf(args[0]);
        if (!format.extension().equals(args[0].toLowerCase(java.util.Locale.ROOT)))
            throw new AssertionError("extension");
        for (var arg : format.conversionCommand(args[1], Path.of(args[2]), Path.of(args[3]), EncodingMode.LOSSLESS))
            System.out.println(Base64.getEncoder().encodeToString(arg.getBytes(StandardCharsets.UTF_8)));
    }
}
''', encoding="utf-8")
        run("javac", "-d", str(tmp), str(harness), str(check), str(root /
            "src/main/java/io/github/dean/gifscreenshots/OutputFormat.java"), str(root /
            "src/main/java/io/github/dean/gifscreenshots/OutputEncoder.java"), str(root /
            "src/main/java/io/github/dean/gifscreenshots/EncodingMode.java"), str(root /
            "src/main/java/io/github/dean/gifscreenshots/GpuDevices.java"))

        run("java", "-cp", str(tmp), "ConfigFormatsCheck")
        print("PASS config: defaults, legacy migration, normalization, empty fallback, immutable snapshot")

        def command(fmt, video, output):
            encoded = run("java", "-cp", str(tmp), "FormatCommand", fmt, ffmpeg, str(video), str(output))
            return [base64.b64decode(line).decode() for line in encoded.splitlines()]

        for fps, frames in ((1, 1), (15, 15), (30, 30)):
            video = tmp / f"source {fps}.mkv"
            run(ffmpeg, "-y", "-v", "error", "-f", "lavfi", "-i",
                f"testsrc2=s=128x96:r={fps}", "-frames:v", str(frames),
                "-vf", "scale=64:-2:flags=bicubic", "-pix_fmt", "yuv444p",
                "-c:v", "libx264", "-preset", "ultrafast", "-crf", "10", "-threads", "2", str(video))
            expected = run(ffmpeg, "-v", "error", "-i", str(video), "-f", "rawvideo", "-pix_fmt", "rgba", "-")
            size = 64 * 48 * 4
            assert len(expected) == frames * size
            for fmt in ("GIF", "WEBP", "AVIF"):
                output = tmp / ("result." + fmt.lower())
                args = command(fmt, video, output)
                run(*args)
                with Image.open(output) as image:
                    assert image.size == (64, 48), (fmt, image.size)
                    assert image.n_frames == frames, (fmt, image.n_frames, frames)
                    duration = 0
                    for index in range(image.n_frames):
                        image.seek(index)
                        rgba = image.convert("RGBA").tobytes()
                        duration += image.info.get("duration", 0)
                        if fmt in ("WEBP", "AVIF"):
                            assert rgba == expected[index * size:(index + 1) * size], (fps, index, "pixels differ")
                    if frames > 1:
                        if fmt != "AVIF":
                            assert image.info.get("loop") == 0, (fmt, "not looping")
                        else:
                            # Pillow exposes AVIF frames/durations, but not its repeat metadata.
                            assert args[-3:-1] == ["-loop", "0"], "AVIF infinite loop not configured"
                        assert abs(duration - frames * 1000 / fps) <= (2 if fmt == "WEBP" else 30), (fmt, duration)
                if fmt == "WEBP":
                    data = output.read_bytes()
                    assert b"VP8L" in data and b"VP8 " not in data, "not lossless WebP"
                    if frames > 1:
                        assert b"ANIM" in data and b"ANMF" in data, "missing WebP animation chunks"
                print(f"PASS {fmt}: {fps} fps, {frames} frames, 64x48" +
                      (", exact decoded RGB match" if fmt in ("WEBP", "AVIF") else ""))

        before = hashlib.sha256(video.read_bytes()).digest()
        blocked = tmp / "directory.webp"
        blocked.mkdir()
        result = subprocess.run(command("WEBP", video, blocked), capture_output=True, timeout=20)
        assert result.returncode != 0 and result.stderr, "expected conversion error"
        assert hashlib.sha256(video.read_bytes()).digest() == before, "intermediate changed on failure"
        print("PASS conversion failure: diagnostics returned, source MKV unchanged")

        # Exercise the real worker method with only its game-facing messages stubbed.
        recorder = (root / "src/main/java/io/github/dean/gifscreenshots/GifRecorder.java").read_text()
        worker = recorder[recorder.index("\tprivate static void encode("):
                          recorder.index("\tprivate static void message(")]
        status = recorder[recorder.index("\tpublic static boolean isRecording()"):
                          recorder.index("\t/** True when the REC badge")]
        worker = worker.replace("var result = OutputEncoder.convert", '''if (!part.name().equals(exports.get(q))) throw new AssertionError("wrong export phase");
                    var result = OutputEncoder.convert''')
        capture_tmp = tmp / "capture-temp"
        capture_tmp.mkdir()
        failure_check = tmp / "EncoderFailureCheck.java"
        failure_check.write_text('''
import io.github.dean.gifscreenshots.OutputFormat;
import io.github.dean.gifscreenshots.EncodingMode;
import io.github.dean.gifscreenshots.GpuDevices;
import io.github.dean.gifscreenshots.OutputEncoder;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
public class EncoderFailureCheck {
    private record Frame(byte[] rgba, long ns) {}
    private static final Frame END = new Frame(null, 0);
    private static boolean recording;
    private static BlockingQueue<Frame> queue;
    private static final java.util.concurrent.locks.ReentrantLock EXPORT_LOCK = new java.util.concurrent.locks.ReentrantLock(true);
    private static final ConcurrentMap<BlockingQueue<Frame>, String> exports = new ConcurrentHashMap<>();
    static class Minecraft {}
    static class Config { static List<String> gpus() { return List.of(); } }
    static class Component {
        String text;
        Component(String text) { this.text = text; }
        static Component empty() { return new Component(""); }
        String getString() { return text; }
        static Component translatable(String key, Object... args) {
            return new Component(key + Arrays.toString(args));
        }
        Component append(Object value) { text += value; return this; }
        public String toString() { return text; }
    }
    static class Logger {
        void info(String text, Object... args) {}
        void error(String text, Object... args) {}
        void warn(String text, Object... args) {}
    }
    static class GifScreenshotsClient { static Logger LOGGER = new Logger(); }
    static String messages = "";
    static void message(Minecraft mc, Component c) { messages += c.text; }
''' + status + worker + '''
    public static void main(String[] args) throws Exception {
        var otherJob = new ArrayBlockingQueue<Frame>(2);
        if (processingFormats() != null) throw new AssertionError("idle state");
        exports.put(otherJob, "");
        if (!processingFormats().equals("")) throw new AssertionError("video processing state");
        exports.put(otherJob, "AVIF");
        var concurrentJob = new ArrayBlockingQueue<Frame>(2);
        exports.put(concurrentJob, "WEBP");
        if (!processingFormats().equals("AVIF + WEBP")) throw new AssertionError("concurrent labels");
        exports.remove(concurrentJob);
        File scratch = new File(System.getProperty("java.io.tmpdir"));
        for (boolean empty : new boolean[] {false, true}) {
            messages = "";
            var q = new ArrayBlockingQueue<Frame>(2);
            if (!empty) q.add(new Frame(new byte[64 * 48 * 4], 0));
            q.add(END);
            File output = new File(args[1], empty ? "empty.webp" : "blocked.webp");
            if (!empty) {
                if (!output.mkdir()) throw new AssertionError("fixture directory");
                new File(output, "keep").createNewFile();
            }
            var task = new FutureTask<Void>(() -> {
                encode(new Minecraft(), q, new ArrayBlockingQueue<byte[]>(2),
                    64, 48, output, List.of(OutputFormat.WEBP), 15, 64, args[0], -1, 66666667L, 0, EncodingMode.BALANCED, false, () -> true);
                return null;
            });
            Thread thread = new Thread(task);
            thread.setDaemon(true);
            thread.start();
            task.get(20, TimeUnit.SECONDS);
            if (!q.isEmpty() || !messages.contains("gif-screenshots.failed"))
                throw new AssertionError("missing failure feedback or queue not drained");
            if (exports.size() != 1 || !processingFormats().equals("AVIF"))
                throw new AssertionError("failure cleared another job or retained its own status");
            var intermediates = scratch.listFiles();
            if (!empty && (intermediates.length != 1 || intermediates[0].length() == 0 ||
                    !messages.contains(intermediates[0].getAbsolutePath()) ||
                    !messages.contains("gif-screenshots.recovery")))
                throw new AssertionError("capture not retained with recovery feedback");
        }
        for (int mask = 1; mask <= 9; mask++) {
            String mode = "selection-" + mask;
            var formats = new ArrayList<OutputFormat>();
            int selection = mask > 7 ? 7 : mask;
            for (var f : List.of(OutputFormat.GIF, OutputFormat.WEBP, OutputFormat.AVIF))
                if ((selection & (1 << f.ordinal())) != 0) formats.add(f);
            messages = "";
            var q = new ArrayBlockingQueue<Frame>(2);
            q.add(new Frame(new byte[64 * 48 * 4], 0));
            q.add(END);
            File output = new File(args[1], mode + "." + formats.getFirst().extension());
            if (mask == 9) {
                output.mkdir();
                new File(output, "keep").createNewFile();
            }
            int tempCount = scratch.list().length;
            encode(new Minecraft(), q, new ArrayBlockingQueue<byte[]>(2),
                64, 48, output, formats, 15, 64, args[0], -1, 66666667L,
                mask == 8 ? 10000 : 0, EncodingMode.BALANCED, mask >= 5, () -> true);
            if (EXPORT_LOCK.isLocked()) throw new AssertionError("sequential export lock leaked");
            for (var f : List.of(OutputFormat.GIF, OutputFormat.WEBP, OutputFormat.AVIF)) {
                var file = new File(args[1], mode + "." + f.extension());
                if (mask == 9 && f == OutputFormat.GIF) continue;
                if (file.isFile() != formats.contains(f)) throw new AssertionError("selection mismatch: " + f);
            }
            if (exports.size() != 1 || !processingFormats().equals("AVIF"))
                throw new AssertionError("status cleanup affected another job");
            if (mask == 9) {
                if (!output.isDirectory() || scratch.list().length != tempCount + 1 ||
                        !messages.contains("gif-screenshots.failed") || !messages.contains("gif-screenshots.recovery"))
                    throw new AssertionError("partial failure not retained and reported");
            } else if (!output.isFile() || scratch.list().length != tempCount ||
                    messages.contains("gif-screenshots.failed") ||
                    (mask == 8 && !messages.contains("gif-screenshots.target.met"))) {
                throw new AssertionError("combined output failure");
            }
        }
        exports.remove(otherJob);
        if (processingFormats() != null) throw new AssertionError("not idle after all jobs");
        for (File file : new File(args[1]).listFiles())
            if (file.getName().endsWith(".tmp.mkv") || file.getName().startsWith(".gif-"))
                throw new AssertionError("temporary recording leaked to screenshots");
    }
}
''', encoding="utf-8")
        run("javac", "-cp", str(tmp), "-d", str(tmp), str(failure_check))
        run("java", f"-Djava.io.tmpdir={capture_tmp}", "-cp", str(tmp), "EncoderFailureCheck", ffmpeg, str(tmp))
        print("PASS processing status: idle, draining, format stages, concurrent-job isolation, success/failure cleanup")
        print("PASS temp storage: successful jobs clean up outside screenshots; failed jobs keep recovery video with full path")
        print("PASS recorder worker: conversion failure retains MKV and reports recovery; empty capture does not hang; all seven selections and smart all-three write selected files; partial failures retain MKV")


if __name__ == "__main__":
    main()
