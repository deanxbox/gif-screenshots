"""Deterministic production startup checks with a blocked GPU probe and client task queue.

Requires Java 25 and FFmpeg. This checks ordering/lifecycle, not Minecraft FPS.
"""
import subprocess
import tempfile
from pathlib import Path


ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "src/main/java/io/github/dean/gifscreenshots"


def run(*args):
    result = subprocess.run(args, capture_output=True, timeout=60)
    if result.returncode:
        raise RuntimeError(result.stdout.decode(errors="replace") + result.stderr.decode(errors="replace"))
    return result.stdout.decode()


def main():
    source = (SOURCE / "GifRecorder.java").read_text()
    fields = source[source.index("\tprivate record Frame"):source.index("\tprivate GifRecorder()")]
    start = source[source.index("\tpublic static void start("):source.index("\t/** Render thread, start")]
    # shutdown() needs the live recorder statics; it is covered by its own bounded-drain logic, not this startup harness.
    start = start[:start.index("\t/** Client shutdown")] + start[start.index("\tpublic static void cancelPreparation()"):]
    worker = source[source.index("\tprivate static void encode("):source.index("\tprivate static void message(")]
    message = source[source.index("\tprivate static void message("):source.rindex("\n}")]
    # Observe the production process launch and exported snapshot without replacing their behavior.
    worker = worker.replace("p = pb.redirectErrorStream", "launches.add(List.copyOf(pb.command()));\n            p = pb.redirectErrorStream")
    worker = worker.replace("var result = OutputEncoder.convert", "exportSettings = List.of(targetBytes, w, fps, mode, nvencDevice);\n                    var result = OutputEncoder.convert")
    java = r'''
import java.io.*;
import java.time.*;
import java.time.format.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import io.github.dean.gifscreenshots.OutputFormat;
import io.github.dean.gifscreenshots.OutputEncoder;
import io.github.dean.gifscreenshots.EncodingMode;
public class RecordingStartCheck {
    static final List<List<String>> launches = new CopyOnWriteArrayList<>();
    static volatile List<Object> exportSettings;
static final java.util.concurrent.locks.ReentrantLock EXPORT_LOCK=new java.util.concurrent.locks.ReentrantLock(true);
    static class Window {
        int w=64, h=48;
        int getWidth() { return w; }
        int getHeight() { return h; }
    }
    static class Player { void sendOverlayMessage(Component c) {} }
    static class Minecraft {
        Object level = new Object();
        Player player = new Player();
        File gameDirectory;
        Window window = new Window();
        BlockingQueue<Runnable> tasks = new LinkedBlockingQueue<>();
        Minecraft(String dir) { gameDirectory = new File(dir); }
        Window getWindow() { return window; }
        void execute(Runnable task) { tasks.add(task); }
        void pumpUntil(BooleanSupplier done) throws Exception {
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!done.getAsBoolean()) {
                if (System.nanoTime() > until) throw new AssertionError("client task timeout");
                Runnable task = tasks.poll(20, TimeUnit.MILLISECONDS);
                if (task != null) task.run();
            }
        }
        void flush() { Runnable task; while ((task=tasks.poll()) != null) task.run(); }
    }
    static class Screenshot { static String SCREENSHOT_DIR="screenshots"; }
    static class Config {
        static Config INSTANCE = new Config();
        int fps=15, width=64, device=1, seconds=5, targetMb=1;
        String ffmpeg="ffmpeg";
        boolean smartTarget=true, sequentialExports=true;
        EncodingMode encodingMode=EncodingMode.HIGH_QUALITY;
        List<OutputFormat> formats=List.of(OutputFormat.WEBP);
        List<OutputFormat> selectedFormats() { return List.copyOf(formats); }
        static volatile CountDownLatch entered, release;
        static int probes;
        static List<String> gpus() {
            probes++;
            CountDownLatch gate=release;
            entered.countDown();
            try { if (!gate.await(10, TimeUnit.SECONDS)) throw new AssertionError("probe timeout"); }
            catch (InterruptedException e) { throw new RuntimeException(e); }
            return List.of("first GPU", "second GPU");
        }
        static void block() { entered=new CountDownLatch(1); release=new CountDownLatch(1); }
    }
    static class GpuDevices {
        static int selected;
        static int nvencIndex(String exe, int device, List<String> names) {
            selected=device;
            return -1; // deterministic unprovable mapping -> real CPU encoding
        }
    }
    static class Component {
        String text;
        Component(String text) { this.text=text; }
        static Component empty() { return new Component(""); }
        static Component translatable(String key, Object... args) { return new Component(key+Arrays.toString(args)); }
        Component append(Object value) { text+=value; return this; }
        String getString() { return text; }
    }
    static class Logger {
        void info(String text, Object... args) {}
        void warn(String text, Object... args) {}
        void error(String text, Object... args) {}
    }
    static class GifScreenshotsClient { static Logger LOGGER=new Logger(); }
''' + fields + start + worker + message + r'''
    static boolean workersDone() {
        return Thread.getAllStackTraces().keySet().stream().noneMatch(t -> t.isAlive() && t.getName().equals("GIF-Encoder"));
    }
    static void idle(Minecraft mc) throws Exception {
        mc.pumpUntil(RecordingStartCheck::workersDone); mc.flush();
        if (preparing != null || recording || !exports.isEmpty()) throw new AssertionError("not idle");
    }
    static void stopEmpty(Minecraft mc) throws Exception {
        recording=false; queue.add(END); idle(mc);
    }
    static void awaitProbe() throws Exception {
        if (!Config.entered.await(5, TimeUnit.SECONDS)) throw new AssertionError("probe not entered");
    }
    static void check(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
    public static void main(String[] args) throws Exception {
        Minecraft mc=new Minecraft(args[0]);
        Config.block();
        start(mc); awaitProbe();
        check(!recording && queue==null && endNs==0 && exports.isEmpty(), "capture began during discovery");
        Object request=preparing;
        start(mc);
        check(preparing==request && Config.probes==1, "duplicate preparation");
        Config.INSTANCE.fps=30; Config.INSTANCE.width=32; Config.INSTANCE.device=-1;
        Config.INSTANCE.seconds=1; Config.INSTANCE.ffmpeg="missing-snapshot-executable";
        Config.INSTANCE.encodingMode=EncodingMode.COMPACT; Config.INSTANCE.smartTarget=false;
        Config.INSTANCE.formats=List.of(OutputFormat.AVIF);
        Config.release.countDown();
        mc.pumpUntil(() -> recording);
        check(endNs-nextFrameNs==5_000_000_000L && intervalNs==1_000_000_000L/15, "snapshot duration/fps");
        check(GpuDevices.selected==1 && launches.size()==1, "selected GPU snapshot");
        List<String> command=launches.getFirst();
        check(command.getFirst().equals("ffmpeg") && command.contains("scale=64:-2:flags=bicubic")
            && command.contains("libx264") && !command.contains("h264_nvenc"), "command snapshot/fallback");
        queue.add(new Frame(new byte[64*48*4], nextFrameNs));
        recording=false; queue.add(END); idle(mc);
        check(exportSettings.equals(List.of(1_000_000L, 64, 15, EncodingMode.HIGH_QUALITY, -1)), "export snapshot");
        File[] files=new File(mc.gameDirectory, "screenshots").listFiles();
        check(files.length==1 && files[0].getName().endsWith(".webp"), "format snapshot");
        System.out.println("PASS blocked discovery: no capture/deadline, duplicate guard, full duration, immutable settings, CPU fallback");

        Config.INSTANCE=new Config(); Config.block();
        start(mc); awaitProbe();
        mc.window.w=66; Config.release.countDown(); idle(mc); mc.window.w=64;
        System.out.println("PASS resize during preparation: aborted without waiting for frames");

        Config.block(); start(mc); awaitProbe();
        mc.level=new Object(); cancelStalePreparation(mc);
        Config.release.countDown(); idle(mc);
        System.out.println("PASS world replacement cancels activation");

        // Leave an old activation task queued, then prepare a newer request.
        Config.INSTANCE.device=-1;
        start(mc);
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while (launches.size()<4 && System.nanoTime()<until) Thread.yield();
        check(launches.size()==4, "prepared process missing");
        cancelPreparation();
        Config.INSTANCE.device=1; Config.block();
        start(mc); awaitProbe(); Object newer=preparing;
        mc.flush();
        check(preparing==newer && !recording, "stale completion cleared/activated newer request");
        Config.release.countDown(); mc.pumpUntil(() -> recording); stopEmpty(mc);
        System.out.println("PASS canceled/stale activation cannot overwrite a newer request");

        Config.INSTANCE.device=-1;
        int probes=Config.probes;
        start(mc); mc.pumpUntil(() -> recording); stopEmpty(mc);
        check(Config.probes==probes, "CPU launched GPU discovery");
        Config.INSTANCE.ffmpeg="does-not-exist-gif-recording-test";
        start(mc); idle(mc);
        Config.INSTANCE.ffmpeg="ffmpeg";
        start(mc); mc.pumpUntil(() -> recording); stopEmpty(mc);
        System.out.println("PASS CPU bypass, process-launch failure cleanup and retry");

        // Shutdown must release a worker waiting for client-thread activation.
        start(mc);
        until=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while (mc.tasks.size()<2 && System.nanoTime()<until) Thread.yield();
        check(mc.tasks.size()>=2 && !recording, "activation not pending");
        cancelPreparation(); idle(mc);
        System.out.println("PASS shutdown cancellation releases pending activation");
        File scratch=new File(System.getProperty("java.io.tmpdir"));
        check(scratch.list().length==0, "unused intermediate leaked");
    }
}
'''
    with tempfile.TemporaryDirectory(prefix="recording-start-") as directory:
        tmp = Path(directory)
        scratch = tmp / "scratch"
        scratch.mkdir()
        harness = tmp / "RecordingStartCheck.java"
        harness.write_text(java, encoding="utf-8")
        run("javac", "-d", str(tmp), str(harness), *(str(SOURCE / file) for file in
            ("OutputFormat.java", "OutputEncoder.java", "EncodingMode.java", "GpuDevices.java")))
        print(run("java", f"-Djava.io.tmpdir={scratch}", "-cp", str(tmp), "RecordingStartCheck", str(tmp)), end="")
        check_settings(tmp)


def check_settings(tmp):
    import runpy
    runpy.run_path(str(ROOT / "tests/settings-dropdown.py"))["check_settings"](tmp)


if __name__ == "__main__":
    main()
