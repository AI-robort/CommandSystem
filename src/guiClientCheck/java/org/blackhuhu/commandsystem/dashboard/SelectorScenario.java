package org.blackhuhu.commandsystem.dashboard;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebImport;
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
    private long started = System.nanoTime(), lastId, holdUntil;
    private HtmlRef page;
    private GuiVM gui;
    private DataHandle directory, mirror;
    private CompletableFuture<DataObject> details, current, builtin;

    static void install() throws IOException {
        var exported = Path.of("config/command_system/builtin/commandsystem_starter/ui/main.json");
        check(Files.isRegularFile(exported) && Files.notExists(CUSTOM.resolve("commandsystem_starter")), "内置包导出目录错误");
        Files.writeString(exported, "{\"title\":\"edited disk copy\"}");
        for (int i = 1; i <= EXTRA; i++) write(i, false);
        Files.writeString(manifest(3).resolveSibling("private.lua"), "return 3");
        Files.writeString(manifest(3).resolveSibling("ui.json"),
                "{\"title\":\"local-partial\",\"import\":{\"main\":\"absent.html\"}}");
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

    private static void click(Minecraft game, VirtualNode node) {
        var area = node.getVisibleArea();
        check(area.w() > 0 && area.h() > 0, "点击目标不可见 " + area);
        double x = area.x() + area.w() * .5, y = area.y() + area.h() * .5;
        check(game.screen.mouseClicked(x, y, 0), "按下未送到界面");
        check(game.screen.mouseReleased(x, y, 0), "松开未送到界面");
    }

    private static void scroll(Minecraft game, VirtualNode node, double dy) {
        var area = node.getVisibleArea();
        check(game.screen.mouseScrolled(area.x() + 5, area.y() + 4, 0, dy), "滚轮未送到界面");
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
        if (step < 15) check(field(root, "current").contains("未选择"), "浏览改变了已确认的选择");
        switch (step) {
            case 0 -> {
                if (!drawn.test("初始控制包")) return false;
                check(list.size() == EXTRA + 1 && list.getLast().getVisibleArea().h() == 0, "列表数量或裁剪不正确");
                check(find(root, "details") == null && list.getFirst().getOperations().containsKey("onclick"),
                        "默认预览状态或行事件错误");
                lastId = list.getLast().getInstanceId();
                directory = ClientManager.getInstance().remote().getHandle("control_pack", null);
                check(directory.getBridges().keySet().equals(java.util.Set.of("list", "detail", "current", "select", "client")), "选择器签发越界");
                details = detail();
                current = directory.get("current", null).toCompletableFuture();
                // 点击深层文本，操作必须从文字沿到行节点，并带上该行作用域。
                click(game, list.getFirst().children().getLast().children().getFirst());
            }
            case 1 -> {
                if (!details.isDone() || !current.isDone() || !field(root, "detail-name").equals("初始控制包")) return false;
                check(field(root, "author").contains("Command System") && field(root, "description").contains("基础科技")
                        && field(root, "identifier").equals("commandsystem:starter") && drawn.test("正在预览"), "详情未真正绘制");
                var item = details.join();
                check(current.join().values().isEmpty() && name(1).equals(item.get("name").orElseThrow().toJava(String.class))
                        && item.get("secret").isEmpty() && item.get("server").isEmpty()
                        && item.get("description").orElseThrow().toJava(String.class).equals("测试控制包 1"), "远端详情错误");
                if (holdUntil == 0) {
                    holdUntil = System.nanoTime() + TimeUnit.SECONDS.toNanos(Integer.getInteger("commandsystem.htmlPreviewSeconds", 0));
                    log("Starter detail ready");
                }
                if (System.nanoTime() < holdUntil) { started = System.nanoTime(); return false; }
                click(game, list.get(1));
                click(game, list.get(2));
            }
            case 2 -> {
                if (!field(root, "uuid").equals(uuid(2))) return false;
                check(field(root, "detail-name").equals(name(2)) && field(root, "version").equals("v1.2"), "快速切换串包");
                click(game, list.get(1).children().getLast().children().getLast());
            }
            case 3 -> {
                if (!field(root, "uuid").equals(uuid(1))) return false;
                check(game.screen.keyPressed(GLFW.GLFW_KEY_H, 0, 0) && game.screen == null && !page.isClosed(), "H 隐藏释放了页面");
                write(1, true);
            }
            case 4 -> {
                check(game.screen == null, "后台更新意外打开屏幕");
                if (!field(root, "detail-name").equals("热更新目录") || !field(root, "description").equals("更新后的简介")) return false;
                if (!directory.getBridges().get("detail").getDirtyMark().getAsBoolean()) return false;
                check(list.getLast().getInstanceId() == lastId, "列表变化时重建未变行");
                details = detail();
                Files.delete(manifest(2));
            }
            case 5 -> {
                if (!details.isDone() || list.size() != EXTRA) return false;
                check(game.screen == null && list.getLast().getInstanceId() == lastId, "后台重排丢失行身份");
                check(details.join().get("description").orElseThrow().toJava(String.class).equals("更新后的简介"), "详情未刷新");
                KeyMapping.click(key.getKey());
            }
            case 6 -> {
                if (!(game.screen instanceof ControlPackScreen) || !drawn.test("热更新目录")) return false;
                check(field(root, "uuid").equals(uuid(1)), "重开丢失预览");
                scroll(game, packs, -100);
            }
            case 7 -> {
                if (list.getLast().getVisibleArea().h() == 0) return false;
                check(list.getFirst().getVisibleArea().h() == 0 && list.getLast().getInstanceId() == lastId,
                        "目录滚动后节点或裁剪错误");
                click(game, list.getLast());
            }
            case 8 -> {
                if (!field(root, "uuid").equals(uuid(EXTRA))) return false;
                check(drawn.test(name(EXTRA)) && find(root, "uuid").getVisibleArea().h() == 0, "滚动后命中或详情裁剪错误");
                scroll(game, find(root, "details"), -1000);
            }
            case 9 -> {
                if (find(root, "uuid").getVisibleArea().h() == 0) return false;
                check(list.getLast().getVisibleArea().h() > 0, "滚动详情影响目录");
                Files.delete(manifest(EXTRA));
                current = directory.get("current", null).toCompletableFuture();
            }
            case 10 -> {
                if (list.size() != EXTRA - 1 || find(root, "details") != null || !current.isDone()) return false;
                check(current.join().values().isEmpty(), "预览改写了账号选择");
                scroll(game, packs, 100);
            }
            case 11 -> {
                if (list.getFirst().getVisibleArea().h() == 0) return false;
                log("H selector: gesture bridge, text-to-row bubble, latest UUID, no selection, hidden refresh and two independent scroll areas passed");
                mirror = ClientManager.getInstance().call("get_control_build", null);
                current = mirror.get("read", null).toCompletableFuture();
                click(game, list.get(1));
            }
            case 12 -> {
                if (!current.isDone() || !field(root, "uuid").equals(uuid(1)) || !drawn.test("确认选包")) return false;
                check(current.join().values().isEmpty(), "本地提前出现了选择");
                click(game, find(root, "confirm-label"));
            }
            case 13 -> {
                if (!field(root, "help").equals("控制包入口不可用")) return false;
                check(!mirror.getBridges().get("read").getDirtyMark().getAsBoolean(), "无效选择污染本地同步数据");
                click(game, list.getFirst());
            }
            case 14 -> {
                if (!field(root, "detail-name").equals("初始控制包") || !drawn.test("确认选包")) return false;
                click(game, find(root, "confirm"));
            }
            case 15 -> {
                if (!field(root, "current").contains("初始控制包") || !drawn.test("使用中")
                        || !field(root, "help").equals("已创建新账号")) return false;
                check(mirror.getBridges().get("read").getDirtyMark().getAsBoolean(), "首次确认没有同步本地选择");
                check(directory.getBridges().get("current").getDirtyMark().getAsBoolean(), "建号未撤销旧远端句柄");
                current = mirror.get("read", null).toCompletableFuture();
                details = directory.get("current", null).toCompletableFuture();
                builtin = ClientManager.getInstance().call("get_control_build",
                        new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("key", "gui")))
                        .get("read", null).toCompletableFuture();
            }
            case 16 -> {
                if (!current.isDone() || !details.isDone() || !builtin.isDone()) return false;
                var view = builtin.join().get("root").orElseThrow().toJava(FileWebImport.class);
                check("初始控制包".equals(view.data().get("title").orElseThrow().toJava(String.class))
                        && view.getNickname("main").isPresent(), "builtin 读取了被改动的磁盘副本");
                log("Built-in pack: edited disk export ignored, GUI graph loaded from game resources");
                check("ui/main.json".equals(current.join().get("gui").orElseThrow().toJava(String.class))
                        && current.join().get("tech_pack").isEmpty(), "本地 player 未使用 starter 客户端分区");
                check("REAPPLY".equals(details.join().get("errorCode").orElseThrow().toJava(String.class)), "旧远端句柄复活");
                click(game, list.get(2));
            }
            case 17 -> {
                if (!field(root, "uuid").equals(uuid(3)) || !drawn.test("确认选包")) return false;
                click(game, find(root, "confirm-label"));
            }
            case 18 -> {
                if (!field(root, "current").contains(name(3)) || !drawn.test("使用中")
                        || !field(root, "help").equals("已创建新账号")) return false;
                check(mirror.getBridges().get("read").getDirtyMark().getAsBoolean(), "再次确认没有同步到固定 player 表");
                current = mirror.get("read", null).toCompletableFuture();
                details = ClientManager.getInstance().remote().getHandle("control_pack", null)
                        .get("current", null).toCompletableFuture();
            }
            case 19 -> {
                if (!current.isDone() || !details.isDone()) return false;
                check("ui.json".equals(current.join().get("gui").orElseThrow().toJava(String.class))
                        && current.join().values().size() == 1, "客户端读到了服务端数据");
                check(("demo:expedition#" + uuid(3)).equals(details.join().get("controlPackKey").orElseThrow().toJava(String.class))
                        && details.join().values().size() == 1, "服务端选择不符或泄漏额外字段");
                log("H confirm: missing entry rejected, created starter then another account, same local player and HTML, old grants revoked, client section synced");
                current = ClientManager.getInstance().call("get_control_build",
                        new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("key", "gui")))
                        .get("read", null).toCompletableFuture();
            }
            case 20 -> {
                if (!current.isDone()) return false;
                verifyCustom(current.join());
                log("Custom pack: missing import returned empty, no automatic download or bake");
                return true;
            }
            default -> throw new AssertionError(step);
        }
        started = System.nanoTime();
        log("Selector step " + ++step + ", entries " + list.size() + ", visible " + (game.screen != null));
        return false;
    }

    static void verifyCustom(DataObject result) {
        check(result.values().isEmpty(), "本地包缺少依赖时应返回空数据");
        check(Files.notExists(manifest(3).resolveSibling("absent.html")), "擅自补齐了玩家控制包");
        check(Files.notExists(Path.of("config/command_system/cache")), "控制包读取触发了烘焙");
    }
}
