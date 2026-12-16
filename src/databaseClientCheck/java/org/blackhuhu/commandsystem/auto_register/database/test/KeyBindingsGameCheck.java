package org.blackhuhu.commandsystem.auto_register.database.test;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import org.blackhuhu.commandsystem.api.dashboard.drone.DroneView;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ControlPackCatalog;
import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.sub_system.html.file.component.Component;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiAction;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiInputFrame;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiInputFrame.Phase;
import org.blackhuhu.commandsystem.api.sub_system.html.register.RegisterComponent;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.auto_register.html.HtmlComponents;
import org.blackhuhu.commandsystem.dashboard.drone.DroneScreen;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;
import org.blackhuhu.commandsystem.subsystem.database.DatabasePaths;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** 旧 attitude_trial 的 13 条声明逐字节放进独立控制包。用测试组件记录投递，按钮走真实页面 Lua 和后端。 */
public final class KeyBindingsGameCheck {
    private static final String KEY = "custom:key_input";
    private static final Path PACK = DatabasePaths.root().resolve("custom/key_input");
    private static final Path DIR = PACK.resolve("drone_selector");
    private static final Path CONFIG = DIR.resolve("gui.json");
    private static final Path MAIN = DIR.resolve("pages/main.html");
    private static final String OTHER = """
            {"command_system:html.onclick":[{"key":"G","state":"press"}]}
            """;
    private static final String PAGE = """
            <lua>
                count = 0
                kind = "ready"
                function tap(button, input)
                    count = count + 1
                    kind = input.gesture == "default" and ("default:" .. input.triggerKey) or input.triggerKey
                    if button == 0 then command.exec("drone move 2 0 0 130") end
                end
            </lua>
            <template>
                <div style="width: 210px; height: 130px; text-align: center">
                    <keyprobe text="SELECTOR" style="height: 38px"/>
                    <keyprobe text="TARGET" style="height: 28px"/>
                    <itemprobe text="ITEM" style="height: 24px"/>
                    <button text="BUTTON{{count}}" onclick="tap(button, ...)" style="height: 22px"/>
                    <text text="{{kind}}" style="height: 16px"/>
                </div>
            </template>
            """;
    private static final List<GuiInputFrame> events = new ArrayList<>();

    @Version("1") @RegisterComponent(name = "keyprobe", since = "1")
    public static final class Selector extends HtmlComponents.Container {
        @Override public Instance instantiate() { return new SelectorState(); }
    }

    @Version("1") @RegisterComponent(name = "itemprobe", since = "1")
    public static final class Item extends HtmlComponents.Container {
        @Override public Instance instantiate() { return new ItemState(); }
    }

    public static final class SelectorState implements Component.Instance {
        @GuiAction("command_system:selector.world_hold")
        public boolean hold(GuiInputFrame frame) { return record(frame); }
        @GuiAction("command_system:selector.world_press")
        public boolean point(GuiInputFrame frame) { return record(frame); }
        @GuiAction("command_system:selector.world_short")
        public boolean click(GuiInputFrame frame) { return record(frame); }
        @GuiAction("command_system:selector.world_long")
        public boolean holdMouse(GuiInputFrame frame) { return record(frame); }
        @GuiAction("command_system:selector.world_double")
        public boolean twice(GuiInputFrame frame) { return record(frame); }
        @GuiAction("command_system:selector.box_select")
        public boolean drag(GuiInputFrame frame) { return record(frame); }
        @GuiAction("command_system:selector.add_box_selection")
        public boolean extend(GuiInputFrame frame) { return record(frame); }
        @GuiAction("command_system:selector.details")
        public boolean details(GuiInputFrame frame) { return record(frame); }
        @GuiAction("command_system:selector.rotate")
        public boolean rotate(GuiInputFrame frame) { return record(frame); }
        @GuiAction("command_system:selector.clear_selection")
        public boolean clear(GuiInputFrame frame) { return record(frame); }
    }

    public static final class ItemState implements Component.Instance {
        @GuiAction("command_system:item_grid.details")
        public boolean details(GuiInputFrame frame) { return record(frame); }
        @GuiAction("command_system:item_grid.decrease_quantity")
        public boolean decrease(GuiInputFrame frame) { return record(frame); }
    }

