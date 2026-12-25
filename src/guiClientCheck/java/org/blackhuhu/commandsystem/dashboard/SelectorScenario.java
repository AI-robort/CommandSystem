package org.blackhuhu.commandsystem.dashboard;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.subsystem.html.HtmlRegistryImpl;
import org.blackhuhu.commandsystem.api.subsystem.html.render.VirtualNode;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.HtmlRef;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static org.blackhuhu.commandsystem.dashboard.GuiFileCheck.log;

/** 使用测试世界的外部文件和真实屏幕回调。通过已发布视图和绘制文本检查，不能直接操作目录或账号表。 */
final class SelectorScenario {
    private static final int EXTRA = 14;
    private static final Path CUSTOM = Path.of("config/command_system/custom");
    private static final String[] NAMES = {"星港计划", "荒原防线", "深海基地", "北方铁路", "曙光工业", "群岛远征"};
    private int step;
    private long started = System.nanoTime(), lastId;
    private HtmlRef page;
    private GuiVM gui;
    private DataHandle directory;
    private CompletableFuture<DataObject> details, current;

    static void install() throws IOException {
        for (int i = 1; i <= EXTRA; i++) write(i, false);
    }

    private static String uuid(int i) { return "12345678-aaaa-bbbb-cccc-" + (100000000000L + i); }
    private static String name(int i) { return i <= NAMES.length ? NAMES[i - 1] : "远征计划 " + i; }
    private static Path manifest(int i) { return CUSTOM.resolve("test_" + i + "/build.json"); }

    private static void write(int i, boolean update) throws IOException {
        var build = manifest(i);
        Files.createDirectories(build.getParent());
        String description = update ? "更新后的简介" : "测试控制包 " + i;
        if (i == EXTRA) description += " 的内容很长，需要滚轮才能看到最后的标识。".repeat(30);
        Files.writeString(build, """
                {"packinfo":{"id":"demo:expedition","uuid":"%s","version":"1.%s",
                "name":"%s","author":"星海工作室","description":"%s","secret":"PRIVATE"},
                "client":{"gui":"ui.json"},"server":{"internal":"private.lua"}}
                """.formatted(uuid(i), i, update ? "热更新目录" : name(i), description));
    }

    static VirtualNode find(VirtualNode root, String id) {
        if (id.equals(root.getFileNode().getAttributes().get("id"))) return root;
        for (var child : root.children()) {
            var found = find(child, id);
            if (found != null) return found;
        }
        return null;
    }

    private static String field(VirtualNode root, String id) {
        var node = find(root, id);
        return node == null ? "" : node.get("text", String.class).orElse("");
    }

    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    private CompletableFuture<DataObject> detail() {
        var key = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("key", "demo:expedition#" + uuid(1)));
        return directory.get("detail", key).toCompletableFuture();
    }

    boolean tick(Minecraft game, KeyMapping key, Predicate<String> drawn) throws IOException {
        check(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(16), "选择器超时 " + step);
        if (page == null) {
            if (!(game.screen instanceof ControlPackScreen)) return false;
            gui = ControlPackScreen.getGuiVM();
            page = HtmlRegistryImpl.getInstance().getRef(gui).orElseThrow();
        }
        check(gui == ControlPackScreen.gui && HtmlRegistryImpl.getInstance().getRef(gui).orElseThrow() == page,
                "隐藏或重开时替换了 GuiVM 或 HTML 页面");
        if (page.getLastError().isPresent()) throw new AssertionError("加载选择器失败", page.getLastError().get());
        if (page.getView().isEmpty()) return false;
        var root = page.getView().orElseThrow().getRoots().getFirst();
        var packs = find(root, "packs");
        if (packs == null || packs.children().isEmpty()) return false;
        var list = packs.children();
        check(field(root, "current").contains("未选择") && find(root, "details") == null, "浏览自动产生选择或预览");
        switch (step) {
            case 0 -> {
                if (!drawn.test("初始控制包")) return false;
                check(list.size() == EXTRA + 1 && list.getLast().getVisibleArea().h() == 0, "列表数量或裁剪不正确");
                var bounds = list.getFirst().getVisibleArea();
                check(!game.screen.mouseClicked(bounds.x() + 5, bounds.y() + 5, 0)
                        && !game.screen.mouseScrolled(bounds.x(), bounds.y(), 0, -1), "屏幕提前绑定了输入");
                check(list.getFirst().getOperations().isEmpty(), "模板仍绑定点击操作");
                lastId = list.getLast().getInstanceId();
                directory = ClientManager.getInstance().remote().getHandle("control_pack", null);
                check(directory.getBridges().keySet().equals(java.util.Set.of("list", "detail", "current")), "公共查询签发越界");
                details = detail();
                current = directory.get("current", null).toCompletableFuture();
            }
            case 1 -> {
                if (!details.isDone() || !current.isDone()) return false;
                var item = details.join();
                check(current.join().values().isEmpty() && name(1).equals(item.get("name").orElseThrow().toJava(String.class))
                        && item.get("secret").isEmpty() && item.get("server").isEmpty()
                        && item.get("description").orElseThrow().toJava(String.class).equals("测试控制包 1"), "远端详情错误");
                check(game.screen.keyPressed(GLFW.GLFW_KEY_H, 0, 0) && game.screen == null && !page.isClosed(), "H 隐藏释放了页面");
                write(1, true);
            }
            case 2 -> {
                check(game.screen == null, "后台更新意外打开屏幕");
                if (!list.get(1).children().getLast().children().getFirst().get("text", String.class)
                        .filter("热更新目录"::equals).isPresent()) return false;
                if (!directory.getBridges().get("detail").getDirtyMark().getAsBoolean()) return false;
                check(list.getLast().getInstanceId() == lastId, "列表变化时重建未变行");
                details = detail();
                Files.delete(manifest(2));
            }
            case 3 -> {
                if (!details.isDone() || list.size() != EXTRA) return false;
                check(game.screen == null && list.getLast().getInstanceId() == lastId, "后台重排丢失行身份");
                check(details.join().get("description").orElseThrow().toJava(String.class).equals("更新后的简介"),
                        "详情未刷新");
                KeyMapping.click(key.getKey());
            }
            case 4 -> {
                if (!(game.screen instanceof ControlPackScreen) || !drawn.test("热更新目录")) return false;
                log("H selector: remote list and detail, no account or input, stable rows and VM, hidden manifest edits and removal passed");
                return true;
            }
            default -> throw new AssertionError(step);
        }
        started = System.nanoTime();
        log("Selector step " + ++step + ", entries " + list.size() + ", visible " + (game.screen != null));
        return false;
    }
}
