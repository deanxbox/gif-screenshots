"""Production settings screen with native-widget stubs; not an in-game visual test."""
import json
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


def check_settings(tmp):
    production = (SOURCE / "ConfigScreen.java").read_text()
    production = "\n".join(line for line in production.splitlines() if not line.startswith(("package ", "import ")))
    production = production.replace("public class ConfigScreen", "class ConfigScreen").replace("private ", "")
    language = json.loads((ROOT / "src/main/resources/assets/gif-screenshots/lang/en_us.json").read_text())
    translations = ",".join("Map.entry(" + json.dumps(k) + "," + json.dumps(v) + ")" for k, v in language.items())
    stubs = r'''
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import io.github.dean.gifscreenshots.EncodingMode;
import io.github.dean.gifscreenshots.OutputFormat;
record Component(String text) {
    static Map<String,String> translations = Map.ofEntries(TRANSLATIONS);
    static Component translatable(String key,Object... args) { return literal(translations.getOrDefault(key,key).formatted(Arrays.stream(args).map(v -> v instanceof Component c ? c.text() : v).toArray())); }
    static Component literal(String text) { return new Component(text); }
    static Component empty() { return literal(""); }
    String getString() { return text; }
}
class Font { int width(Component c) { return c.text().length()*6; } }
record Tooltip(Component text) { static Tooltip create(Component c) { return new Tooltip(c); } }
record MouseButtonEvent(double x,double y) {}
record KeyEvent(String key) {
    boolean isEscape() { return key.equals("escape"); }
    boolean isCycleFocus() { return key.equals("tab") || key.equals("shift-tab"); }
    boolean isDown() { return key.equals("down"); }
    boolean isUp() { return key.equals("up"); }
    boolean hasShiftDown() { return key.equals("shift-tab"); }
}
class AbstractWidget {
    int x,y,w=200,h=20; boolean active=true, focused; Component message;
    int getX() { return x; } int getY() { return y; }
    void setFocused(boolean value) { focused=value; }
    void setMessage(Component value) { message=value; }
    void setTooltip(Tooltip t) {}
    boolean contains(MouseButtonEvent e) { return e.x()>=x && e.x()<x+w && e.y()>=y && e.y()<y+h; }
    boolean mouseClicked(MouseButtonEvent e,boolean twice) { return false; }
    boolean keyPressed(KeyEvent e) { return false; }
}
class Button extends AbstractWidget {
    Consumer<Button> callback;
    static Builder builder(Component text,Consumer<Button> callback) { return new Builder(text,callback); }
    static class Builder {
        Button button=new Button();
        Builder(Component c,Consumer<Button> action) { button.message=c; button.callback=action; }
        Builder bounds(int x,int y,int w,int h) { button.x=x;button.y=y;button.w=w;button.h=h;return this; }
        Button build() { return button; }
    }
    boolean mouseClicked(MouseButtonEvent e,boolean twice) { if (!active || !contains(e)) return false;callback.accept(this);return true; }
}
class CycleButton<T> extends AbstractWidget {
    static <T> Builder<T> builder(Function<T,Component> label,T initial) { return new Builder<>(); }
    static Builder<Boolean> onOffBuilder(boolean initial) { return new Builder<>(); }
    static class Builder<T> {
        Builder<T> withValues(T... values) { return this; }
        CycleButton<T> create(int x,int y,int w,int h,Component label,BiConsumer<CycleButton<T>,T> callback) {
            var b=new CycleButton<T>();b.x=x;b.y=y;b.w=w;b.h=h;return b;
        }
    }
}
class Checkbox extends AbstractWidget {
    boolean checked; BiConsumer<Checkbox,Boolean> callback;
    static Builder builder(Component text,Font font) { return new Builder(text,font); }
    static class Builder {
        Checkbox box=new Checkbox();
        Builder(Component c,Font font) { box.message=c;box.w=font.width(c)+22; }
        Builder pos(int x,int y) { box.x=x;box.y=y;return this; }
        Builder selected(boolean b) { box.checked=b;return this; }
        Builder onValueChange(BiConsumer<Checkbox,Boolean> c) { box.callback=c;return this; }
        Checkbox build() { return box; }
    }
    boolean selected() { return checked; }
    void toggle() { checked=!checked;callback.accept(this,checked); }
    boolean mouseClicked(MouseButtonEvent e,boolean twice) { if (!active || !contains(e)) return false;toggle();return true; }
    boolean keyPressed(KeyEvent e) { if (!active || !focused || !(e.key().equals("enter") || e.key().equals("space"))) return false;toggle();return true; }
    void extractRenderState(GuiGraphicsExtractor g,int mouseX,int mouseY,float delta) { g.labels.add(message.text()); }
}
abstract class AbstractSliderButton extends AbstractWidget {
    double value;
    AbstractSliderButton(int x,int y,int w,int h,Component text,double v) { this.x=x;this.y=y;value=v; }
    protected abstract void updateMessage(); protected abstract void applyValue();
}
class GuiGraphicsExtractor {
    List<String> labels=new ArrayList<>(); int fills;
    void fill(int x1,int y1,int x2,int y2,int color) { if (x1<0 || y1<0 || x2>400 || y2>260) throw new AssertionError("popup off screen");fills++; }
}
class Minecraft { Screen next;void setScreenAndShow(Screen s) { next=s; } }
class CommonComponents { static Component GUI_DONE=Component.literal("Done"); }
class Screen {
    int width=400,height=260; Font font=new Font();Minecraft minecraft=new Minecraft();AbstractWidget focused;
    List<AbstractWidget> widgets=new ArrayList<>();
    Screen(Component c) {}
    protected void init() {} public void tick() {} public void onClose() {}
    <T extends AbstractWidget> T addWidget(T w) { widgets.add(w);return w; }
    <T extends AbstractWidget> T addRenderableWidget(T w) { return addWidget(w); }
    void removeWidget(AbstractWidget w) { widgets.remove(w); }
    AbstractWidget getFocused() { return focused; }
    void setFocused(AbstractWidget w) { if (focused!=null) focused.setFocused(false);focused=w;if(w!=null)w.setFocused(true); }
    public void extractRenderState(GuiGraphicsExtractor g,int x,int y,float delta) {}
    public boolean mouseClicked(MouseButtonEvent e,boolean twice) { for(var w:List.copyOf(widgets))if(w.mouseClicked(e,twice))return true;return false; }
    public boolean keyPressed(KeyEvent e) { return focused!=null && focused.keyPressed(e); }
}
class Config {
    static final int MAX_SECONDS=30,MAX_FPS=30,MIN_WIDTH=160,MAX_WIDTH=1920;
    static Config INSTANCE=new Config();
    int seconds=5,fps=15,width=1280,corner=1,device=1,targetMb=10,saves;
    boolean indicator=true,smartTarget,sequentialExports=true;
    EncodingMode encodingMode=EncodingMode.BALANCED;
    EnumSet<OutputFormat> formats=EnumSet.of(OutputFormat.GIF);
    void clamp() {} List<OutputFormat> selectedFormats() { return List.copyOf(formats); }
    void save() { saves++; }
    static CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
    static boolean fail;
    static synchronized List<String> gpus() {
        if (fail) throw new IllegalStateException("fixture discovery failure");
        entered.countDown();
        try { release.await(); } catch (InterruptedException e) { throw new RuntimeException(e); }
        return List.of("NVIDIA GeForce RTX first", "NVIDIA GeForce RTX second");
    }
}
class GifRecorder { static boolean recording;static boolean isRecording() { return recording; } }
class Logger { void warn(String text,Object... args) {} }
class GifScreenshotsClient { static Logger LOGGER=new Logger(); }
'''.replace("TRANSLATIONS", translations)
    checks = r'''
public class SettingsDropdownCheck {
    static void check(boolean ok,String text) { if(!ok)throw new AssertionError(text); }
    static void init(ConfigScreen screen) { screen.widgets.clear();screen.init(); }
    static void click(ConfigScreen screen,AbstractWidget widget) { check(screen.mouseClicked(new MouseButtonEvent(widget.x+2,widget.y+2),false),"click not handled"); }
    static void key(ConfigScreen screen,String key) { check(screen.keyPressed(new KeyEvent(key)),"key not handled "+key); }
    public static void main(String[] args) throws Exception {
        Screen parent=new Screen(Component.empty());
        ConfigScreen screen=new ConfigScreen(parent);
        GifRecorder.recording=true;init(screen);screen.tick();
        check(screen.gpuDiscovery==null && !screen.deviceButton.active && Config.INSTANCE.device==1,"loading overwrote selection or launched during capture");
        GifRecorder.recording=false;screen.tick();
        check(Config.entered.await(5,TimeUnit.SECONDS),"discovery missing");
        init(screen);screen.tick();
        check(!screen.deviceButton.active && Config.INSTANCE.device==1,"blocked discovery touched UI");
        Config.release.countDown();screen.gpuDiscovery.get(5,TimeUnit.SECONDS);
        check(!screen.deviceButton.active,"background completion mutated widgets");screen.tick();
        check(screen.deviceButton.active && screen.deviceButton.message.text().equals("Encoder: 1: RTX second"),"loaded dropdown label");
        int base=screen.widgets.size();
        click(screen,screen.deviceButton);
        check(screen.dropdownOpen && screen.dropdownChecks.size()==3,"device dropdown not opened");
        check(screen.dropdownChecks.stream().filter(Checkbox::selected).count()==1 && screen.dropdownChecks.get(1).selected(),"single selected GPU");
        var graphics=new GuiGraphicsExtractor();screen.extractRenderState(graphics,0,0,0);
        check(graphics.fills==1 && graphics.labels.equals(List.of("0: RTX first","1: RTX second","CPU")),"native popup labels/render");
        click(screen,screen.dropdownChecks.getFirst());
        check(Config.INSTANCE.device==0 && !screen.dropdownOpen && screen.widgets.size()==base && screen.focused==screen.deviceButton,"GPU choice/cleanup/focus");
        click(screen,screen.deviceButton);key(screen,"down");key(screen,"down");key(screen,"enter");
        check(Config.INSTANCE.device==-1 && !screen.dropdownOpen && screen.deviceButton.message.text().equals("Encoder: CPU"),"keyboard CPU selection");
        click(screen,screen.deviceButton);key(screen,"escape");
        check(Config.INSTANCE.device==-1 && screen.minecraft.next==null && screen.focused==screen.deviceButton,"escape should close popup only");
        click(screen,screen.deviceButton);screen.openFormats();
        check(screen.dropdownChecks.size()==3 && screen.widgets.size()==base+3 && screen.popupOwner==screen.formatButton,"two popups remained open");
        check(!screen.dropdownChecks.getFirst().active,"last format can be cleared");
        key(screen,"space"); // Focus skips disabled GIF, so add WebP.
        check(Config.INSTANCE.formats.equals(EnumSet.of(OutputFormat.GIF,OutputFormat.WEBP)),"format checkbox regression");
        click(screen,screen.dropdownChecks.getFirst());
        check(Config.INSTANCE.formats.equals(EnumSet.of(OutputFormat.WEBP)) && !screen.dropdownChecks.get(1).active,"last-format guard");
        key(screen,"shift-tab");check(screen.focused!=screen.dropdownChecks.get(1),"focused disabled checkbox");
        key(screen,"escape");check(screen.focused==screen.formatButton,"format focus restore");
        click(screen,screen.deviceButton);
        screen.mouseClicked(new MouseButtonEvent(0,0),false);
        check(!screen.dropdownOpen && screen.focused==screen.deviceButton && Config.INSTANCE.device==-1,"outside click changed selection");
        click(screen,screen.deviceButton);init(screen);
        check(!screen.dropdownOpen && screen.dropdownChecks.isEmpty() && screen.widgets.size()==base,"resize left stale popup widgets");
        Config.INSTANCE.device=7;screen.gpuDiscovery=CompletableFuture.completedFuture(List.of());init(screen);
        check(Config.INSTANCE.device==7 && screen.deviceButton.message.text().equals("Encoder: CPU"),"absent GPU overwrote saved choice");
        click(screen,screen.deviceButton);check(screen.dropdownChecks.size()==1 && screen.dropdownChecks.getFirst().selected(),"CPU-only option");
        click(screen,screen.dropdownChecks.getFirst());screen.onClose();
        check(Config.INSTANCE.device==-1 && Config.INSTANCE.saves==1 && screen.minecraft.next==parent,"CPU persistence/close");
        Config.fail=true;Config.INSTANCE.device=3;
        var failed=new ConfigScreen(parent);init(failed);failed.tick();failed.gpuDiscovery.get(5,TimeUnit.SECONDS);failed.tick();
        check(failed.deviceButton.active && failed.gpuNames.isEmpty() && Config.INSTANCE.device==3,"failed discovery fallback");
        failed.gpuDiscovery=CompletableFuture.completedFuture(java.util.stream.IntStream.range(0,8).mapToObj(i->"NVIDIA GPU "+i).toList());init(failed);
        click(failed,failed.deviceButton);failed.extractRenderState(new GuiGraphicsExtractor(),0,0,0);
        check(failed.dropdownChecks.size()==9,"multi-card entries missing");
        System.out.println("PASS dropdown: GPU/CPU single selection, mouse/keyboard, escape/outside, one popup, format guard, resize, persistence, eight-card bounds");
        System.out.println("PASS settings: async loading, deferred during recording, preserved selection, failure/CPU fallback and client-thread updates");
    }
}
'''
    harness = tmp / "SettingsDropdownCheck.java"
    harness.write_text(stubs + production + checks, encoding="utf-8")
    run("javac", "-d", str(tmp), str(harness), str(SOURCE / "OutputFormat.java"), str(SOURCE / "EncodingMode.java"))
    print(run("java", "-cp", str(tmp), "SettingsDropdownCheck"), end="")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="settings-dropdown-") as directory:
        check_settings(Path(directory))