    static void beforeWorld() throws IOException {
        Files.createDirectories(DIR.resolve("pages"));
        Files.writeString(PACK.resolve("build.json"), "{\"manifest\":{},\"client_build\":{\"gui\":{\"drone\":\"drone_selector/gui.json\"}},\"server_build\":{\"lua\":{\"main\":\"rules.lua\"}}}");
        Files.writeString(PACK.resolve("rules.lua"), "return {}");
        Files.writeString(MAIN, PAGE);
        try (var file = KeyBindingsGameCheck.class.getResourceAsStream("/keybindings-fixture/keybindings.json")) {
            bindings(new String(Objects.requireNonNull(file).readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    private static void bindings(String keys) throws IOException {
        String gui = "{\"import\":{\"main\":\"pages/main.html\"},\"layers\":[{\"key\":\"html\",\"data\":{\"page\":\"main\"}}]";
        Files.writeString(CONFIG, gui + (keys == null ? "" : ",\"keybindings\":" + keys) + "}");
    }

    private static boolean record(GuiInputFrame input) {
        check(Minecraft.getInstance().isSameThread(), "组件没有在客户端主线程处理");
        events.add(input);
        return true;
    }

    private final Consumer<String> log;
    private final DroneView view = DatabaseNetwork.clientBackend().get(DroneView.KEY, DroneView.class).orElseThrow();
    private CompletableFuture<?> pending;
    private int stage, waited, beforeReload;
    private double x, y, startX;
    private long start;
    private DroneScreen screen;
    private GuiVM.Configured original;

    private GuiVM.Configured configured() {
        return (GuiVM.Configured) screen.page().source();
    }

    KeyBindingsGameCheck(Consumer<String> log) { this.log = log; }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message + " events=" + events.stream().map(f -> f.actionKey() + "/" + f.phase()).toList());
    }

    private static void open() {
        KeyMapping.click(InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_V));
    }

    private void point(DashboardGameCheck.TextProbe probe, String label) {
        int index = probe.lines.indexOf(label);
        check(index >= 0, "未绘制 " + label + probe.lines);
        x = probe.centers.get(index);
        y = probe.middleY.get(index);
        screen.mouseMoved(x, y);
    }

    private void tap(int button) {
        screen.mouseClicked(x, y, button);
        screen.mouseReleased(x, y, button);
    }

    private void tapOutside() {
        boolean pressed = screen.mouseClicked(x, y, 0);
        boolean released = screen.mouseReleased(x, y, 0);
        check(!pressed && !released, "移到无点击行为的文字上仍触发上次聚焦的按钮");
    }

    private static List<GuiInputFrame> frames(String suffix) {
        String key = "command_system:" + (suffix.contains(".") ? suffix : "selector." + suffix);
        return events.stream().filter(event -> event.actionKey().equals(key)).toList();
    }

    private static void one(String name) {
        var list = frames(name);
        check(events.size() == 1 && list.size() == 1 && list.getFirst().phase() == Phase.END
                && list.getFirst().isActivation(), "一次性行为不符 " + name);
    }

    private static void lifecycle(String name, Phase terminal) {
        var list = frames(name);
        check(list.size() >= 2 && list.getFirst().phase() == Phase.BEGIN && list.getLast().phase() == terminal,
                "手势缺少开始或终态 " + name);
        check(list.stream().allMatch(frame -> frame.id() == list.getFirst().id())
                && list.stream().filter(GuiInputFrame::isActivation).count() == 1
                && list.subList(1, list.size()-1).stream().allMatch(frame -> frame.phase() == Phase.UPDATE),
                "手势重复激活或操作 ID 改变 " + name);
    }

    private void drag(int button) {
        screen.mouseClicked(x, y, button);
        screen.mouseDragged(x + 2, y, button, 2, 0);
        check(events.isEmpty(), "未过阈值提前拖动");
        screen.mouseDragged(x + 9, y, button, 7, 0);
        screen.mouseDragged(x + 12, y, button, 3, 0);
    }

    boolean tick(Minecraft game) throws IOException {
        if (++waited > 250) check(false, "按键测试超时 " + stage + " " + view.phase());
        if (pending != null) {
            if (!pending.isDone()) return false;
            pending.join();
            pending = null;
        }
        var probe = new DashboardGameCheck.TextProbe(game);
        if (game.screen instanceof DroneScreen active) {
            screen = active;
            active.render(probe, (int)x, (int)y, 0);
        }
        if (waited == 45) log.accept("KEY_WAIT stage=" + stage + " screen=" + game.screen
                + " lines=" + probe.lines + " events=" + events.size());
        switch (stage) {
            case 0 -> {
                var db = DatabaseNetwork.client();
                if (!db.get(ControlPackCatalog.KEY, ControlPackCatalog.class).orElseThrow().snapshot(null).ready()) return false;
                pending = DatabaseNetwork.clientBackend().execute("control_pack select " + KEY)
                        .thenAccept(reply -> check("SUCCESS".equals(reply.getString("code")), "无法选包")).toCompletableFuture();
            }
            case 1 -> open();
            case 2 -> {
                if (!probe.lines.contains("ready")) return false;
                point(probe, "SELECTOR");
                check(screen.keyPressed(GLFW.GLFW_KEY_G, 34, 0), "G 按下未命中");
                screen.keyPressed(GLFW.GLFW_KEY_G, 34, 0);
                tap(0);
                screen.keyReleased(GLFW.GLFW_KEY_G, 34, 0);
                lifecycle("world_hold", Phase.END);
                lifecycle("world_press", Phase.END);
                var first = frames("world_press").getFirst();
                check(first.isDown("G") && first.isDown("MouseLeft") && frames("world_short").isEmpty()
                        && first.candidateActionKeys().iterator().next().equals("command_system:html.onclick"),
                        "组合键快照或候选顺序错误");
                log.accept("KEY_COMBO G+left=world_press hold=1 repeatIgnored=true order=true");
                events.clear();
                screen.mouseClicked(x, y, 0);
                start = System.nanoTime();
            }
            case 3 -> {
                if (System.nanoTime() - start < 680_000_000L) return false;
                screen.mouseReleased(x, y, 0);
                lifecycle("world_long", Phase.END);
                var held = frames("world_long");
                check(held.size() >= 3 && held.size() == events.size() && held.getFirst().elapsedNanos() >= 500_000_000L,
                        "长按触发错误");
                log.accept("KEY_LONG world_long beginMs=" + held.getFirst().elapsedNanos() / 1_000_000
                        + " updates=" + (held.size()-2) + " end=1 short=0");
                events.clear();
                tap(0);
                check(events.isEmpty(), "双击第一下错误触发短按");
            }
            case 4 -> {
                tap(0);
                one("world_double");
                events.clear();
                tap(1);
                tap(1);
                one("details");
                events.clear();
                tap(1);
                start = System.nanoTime();
            }
            case 5 -> {
                if (System.nanoTime() - start < 440_000_000L) return false;
                one("clear_selection");
                log.accept("KEY_DOUBLE left=world_double right=details delayedSingle=clear_selection noDuplicate=true");
                events.clear();
                drag(1);
                screen.mouseReleased(x + 12, y, 1);
                lifecycle("rotate", Phase.END);
                check(events.size() == 3 && events.get(1).deltaX() == 3, "右键拖动增量错误");
                events.clear();
                drag(0);
                screen.mouseReleased(x + 12, y, 0);
                lifecycle("box_select", Phase.END);
                events.clear();
                screen.keyPressed(GLFW.GLFW_KEY_LEFT_SHIFT, 42, 1);
                drag(0);
                screen.mouseReleased(x + 12, y, 0);
                screen.keyReleased(GLFW.GLFW_KEY_LEFT_SHIFT, 42, 0);
                lifecycle("add_box_selection", Phase.END);
                check(frames("box_select").isEmpty() && events.getLast().isDown("Shift"), "Shift 没有覆盖普通拖动");
                events.clear();
                screen.keyPressed(GLFW.GLFW_KEY_RIGHT_SHIFT, 54, 1);
                drag(0);
                screen.keyReleased(GLFW.GLFW_KEY_RIGHT_SHIFT, 54, 0);
                screen.mouseReleased(x + 12, y, 0);
                lifecycle("add_box_selection", Phase.CANCEL);
                check(events.size() == 3, "提前松修饰键仍触发其他行为");
                log.accept("KEY_DRAG right=rotate left=box_select shiftLeft=add_box_selection delta=3 earlyRelease=CANCEL");
                events.clear();
                point(probe, "ITEM");
                tap(1);
                tap(1);
                one("item_grid.details");
                events.clear();
                screen.keyPressed(GLFW.GLFW_KEY_LEFT_SHIFT, 42, 1);
                tap(1);
                screen.keyReleased(GLFW.GLFW_KEY_LEFT_SHIFT, 42, 0);
            }
            case 6 -> {
                if (waited < 10) return false;
                one("item_grid.decrease_quantity");
                log.accept("KEY_TARGET itemDouble=details shiftRight=decrease_quantity");
                events.clear();
                point(probe, "SELECTOR");
                tap(0);
            }
            case 7 -> {
                if (waited < 10) return false;
                one("world_short");
                events.clear();
                drag(0);
                int i = probe.lines.indexOf("TARGET");
                double targetY = probe.middleY.get(i);
                screen.mouseDragged(x, targetY, 0, -12, targetY - y);
                screen.mouseReleased(x, targetY, 0);
                var before = events.getFirst();
                check(events.stream().map(GuiInputFrame::phase).toList().equals(
                        List.of(Phase.BEGIN, Phase.UPDATE, Phase.CANCEL, Phase.BEGIN, Phase.END))
                        && !events.get(3).isActivation() && events.get(3).deltaY() == 0
                        && events.stream().allMatch(frame -> frame.id() == before.id()), "跨节点移交错误");
                events.clear();
                point(probe, "SELECTOR");
                drag(1);
                game.setScreen(new InventoryScreen(game.player));
                lifecycle("rotate", Phase.CANCEL);
                log.accept("KEY_CANCEL crossNode=true sameId=true covered=CANCEL");
                game.setScreen(null);
                events.clear();
            }
            case 8 -> {
                if (!probe.lines.contains("SELECTOR")) return false;
                point(probe, "SELECTOR");
                check(screen.keyPressed(GLFW.GLFW_KEY_G, 34, 0), "热更新前没有接收长按");
                Files.writeString(MAIN, PAGE.replace("SELECTOR", "UPDATED"));
            }
            case 9 -> {
                if (!probe.lines.contains("UPDATED")) return false;
                beforeReload = events.size();
            }
            case 10 -> {
                if (events.size() <= beforeReload) return false;
                check(events.getLast().phase() == Phase.UPDATE, "更新原目标时中断手势");
                Files.writeString(MAIN, PAGE.replace("<keyprobe text=\"SELECTOR\"", "<text text=\"REPLACED\""));
            }
            case 11 -> {
                if (!probe.lines.contains("REPLACED")) return false;
                lifecycle("world_hold", Phase.CANCEL);
                screen.keyReleased(GLFW.GLFW_KEY_G, 34, 0);
                lifecycle("world_hold", Phase.CANCEL);
                log.accept("KEY_HOT sameId=true continued=true removed=CANCEL noLateRelease=true");
                events.clear();
                Files.writeString(MAIN, PAGE);
            }
            case 12 -> {
                if (!probe.lines.contains("SELECTOR") || !probe.lines.contains("BUTTON0")) return false;
                point(probe, "BUTTON0");
                startX = view.pose().orElseThrow().position().x;
                tap(0);
            }
            case 13 -> {
                if (!probe.lines.contains("BUTTON1") || !probe.lines.contains("key.mouse.left")
                        || Math.abs(view.pose().orElseThrow().position().x - startX - 2) > 0.001) return false;
                check(events.isEmpty(), "按钮点击泄漏到先前组件");
                log.accept("KEY_HTML action=onclick luaInput=key.mouse.left backendMove=2 actionsVerified=13");
                point(probe, "key.mouse.left");
                tapOutside();
                point(probe, "BUTTON1");
                check(screen.mouseClicked(x, y, 0), "按钮未接收第二次按下");
                double fromX = x, fromY = y;
                point(probe, "key.mouse.left");
                screen.mouseDragged(x, y, 0, x - fromX, y - fromY);
                screen.mouseReleased(x, y, 0);
                tapOutside();
            }
            case 14 -> {
                if (waited < 10) return false;
                check(probe.lines.contains("BUTTON1") && events.isEmpty()
                        && Math.abs(view.pose().orElseThrow().position().x - startX - 2) < 0.001,
                        "移开点击或拖出松手后重复执行了按钮指令 " + probe.lines);
                log.accept("KEY_OUTSIDE textIgnored=true dragOutCancelled=true clickCount=1 backendMove=2");
                screen.onClose();
                Files.writeString(DIR.resolve("shortcuts.json"), OTHER);
                bindings(null);
                open();
            }
            case 15 -> {
                if (!probe.lines.contains("BUTTON0") || !configured().configuration().orElseThrow().keybindings().values().isEmpty()) return false;
                point(probe, "BUTTON0");
                check(!screen.keyPressed(GLFW.GLFW_KEY_G, 34, 0), "旧文件名仍在加载");
                screen.keyReleased(GLFW.GLFW_KEY_G, 34, 0);
                tap(0);
            }
            case 16 -> {
                if (!probe.lines.contains("default:key.mouse.left")) return false;
                check(probe.lines.contains("BUTTON1"), "没有绑定表时点击重复");
                log.accept("KEY_OLD_NAME ignored=true defaultClick=true frame=default:key.mouse.left");
                original = configured();
                bindings(OTHER);
            }
            case 17 -> {
                if (!configured().configuration().orElseThrow().keybindings().values().containsKey("command_system:html.onclick")) return false;
                check(configured() == original && probe.lines.contains("BUTTON1"), "仅更新按键后页面或 Lua 状态丢失");
                point(probe, "BUTTON1");
                tap(0);
                point(probe, "default:key.mouse.left");
                screen.keyPressed(GLFW.GLFW_KEY_G, 34, 0);
                screen.keyPressed(GLFW.GLFW_KEY_G, 34, 0);
                screen.keyReleased(GLFW.GLFW_KEY_G, 34, 0);
            }
            case 18 -> {
                if (waited < 8) return false;
                check(probe.lines.contains("BUTTON2") && probe.lines.contains("key.keyboard.g"), "重新绑定重复触发 " + probe.lines);
                log.accept("KEY_REBIND sameVm=true preservedLua=true oldMouseSuppressed=true key=G count=1 focusAfterMove=true");
                screen.onClose();
                bindings("""
                        {"command_system:selector.world_short":[
                            {"key":"G","state":"release"},{"key":"Shift","state":"up"}]}
                        """);
                open();
            }
            case 19 -> {
                if (!probe.lines.contains("SELECTOR") || !configured().configuration().orElseThrow()
                        .keybindings().values().containsKey("command_system:selector.world_short")) return false;
                events.clear();
                point(probe, "SELECTOR");
                screen.keyPressed(GLFW.GLFW_KEY_G, 34, 0);
                check(events.isEmpty(), "松开手势在按下时触发");
                screen.keyReleased(GLFW.GLFW_KEY_G, 34, 0);
                one("world_short");
                check(events.getFirst().gesture() == GuiInputFrame.Gesture.RELEASE && !events.getFirst().isDown("G"),
                        "松开时刻状态错误");
                events.clear();
                screen.keyPressed(GLFW.GLFW_KEY_LEFT_SHIFT, 42, 1);
                screen.keyPressed(GLFW.GLFW_KEY_G, 34, 1);
                screen.keyReleased(GLFW.GLFW_KEY_G, 34, 1);
                screen.keyReleased(GLFW.GLFW_KEY_LEFT_SHIFT, 42, 0);
                check(events.isEmpty(), "up 条件失效");
                log.accept("KEY_RELEASE once=true shiftUpRequired=true");
                // 按键表只绑定 G 时，鼠标仍由 HTML 的默认 onclick 处理。
                point(probe, "BUTTON0");
                check(screen.mouseClicked(x, y, 0), "默认点击没有命中按钮");
                screen.mouseReleased(x, y, 0);
                point(probe, "ready");
                tapOutside();
                log.accept("KEY_FALLBACK outsideIgnored=true");
                bindings("""
                        {"command_system:html.onclick":[{"key":"G","state":"down"}]}
                        """);
            }
            case 20 -> {
                if (configured().lastError().isEmpty()) return false;
                check(configured().configuration().orElseThrow().keybindings().values().containsKey("command_system:selector.world_short")
                        && probe.lines.contains("SELECTOR"), "错误候选替换了原页面");
                screen.onClose();
                pending = view.enter().thenAccept(ok -> check(!ok, "错误配置仍进入视角")).toCompletableFuture();
            }
            case 21 -> {
                check(game.screen == null && game.getCameraEntity() == game.player
                        && view.phase() == DroneView.Phase.OFF, "错误配置接管相机");
                log.accept("KEY_INVALID rejected=true noCameraSwitch=true");
                return true;
            }
        }
        waited = 0;
        stage++;
        return false;
    }
}
