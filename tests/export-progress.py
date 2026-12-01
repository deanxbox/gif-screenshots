"""Production progress parser/process tests and real animated exports; not a Minecraft HUD test."""
import argparse
import json
import os
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "src/main/java/io/github/dean/gifscreenshots"


def run(*args):
    result = subprocess.run(args, capture_output=True, timeout=120)
    if result.returncode:
        raise RuntimeError(result.stdout.decode(errors="replace") + result.stderr.decode(errors="replace"))
    return result.stdout.decode()


def fixture(tmp, mode):
    script = tmp / (mode + ".py")
    script.write_text("""
import sys,time
from pathlib import Path
mode=MODE
count=Path(COUNT)
with count.open('a') as f: f.write('called\\n')
if mode=='legacy' and '-stats_enc_pre' in sys.argv:
    print("Unrecognized option 'stats_enc_pre'.",flush=True)
    sys.exit(1)
key='frame' if mode=='legacy' else 'gif_frame'
for value in ['N/A','-1','0','5','4','999999999999999999999999']:
    print(key+'='+value,flush=True)
if mode=='live':
    until=time.monotonic()+10
    while not Path(GATE).exists():
        if time.monotonic()>until: raise RuntimeError('callback did not run while encoding')
        time.sleep(.01)
print(key+'=99999',flush=True)
print('progress=end',flush=True)
if mode=='failure':
    print('fixture conversion failure',flush=True)
    sys.exit(1)
Path(sys.argv[-1]).write_bytes(b'fixture')
""".replace("MODE", repr(mode)).replace("COUNT", repr(str(tmp / (mode + ".count")))))
    text = script.read_text().replace("GATE", repr(str(tmp / "gate")))
    script.write_text(text)
    wrapper = tmp / (mode + (".cmd" if os.name == "nt" else ".sh"))
    wrapper.write_text(f'@echo off\r\n"{sys.executable}" "{script}" %*\r\n' if os.name == "nt" else
                       f'#!/bin/sh\nexec "{sys.executable}" "{script}" "$@"\n')
    wrapper.chmod(0o755)
    return wrapper


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--nvenc-gpu", type=int, default=-1)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="export-progress-") as directory:
        tmp = Path(directory)
        scratch = tmp / "scratch"
        scratch.mkdir()
        harness = tmp / "ExportProgressCheck.java"
        harness.write_text(r'''
package io.github.dean.gifscreenshots;
import java.nio.file.*;
import java.util.*;
public class ExportProgressCheck {
    record Update(int percent, int pass) {}
    public static void main(String[] a) throws Exception {
        if (OutputEncoder.progressPercent("gif_frame=5",10,1000000)!=50 ||
            OutputEncoder.progressPercent("frame=10",10,1000000)!=99 ||
            OutputEncoder.progressPercent("out_time_us=500000",10,1000000)!=50 ||
            OutputEncoder.progressPercent("progress=end",10,1000000)!=-1 ||
            OutputEncoder.progressPercent("gif_frame=N/A",10,1000000)!=-1 ||
            OutputEncoder.progressPercent("gif_frame=-1",10,1000000)!=-1 ||
            OutputEncoder.progressPercent("gif_frame=9223372036854775807",10,1000000)!=99 ||
            OutputEncoder.progressPercent("gif_frame=5",0,0)!=-1)
            throw new AssertionError("progress parser");
        var format=OutputFormat.valueOf(a[0]);
        boolean fails=a[4].equals("failure");
        int frames=Integer.parseInt(a[5]);
        int width=a[4].equals("hardware-progress") ? 320 : 64;
        var updates=new ArrayList<Update>();
        Path output=Path.of(a[3]);
        try {
            var result=OutputEncoder.convert(format,a[1],Path.of(a[2]),output,Long.parseLong(a[6]),
                width,10,EncodingMode.BALANCED,Integer.parseInt(a[7]),frames,(percent,pass)-> {
                    if (percent==100 && !Files.isRegularFile(output)) throw new AssertionError("premature completion");
                    if (a[4].equals("live") && percent==50) {
                        try { Files.writeString(output.getParent().resolve("gate"),"live"); }
                        catch (Exception e) { throw new RuntimeException(e); }
                    }
                    updates.add(new Update(percent,pass));
                });
            if (fails) throw new AssertionError("failure not reported");
            if (updates.getLast().percent()!=100 || updates.stream().filter(u->u.percent()==100).count()!=1)
                throw new AssertionError("missing or early completion: "+updates);
            if (Long.parseLong(a[6])>0 && updates.getLast().pass()<2) throw new AssertionError("smart pass missing");
            if (a[4].equals("hardware-progress") && updates.getLast().pass()!=1)
                throw new AssertionError("hardware progress test fell back to CPU");
        } catch (java.io.IOException e) {
            if (!fails || !e.getMessage().contains("fixture conversion failure")) throw e;
            if (updates.stream().anyMatch(u->u.percent()==100) || Files.exists(output))
                throw new AssertionError("failure presented as completed");
        }
        if (updates.getFirst().percent()!=0 || updates.getFirst().pass()!=1 ||
                updates.stream().noneMatch(u->u.percent()>0 && u.percent()<99))
            throw new AssertionError("missing intermediate progress: "+updates);
        Update previous=updates.getFirst();
        for (var update:updates) {
            if (update.percent()<0 || update.percent()>100 || update.pass()<previous.pass() ||
                (update.pass()==previous.pass() && update.percent()<previous.percent()))
                throw new AssertionError("progress went backwards: "+updates);
            if (update.pass()>previous.pass() && update.percent()!=0) throw new AssertionError("pass not reset");
            previous=update;
        }
        if (Files.list(Path.of(System.getProperty("java.io.tmpdir"))).findAny().isPresent())
            throw new AssertionError("scratch leaked");
        if (a[4].startsWith("real-")) {
            OutputEncoder.convert(format,a[1],Path.of(a[2]),output.resolveSibling("baseline."+format.extension()),
                0,64,10,EncodingMode.BALANCED,-1);
        }
        System.out.println("PASS "+format+" "+a[4]+": "+updates.size()+" updates, "+updates.getLast().pass()+" pass(es)");
    }
}
''', encoding="utf-8")
        run("javac", "-d", str(tmp), str(harness), *(str(SOURCE / name) for name in
            ("OutputEncoder.java", "OutputFormat.java", "EncodingMode.java", "GpuDevices.java")))
        video = tmp / "input.mkv"
        run("ffmpeg", "-v", "error", "-f", "lavfi", "-i", "testsrc2=s=64x48:r=10:d=1", "-c:v", "libx264", str(video))

        def check(fmt, executable, mode, target=0, gpu=-1):
            output = tmp / (mode + "." + fmt.lower())
            input_video = video
            if mode == "hardware-progress":
                input_video = tmp / "hardware.mkv"
                run("ffmpeg", "-v", "error", "-f", "lavfi", "-i", "testsrc2=s=320x240:r=10:d=1",
                    "-c:v", "libx264", str(input_video))
            text = run("java", f"-Djava.io.tmpdir={scratch}", "-cp", str(tmp),
                       "io.github.dean.gifscreenshots.ExportProgressCheck", fmt, str(executable), str(input_video),
                       str(output), mode, "10", str(target), str(gpu))
            print(text.strip())
            if mode.startswith("real-"):
                from PIL import Image
                with Image.open(output) as actual, Image.open(tmp / ("baseline." + fmt.lower())) as baseline:
                    assert actual.n_frames == baseline.n_frames == 10
                    for index in range(10):
                        actual.seek(index)
                        baseline.seek(index)
                        assert actual.convert("RGBA").tobytes() == baseline.convert("RGBA").tobytes()
                        assert actual.info.get("duration") == baseline.info.get("duration")

        for fmt in ("GIF", "WEBP", "AVIF"):
            check(fmt, "ffmpeg", "real-" + fmt)
            check(fmt, "ffmpeg", "smart-" + fmt, target=1)
        check("AVIF", "ffmpeg", "hardware-fallback", gpu=999)
        if args.nvenc_gpu >= 0:
            check("AVIF", "ffmpeg", "hardware-progress", gpu=args.nvenc_gpu)
        for mode in ("live", "legacy", "failure"):
            check("WEBP", fixture(tmp, mode), mode)
            calls = (tmp / (mode + ".count")).read_text().splitlines()
            assert len(calls) == (2 if mode == "legacy" else 1), (mode, calls)
        language = json.loads((ROOT / "src/main/resources/assets/gif-screenshots/lang/en_us.json").read_text())
        assert language["gif-screenshots.export.progress"] == "%s: %s%%"
        assert language["gif-screenshots.export.progress.pass"] == "%s: %s%% (pass %s)"


if __name__ == "__main__":
    main()
