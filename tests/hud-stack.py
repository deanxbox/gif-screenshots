"""Production HUD/state methods with draw-call stubs, not an in-game visual test.

Run: python tests/hud-stack.py (requires Java 25).
"""
import json
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "src/main/java/io/github/dean/gifscreenshots"
recorder = (SOURCE / "GifRecorder.java").read_text()
state = recorder[recorder.index("\tpublic static boolean isRecording()"):
                 recorder.index("\t/** True when the REC badge")]
client = (SOURCE / "GifScreenshotsClient.java").read_text()
draw = client[client.index("\tpublic static void draw("):client.rfind("}")]
language = json.loads((ROOT / "src/main/resources/assets/gif-screenshots/lang/en_us.json").read_text())
translations = ",".join(json.dumps(value) for key in (
    "gif-screenshots.processing.job", "gif-screenshots.exporting.job", "gif-screenshots.exporting.more"
) for value in (key, language[key]))

java = '''
import java.util.*;
import java.util.concurrent.*;
public class HudStackCheck {
    record Component(String text) {
        static Map<String,String> translations = Map.of(TRANSLATIONS);
        static Component literal(String s) { return new Component(s); }
        static Component translatable(String key,Object... args) {
            return literal(translations.getOrDefault(key,key).formatted(args));
        }
    }
    static class Font { int width(Component c) { return c.text().length()*6; } }
    static class Minecraft {
        Font font = new Font();
        static final Minecraft INSTANCE = new Minecraft();
        static Minecraft getInstance() { return INSTANCE; }
    }
    static class Config { static final Config INSTANCE = new Config(); int corner = 1; }
    record Draw(String text,int x,int y,int color) {}
    static class GuiGraphicsExtractor {
        List<Draw> draws = new ArrayList<>();
        int guiWidth() { return 500; } int guiHeight() { return 200; }
        void fill(int x1,int y1,int x2,int y2,int color) {
            if (x1<0 || y1<0 || x2>guiWidth() || y2>guiHeight()) throw new AssertionError("offscreen badge");
        }
        void text(Font font,Component text,int x,int y,int color) { draws.add(new Draw(text.text(),x,y,color)); }
    }
    static class GifRecorder {
        record Frame() {}
        static boolean recording;
        static BlockingQueue<Frame> queue;
        static final ConcurrentMap<BlockingQueue<Frame>,String> exports = new ConcurrentHashMap<>();
STATE
    }
DRAW
    static GuiGraphicsExtractor render() {
        var g = new GuiGraphicsExtractor(); draw(g); return g;
    }
    public static void main(String[] args) throws Exception {
        for (int corner=0;corner<4;corner++) for (boolean recording : new boolean[]{false,true}) {
            Config.INSTANCE.corner=corner;
            for (int count : new int[]{0,1,4,5,8}) {
                GifRecorder.exports.clear(); GifRecorder.recording=recording;
                GifRecorder.queue=new ArrayBlockingQueue<>(1);
                if (recording) GifRecorder.exports.put(GifRecorder.queue, "");
                var jobs = new ArrayList<BlockingQueue<GifRecorder.Frame>>();
                for (int i=0;i<count;i++) {
                    var q = new ArrayBlockingQueue<GifRecorder.Frame>(1); jobs.add(q);
                    GifRecorder.exports.put(q,i%2==0 ? "GIF: 47%" : "WEBP: 32% (pass 2)");
                }
                var snapshot = GifRecorder.processingJobs();
                if (snapshot.size()!=count) throw new AssertionError("duplicates collapsed or active recording included");
                var g=render(); int offset=recording?1:0;
                int expected=offset+Math.min(4,count)+(count>4?1:0);
                if (g.draws.size()!=expected) throw new AssertionError("row cap/count");
                if (recording && (!g.draws.getFirst().text().equals("REC") || g.draws.getFirst().color()!=0xFFE02020))
                    throw new AssertionError("REC hidden or not first/red");
                if (recording && corner==1 && (g.draws.getFirst().y()!=6 || g.draws.getFirst().x()!=476))
                    throw new AssertionError("top-right recording moved");
                for (int i=0;i<Math.min(4,count);i++)
                    if (!g.draws.get(offset+i).text().equals("Exporting "+snapshot.get(i)+" ("+(i+1)+")..."))
                        throw new AssertionError("export label");
                if (count>4 && !g.draws.getLast().text().equals("Exporting ("+(count-4)+") more..."))
                    throw new AssertionError("overflow count");
                for (int i=0;i<g.draws.size();i++) {
                    var row=g.draws.get(i);
                    if (i>=offset && row.color()!=0xFFFFBF40) throw new AssertionError("export not amber");
                    if (i>0 && row.y()-g.draws.get(i-1).y()!=16) throw new AssertionError("overlap/spacing");
                    int width=Minecraft.INSTANCE.font.width(Component.literal(row.text()));
                    if ((corner&1)==1 && row.x()+width!=494) throw new AssertionError("right alignment");
                    if ((corner&1)==0 && row.x()!=16) throw new AssertionError("left alignment");
                }
                if (count>0) {
                    GifRecorder.exports.remove(jobs.getFirst());
                    if (GifRecorder.processingJobs().size()!=count-1 || snapshot.size()!=count)
                        throw new AssertionError("completion/snapshot isolation");
                    if (count==5 && render().draws.size()!=offset+4) throw new AssertionError("stale overflow");
                }
                GifRecorder.exports.clear();
                if (render().draws.size()!=offset) throw new AssertionError("completed jobs remain");
            }
        }
        GifRecorder.recording=false;
        GifRecorder.exports.put(new ArrayBlockingQueue<>(1),"");
        GifRecorder.exports.put(new ArrayBlockingQueue<>(1),"WEBP");
        GifRecorder.exports.put(new ArrayBlockingQueue<>(1),"AVIF");
        var labels=render().draws.stream().map(Draw::text).toList();
        if (!labels.equals(List.of("Processing (1)...","Exporting AVIF (2)...","Exporting WEBP (3)...")))
            throw new AssertionError("processing and mixed formats");
        System.out.println("PASS HUD: percentages + smart passes, recording + exports, duplicates, 0/1/4/5/8 jobs, four-row cap, overflow, completion, snapshots, processing/mixed formats, colours, spacing and all four corners");
    }
}
'''.replace("TRANSLATIONS", translations).replace("STATE", state).replace("DRAW", draw)

with tempfile.TemporaryDirectory(prefix="hud-stack-") as directory:
    path = Path(directory) / "HudStackCheck.java"
    path.write_text(java, encoding="utf-8")
    subprocess.run(["javac", "-d", directory, str(path)], check=True)
    subprocess.run(["java", "-cp", directory, "HudStackCheck"], check=True)
