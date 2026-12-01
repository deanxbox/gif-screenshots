"""Smart-target integration checks. Run: python tests/smart-target.py [--ffmpeg path].

Requires Java, FFmpeg (libx264, libwebp_anim and libaom-av1), and Pillow.
"""
import argparse
import hashlib
import subprocess
import tempfile
from pathlib import Path

from PIL import Image


ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "src/main/java/io/github/dean/gifscreenshots"


def run(*args, timeout=120):
    result = subprocess.run(args, capture_output=True, timeout=timeout)
    if result.returncode:
        raise RuntimeError(result.stderr.decode(errors="replace"))
    return result.stdout


def digest(path):
    return hashlib.sha256(path.read_bytes()).digest()


def decoded(path):
    with Image.open(path) as image:
        frames, duration = [], 0
        for index in range(image.n_frames):
            image.seek(index)
            frames.append(image.convert("RGBA").tobytes())
            duration += image.info.get("duration", 0)
        return image.size, frames, duration


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--ffmpeg", default="ffmpeg")
    parser.add_argument("--nvenc-gpu", type=int, default=-1, help="Also exercise AVIF exports on this NVENC device")
    args = parser.parse_args()
    ffmpeg = args.ffmpeg
    with tempfile.TemporaryDirectory(prefix="smart target ") as directory:
        tmp = Path(directory)
        scratch = tmp / "scratch"
        scratch.mkdir()
        harness = tmp / "SmartTargetCheck.java"
        harness.write_text('''
import io.github.dean.gifscreenshots.OutputEncoder;
import io.github.dean.gifscreenshots.OutputFormat;
import io.github.dean.gifscreenshots.EncodingMode;
import java.nio.file.Path;
import java.util.List;
public class SmartTargetCheck {
    public static void main(String[] a) throws Exception {
        if (!OutputFormat.BOTH.formats().equals(List.of(OutputFormat.GIF, OutputFormat.WEBP)) ||
            !OutputFormat.GIF.formats().equals(List.of(OutputFormat.GIF)) ||
            !OutputFormat.WEBP.formats().equals(List.of(OutputFormat.WEBP)) ||
            !OutputFormat.AVIF.formats().equals(List.of(OutputFormat.AVIF)))
            throw new AssertionError("formats mapping");
        if (a[0].equals("mapping")) {
            int[][] presets = {{70,34},{80,28},{90,20},{100,0}};
            for (var mode : EncodingMode.values()) {
                int[] expected = presets[mode.ordinal()];
                if (mode.webpQuality != expected[0] || mode.avifCrf != expected[1])
                    throw new AssertionError("preset table " + mode);
                for (int gpu : new int[]{-1, 0, 1}) {
                    var cmd = OutputFormat.AVIF.conversionCommand("ffmpeg",Path.of("in"),Path.of("out"),mode,gpu);
                    boolean hardware = gpu >= 0 && mode != EncodingMode.LOSSLESS;
                    if (!cmd.contains(hardware ? "av1_nvenc" : "libaom-av1")) throw new AssertionError("AVIF device/mode");
                    if (hardware && (!cmd.get(cmd.indexOf("-gpu")+1).equals(""+gpu) ||
                            !cmd.get(cmd.indexOf("-cq")+1).equals(""+expected[1]) || cmd.contains("-aom-params") || cmd.contains("-crf")))
                        throw new AssertionError("NVENC options");
                    for (var other : List.of(OutputFormat.GIF, OutputFormat.WEBP))
                        if (!other.conversionCommand("ffmpeg",Path.of("in"),Path.of("out"),mode,gpu).equals(
                                other.conversionCommand("ffmpeg",Path.of("in"),Path.of("out"),mode)))
                            throw new AssertionError("GPU changes other formats");
                }
                for (int rank=0; rank<=100; rank++) {
                    if (mode.webpQuality(rank)>expected[0] || mode.avifCrf(rank)<expected[1])
                        throw new AssertionError("quality exceeds selected mode " + mode + " rank " + rank);
                    if (rank>0 && (mode.webpQuality(rank)<mode.webpQuality(rank-1) ||
                            mode.avifCrf(rank)>mode.avifCrf(rank-1))) throw new AssertionError("rank monotonicity");
                }
                for (var format : List.of(OutputFormat.WEBP, OutputFormat.AVIF)) {
                    var cmd = format.conversionCommand("ffmpeg",Path.of("in.mkv"),Path.of("out"),mode);
                    if (format==OutputFormat.WEBP) {
                        if (!cmd.get(cmd.indexOf("-lossless")+1).equals(mode==EncodingMode.LOSSLESS?"1":"0"))
                            throw new AssertionError("WebP mode flag");
                        if (mode!=EncodingMode.LOSSLESS && !cmd.get(cmd.indexOf("-quality")+1).equals(""+expected[0]))
                            throw new AssertionError("WebP preset quality");
                    } else if (!cmd.get(cmd.indexOf("-crf")+1).equals(""+expected[1]) ||
                            !cmd.get(cmd.indexOf("-aom-params")+1).equals(mode==EncodingMode.LOSSLESS?"lossless=1":"lossless=0"))
                        throw new AssertionError("AVIF preset");
                }
                if (!OutputFormat.GIF.conversionCommand("ffmpeg",Path.of("in"),Path.of("out"),mode).equals(
                        OutputFormat.GIF.conversionCommand("ffmpeg",Path.of("in"),Path.of("out"),EncodingMode.LOSSLESS)))
                    throw new AssertionError("mode changes GIF");
            }
            return;
        }
        var r = OutputEncoder.convert(OutputFormat.valueOf(a[0]), a[1], Path.of(a[2]),
            Path.of(a[3]), Long.parseLong(a[4]), Integer.parseInt(a[5]), Integer.parseInt(a[6]), a.length > 7 ? EncodingMode.valueOf(a[7]) : EncodingMode.BALANCED,
            a.length > 8 ? Integer.parseInt(a[8]) : -1);
        System.out.printf("%d,%s,%d,%d,%d,%d%n", r.bytes(), r.targetMet(),
            r.width(), r.fps(), r.quality(), r.attempts());
    }
}
''', encoding="utf-8")
        run("javac", "-d", str(tmp), str(harness), str(SOURCE / "OutputFormat.java"),
            str(SOURCE / "OutputEncoder.java"), str(SOURCE / "EncodingMode.java"))

        def invoke(fmt, source, output, target, input_width=128, mode="BALANCED", gpu=-1):
            before = digest(source)
            before_scratch = set(scratch.iterdir())
            before_files = set(tmp.iterdir())
            process = subprocess.run(["java", f"-Djava.io.tmpdir={scratch}", "-cp", str(tmp),
                         "SmartTargetCheck", fmt, ffmpeg, str(source), str(output),
                         str(target), str(input_width), "15", mode, str(gpu)], capture_output=True, timeout=120)
            assert process.returncode == 0, process.stderr.decode(errors="replace")
            if gpu >= 0 and input_width >= 320 and target == 0 and mode != "LOSSLESS":
                assert b"retrying" not in process.stderr, "hardware baseline unexpectedly fell back to CPU"
            if gpu == 999 or (gpu >= 0 and input_width == 128 and mode != "LOSSLESS"):
                assert b"retrying" in process.stderr, "expected one logged CPU fallback"
                assert process.stderr.count(b"retrying") == 1, "repeated failed hardware attempts"
            result = process.stdout
            fields = result.decode().strip().split(",")
            assert len(fields) == 6, result
            size, met, width, fps, quality, attempts = fields
            size, width, fps, quality, attempts = map(int, (size, width, fps, quality, attempts))
            assert met in ("true", "false")
            assert output.is_file() and size == output.stat().st_size
            assert 1 <= width <= input_width and 1 <= fps <= 15 and 0 <= quality <= 100
            assert 1 <= attempts <= 16
            assert digest(source) == before, "source changed"
            assert set(scratch.iterdir()) == before_scratch, "scratch files left behind"
            assert set(tmp.iterdir()) - before_files <= {output}, "temporary files left beside output"
            return size, met == "true", width, fps, quality, attempts

        run("java", "-cp", str(tmp), "SmartTargetCheck", "mapping")
        print("PASS mappings, exact presets, GIF invariance, and every smart rank stays at/below selected quality")
        source = tmp / "source.mkv"
        run(ffmpeg, "-y", "-v", "error", "-f", "lavfi", "-i",
            "testsrc2=s=128x96:r=15", "-frames:v", "15", "-pix_fmt", "yuv444p",
            "-c:v", "libx264", "-preset", "ultrafast", "-crf", "10", "-threads", "2", str(source))
        raw = run(ffmpeg, "-v", "error", "-i", str(source), "-f", "rawvideo", "-pix_fmt", "rgba", "-")
        frame_bytes = 128 * 96 * 4
        if args.nvenc_gpu >= 0:
            gpu_source = tmp / "gpu-source.mkv"
            run(ffmpeg,"-y","-v","error","-i",str(source),"-vf","scale=320:240","-c:v","ffv1",str(gpu_source))
            gpu_raw = run(ffmpeg,"-v","error","-i",str(gpu_source),"-f","rawvideo","-pix_fmt","rgba","-")
            gpu_frame_bytes = 320*240*4
            for mode in ("COMPACT", "BALANCED", "HIGH_QUALITY", "LOSSLESS"):
                baseline = tmp / ("gpu-baseline-" + mode + ".avif")
                full = invoke("AVIF", gpu_source, baseline, 0, input_width=320, mode=mode, gpu=args.nvenc_gpu)
                size, frames, duration = decoded(baseline)
                assert size == (320,240) and len(frames) == 15 and abs(duration-1000) <= 30
                if mode == "LOSSLESS":
                    assert frames == [gpu_raw[i:i+gpu_frame_bytes] for i in range(0,len(gpu_raw),gpu_frame_bytes)], "GPU selection broke CPU lossless"
                for target in (full[0], full[0]*3//4, 1):
                    output = tmp / (f"gpu-{mode}-{target}.avif")
                    result = invoke("AVIF",gpu_source,output,target,input_width=320,mode=mode,gpu=args.nvenc_gpu)
                    dimensions, images, elapsed = decoded(output)
                    assert images and dimensions[0] == result[2]
                    assert abs(elapsed-1000) <= max(100,1000//result[3])
                    assert result[1] == (result[0] <= target)
                    if target == full[0]:
                        assert result[5] == 1 and decoded(output) == (size,frames,duration)
                    elif target > 1:
                        assert result[1] and result[5] > 1
                    else:
                        assert not result[1] and result[5] > 1
                print(f"PASS GPU {args.nvenc_gpu} AVIF {mode}: animation, timing, fitting/reduced/impossible targets, lossless retention and cleanup")
            for gpu, label in ((args.nvenc_gpu,"small-dimensions"),(999,"unavailable-device")):
                output = tmp / (label + ".avif")
                result = invoke("AVIF",source,output,0,gpu=gpu)
                assert result[5] == 1 and len(decoded(output)[1]) == 15
                cpu = tmp / (label + "-cpu.avif")
                invoke("AVIF",source,cpu,0)
                assert decoded(output) == decoded(cpu), "fallback differs from CPU baseline"
                print(f"PASS AVIF {label}: failed NVENC falls back to CPU without changing source or leaving scratch")
        for fmt, mode in [("GIF", "BALANCED")] + [
                (fmt, mode) for fmt in ("WEBP", "AVIF")
                for mode in ("COMPACT", "BALANCED", "HIGH_QUALITY", "LOSSLESS")]:
            baseline = tmp / ("baseline-" + mode + "." + fmt.lower())
            full = invoke(fmt, source, baseline, 0, mode=mode)
            assert full[5] == 1 and full[2:4] == (128, 15), full
            size, frames, duration = decoded(baseline)
            assert size == (128, 96) and len(frames) == 15 and abs(duration - 1000) <= 30
            if fmt in ("WEBP", "AVIF") and mode == "LOSSLESS":
                assert frames == [raw[i:i + frame_bytes] for i in range(0, len(raw), frame_bytes)]
                if fmt == "WEBP":
                    assert b"VP8L" in baseline.read_bytes()
            if fmt in ("WEBP", "AVIF") and mode != "LOSSLESS":
                assert frames != [raw[i:i + frame_bytes] for i in range(0, len(raw), frame_bytes)], "lossy mode not applied"
                if fmt == "WEBP":
                    assert b"VP8 " in baseline.read_bytes(), "not lossy WebP"
            fitting = tmp / ("fitting-" + mode + "." + fmt.lower())
            fit = invoke(fmt, source, fitting, full[0], mode=mode)
            assert fit[1] and fit[5] == 1, fit
            assert decoded(fitting) == (size, frames, duration), "fitting baseline changed decoded pixels or timing"
            reduced = tmp / ("reduced-" + mode + "." + fmt.lower())
            target = full[0] * 3 // 4
            smart = invoke(fmt, source, reduced, target, mode=mode)
            assert smart[1] and smart[0] <= target and smart[5] > 1, (fmt, target, smart)
            dimensions, reduced_frames, reduced_duration = decoded(reduced)
            assert dimensions[0] == smart[2] and dimensions[0] <= 128 and dimensions[1] <= 96
            assert reduced_frames and abs(reduced_duration - 1000) <= max(100, 1000 // smart[3])
            tiny = tmp / ("tiny-" + mode + "." + fmt.lower())
            fallback = invoke(fmt, source, tiny, 1, mode=mode)
            assert not fallback[1] and fallback[0] > 1 and fallback[5] > 1, fallback
            assert fallback[0] <= full[0], "fallback larger than tested baseline"
            assert decoded(tiny)[1], "fallback is not decodable"
            print(f"PASS {fmt} {mode}: preset baseline, fitting and reduced targets, tiny fallback, source and cleanup")

        for name, dimensions, frame_count, input_width in (
                ("single", "128x96", 1, 128), ("wide", "320x180", 15, 320)):
            clip = tmp / (name + ".mkv")
            run(ffmpeg, "-y", "-v", "error", "-f", "lavfi", "-i",
                f"testsrc2=s={dimensions}:r=15", "-frames:v", str(frame_count),
                "-pix_fmt", "yuv444p", "-c:v", "libx264", "-preset", "ultrafast",
                "-crf", "10", "-threads", "2", str(clip))
            for fmt in ("GIF", "WEBP", "AVIF"):
                output = tmp / (name + "." + fmt.lower())
                result = invoke(fmt, clip, output, 1, input_width)
                size, frames, _ = decoded(output)
                assert not result[1] and result[0] > 0 and frames, (name, fmt, result)
                assert size[0] == result[2], (name, fmt, size, result)
                if name == "single":
                    assert len(frames) == 1, (fmt, len(frames))
                else:
                    assert size[0] < input_width, (fmt, size, result)
                print(f"PASS {fmt} {name}: decodable tiny-target fallback, {size[0]}x{size[1]}")

        before = digest(source)
        blocked = tmp / "blocked.webp"
        blocked.mkdir()
        scratch_before, files_before = set(scratch.iterdir()), set(tmp.iterdir())
        failure = subprocess.run(["java", f"-Djava.io.tmpdir={scratch}", "-cp", str(tmp),
                                  "SmartTargetCheck", "WEBP", str(tmp / "missing-ffmpeg"), str(source), str(tmp / "missing.webp"),
                                  "100", "128", "15"], capture_output=True, timeout=120)
        assert failure.returncode != 0 and b"missing-ffmpeg" in failure.stderr, "expected missing executable failure"
        assert digest(source) == before and blocked.is_dir(), "failure damaged source or destination"
        assert set(scratch.iterdir()) == scratch_before and set(tmp.iterdir()) == files_before, "failure left scratch files"
        print("PASS conversion failure preserves source and cleans scratch")
        failure = subprocess.run(["java", f"-Djava.io.tmpdir={scratch}", "-cp", str(tmp),
                                  "SmartTargetCheck", "WEBP", ffmpeg, str(source), str(blocked),
                                  "100", "128", "15"], capture_output=True, timeout=120)
        assert failure.returncode != 0 and b"Output is a directory" in failure.stderr, failure.stderr
        assert digest(source) == before and blocked.is_dir(), "directory failure damaged source or destination"
        assert set(scratch.iterdir()) == scratch_before and set(tmp.iterdir()) == files_before, "directory failure left scratch files"
        print("PASS real ffmpeg configuration rejects directory output and preserves source")


if __name__ == "__main__":
    main()


