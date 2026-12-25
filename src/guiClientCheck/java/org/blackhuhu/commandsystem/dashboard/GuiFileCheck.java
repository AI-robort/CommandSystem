package org.blackhuhu.commandsystem.dashboard;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebImport;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.HtmlRef;
import org.blackhuhu.commandsystem.backend.ClientBackend;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** 在隔离世界里通过实际键位打开页面。外部编辑只写本轮游戏目录中的配置副本。 */
@EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
public final class GuiFileCheck {
    private static final String REPORT = System.getProperty("commandsystem.guiFileCheck");
    private static final Path FILE = Path.of("config/command_system/custom_gui/gui_file.json");
    private static final String ORIGINAL = "GuiVM 热更新测试";
    private static final String EDITED = "即时更新 A";
    private static final String REPLACED = "即时更新 B";
    private static final String FIXED = "修复成功 B";
    private static final String HIDDEN = "后台完成 C";
    private static final long START = System.nanoTime();
    private static KeyMapping key;
    private static GuiFileScreen screen;
    private static GuiVM fileVM;
    private static int hiddenTicks;
    private static DataHandle observer;
    private static DataHandle beforeLogin;
    private static CompletableFuture<DataObject> opening;
    private static CompletableFuture<DataObject> malformed;
    private static HtmlRef oldPage;
    private static BooleanSupplier dirty;
    private static CompletableFuture<DataObject> read;
    private static CompletableFuture<Void> reload;
    private static int step;
    private static int frames;
    private static String shown;
    private static long malformedAt;
    private static Throwable problem;
    private static HtmlPreviewCheck html;

    /** 仍由游戏驱动 Screen 渲染，记录真实居中绘制调用并转交给原版绘图方法。 */
    @SubscribeEvent
    public static void render(ScreenEvent.Render.Pre event) {
        if (html != null && event.getScreen() instanceof ControlPackScreen page) {
            try { html.render(page, event); }
            catch (Throwable failure) { problem = failure; }
            return;
        }
        if (REPORT == null || !(event.getScreen() instanceof GuiFileScreen page) || step < 0) return;
        event.setCanceled(true);
        try {
            var graphics = new GuiGraphics(Minecraft.getInstance(), event.getGuiGraphics().bufferSource()) {
                @Override public void drawCenteredString(Font font, String text, int x, int y, int color) {
                    check(x == guiWidth() / 2 && y == (guiHeight() - font.lineHeight) / 2, "文字未居中");
                    shown = text;
                    frames++;
                    super.drawCenteredString(font, text, x, y, color);
                }
            };
            page.renderWithTooltip(graphics, event.getMouseX(), event.getMouseY(), event.getPartialTick());
        } catch (Throwable failure) {
            problem = failure;
        }
    }

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (REPORT == null || step < 0) return;
        var game = Minecraft.getInstance();
        try {
            if (problem != null) throw problem;
            check(System.nanoTime() - START < TimeUnit.MINUTES.toNanos(3), "等待超时 " + game.screen);
            if (step >= 3 && step <= 12) check(game.screen == screen, "刷新过程中替换了 Screen");
            switch (step) {
                case 0 -> {
                    if (!(game.screen instanceof TitleScreen) || game.getOverlay() != null) return;
                    if (beforeLogin == null) {
                        SelectorScenario.install();
                        var input = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("build", "selector"));
                        beforeLogin = ClientManager.getInstance().call("html_instance", input);
                        opening = beforeLogin.get("read", null).toCompletableFuture();
                        return;
                    }
                    if (!opening.isDone()) return;
                    oldPage = opening.join().get("ref").orElseThrow().toJava(HtmlRef.class);
                    check(!oldPage.isClosed(), "从 build 清单取得了失效的页面");
                    step++;
                    var rules = new GameRules();
                    rules.getRule(GameRules.RULE_SPAWN_CHUNK_RADIUS).set(0, null);
                    var settings = new LevelSettings("GuiFileCheck", GameType.CREATIVE, false, Difficulty.PEACEFUL,
                            true, rules, WorldDataConfiguration.DEFAULT);
                    game.createWorldOpenFlows().createFreshLevel("GuiFileCheck", settings, new WorldOptions(42, false, false),
                            registries -> registries.registryOrThrow(Registries.WORLD_PRESET).getHolderOrThrow(WorldPresets.FLAT)
                                    .value().createWorldDimensions(), game.screen);
                }
                case 1 -> {
                    if (game.player == null || game.screen != null || game.getOverlay() != null) return;
                    check(GuiFileScreen.gui == null && ControlPackScreen.gui == null, "打开前提前创建常驻界面");
                    check(oldPage.isClosed() && oldPage.getView().isEmpty(), "登录后旧账号 HTML 页面仍有效");
                    var rejection = beforeLogin.get("read", null).toCompletableFuture().join();
                    check(rejection.get("errorCode").orElseThrow().toJava(String.class).equals("REAPPLY"),
                            "旧账号句柄可以跨登录创建页面");
                    log("html_instance resolved selector via layers, login invalidated the previous page and handle");
                    key = Arrays.stream(game.options.keyMappings)
                            .filter(mapping -> mapping.getName().equals("key.commandsystem.gui_file"))
                            .findFirst().orElseThrow();
                    check(key.getKey().getValue() == GLFW.GLFW_KEY_G, "默认键错误");
                    KeyMapping.click(key.getKey());
                    step++;
                }
                case 2 -> {
                    if (!(game.screen instanceof GuiFileScreen page) || !ORIGINAL.equals(shown)) return;
                    screen = page;
                    var request = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("key", "gui_file"));
                    observer = ClientManager.getInstance().call("get_build", request);
                    dirty = observer.getBridges().get("read").getDirtyMark();
                    refresh();
                    log("G opened the registered layer and drew the default text at screen center");
                    step++;
                }
                case 3 -> {
                    if (!read.isDone()) return;
                    verify(ORIGINAL);
                    edit("{\"test\":\"" + EDITED + "\"}");
                    step++;
                }
                case 4 -> {
                    if (!dirty.getAsBoolean() || !EDITED.equals(shown)) return;
                    refresh();
                    step++;
                }
                case 5 -> {
                    if (!read.isDone()) return;
                    verify(EDITED);
                    log("get_build read bridge clean -> dirty -> clean, same Screen drew " + shown);
                    var temp = Files.createTempFile(FILE.getParent(), "editor-", ".tmp");
                    Files.writeString(temp, "{\"test\":\"" + REPLACED + "\"}");
                    Files.move(temp, FILE, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    step++;
                }
                case 6 -> {
                    if (!dirty.getAsBoolean() || !REPLACED.equals(shown)) return;
                    refresh();
                    step++;
                }
                case 7 -> {
                    if (!read.isDone()) return;
                    verify(REPLACED);
                    log("Same-length atomic file replacement marked dirty and drew " + shown);
                    edit("{\"test\":");
                    step++;
                }
                case 8 -> {
                    if (!dirty.getAsBoolean()) return;
                    refresh();
                    malformedAt = System.nanoTime();
                    step++;
                }
                case 9 -> {
                    check(REPLACED.equals(shown), "无效 JSON 覆盖了可用文本");
                    if (!read.isDone() || System.nanoTime() - malformedAt < TimeUnit.SECONDS.toNanos(1)) return;
                    check(read.join().get("errorCode").isPresent(), "无效 JSON 未被拒绝");
                    edit("{\"test\":\"" + FIXED + "\"}");
                    step++;
                }
                case 10 -> {
                    if (!FIXED.equals(shown)) return;
                    log("Invalid JSON retained the last valid text, then the same Screen drew " + shown);
                    reload = game.reloadResourcePacks();
                    step++;
                }
                case 11 -> {
                    if (!reload.isDone() || game.getOverlay() != null) return;
                    reload.join();
                    refresh();
                    step++;
                }
                case 12 -> {
                    if (!read.isDone()) return;
                    verify(FIXED);
                    check(FIXED.equals(shown), "资源重载后预览被覆盖");
                    log("Resource reload kept the local file and screen");
                    fileVM = GuiFileScreen.getGuiVM();
                    check(screen.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0) && game.screen == null, "Esc 关闭失败");
                    shown = null;
                    edit("{\"test\":\"" + HIDDEN + "\"}");
                    step = 15;
                }
                case 15 -> {
                    check(game.screen == null && fileVM == GuiFileScreen.gui, "G 隐藏后丢失界面");
                    if (!dirty.getAsBoolean()) return;
                    refresh();
                    step = 16;
                }
                case 16 -> {
                    if (!read.isDone() || ++hiddenTicks < 12) return;
                    verify(HIDDEN);
                    check(shown == null && game.screen == null, "隐藏窗口仍然绘制");
                    KeyMapping.click(key.getKey());
                    step = 13;
                }
                case 13 -> {
                    if (!(game.screen instanceof GuiFileScreen page) || shown == null) return;
                    check(page != screen && fileVM == GuiFileScreen.getGuiVM() && HIDDEN.equals(shown), "重开 G 首帧未复用后台结果");
                    log("G reused its VM and drew the hidden edit on reopening. Centered draws = " + frames);
                    check(page.keyPressed(GLFW.GLFW_KEY_G, 0, 0), "关闭 G 预览失败");
                    html = new HtmlPreviewCheck();
                    step++;
                }
                case 14 -> {
                    if (!html.tick(game)) return;
                    game.level.disconnect();
                    game.disconnect(new TitleScreen());
                    game.setScreen(new TitleScreen());
                    step = 17;
                }
                case 17 -> {
                    if (game.getSingleplayerServer() != null || game.level != null) return;
                    check(html.released() && ControlPackScreen.gui == null && GuiFileScreen.gui == null, "离开世界后常驻界面未回收");
                    log("World exit released both VMs and the HTML page");
                    // 本轮专用世界，故意把上限调到低于已有数量，不能删掉仍被控制的账号。
                    var folder = Path.of("saves/GuiFileCheck");
                    check(Files.isRegularFile(folder.resolve("data/commandsystem_accounts.dat")), "缺失主世界账号存档");
                    try (var files = Files.list(Path.of("config/command_system/cache/client/remote"))) {
                        var products = files.filter(path -> path.toString().endsWith(".bake")).toList();
                        check(products.size() == 1, "单入口未生成唯一烘焙成品");
                        shipped = products.getFirst();
                        written = Files.getLastModifiedTime(shipped);
                    }
                    Files.createDirectories(folder.resolve("serverconfig"));
                    Files.writeString(folder.resolve("serverconfig/commandsystem-server.toml"), "worldAccountLimit = 1\n");
                    step++;
                    game.createWorldOpenFlows().openWorld("GuiFileCheck", () -> problem = new AssertionError("无法重开测试世界"));
                }
                case 18 -> {
                    if (game.player == null || game.level == null || game.screen != null || game.getOverlay() != null) return;
                    var client = ClientManager.getInstance();
                    observer = client.remote().getHandle("control_pack", null);
                    if (!observer.getBridges().containsKey("current")) return;
                    read = observer.get("current", null).toCompletableFuture();
                    opening = client.call("get_control_build", null).get("read", null).toCompletableFuture();
                    var batch = "bake {\"request\":[\"control_pack:gui\",\"control_pack:script\",\"control_pack:gui\"]}";
                    restored = ClientBackend.getInstance().function(new CallIdentity.SystemIdentity() {}, batch)
                            .thenCompose(reply -> {
                                check(reply.values().isEmpty(), "批量烘焙失败或回执带回了文件内容");
                                return client.call("get_control_build", new org.blackhuhu.commandsystem.util.data_object.DataObject(
                                        Map.of("key", "gui"))).get("read", null);
                            }).toCompletableFuture();
                    var extra = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of(
                            "key", "commandsystem:starter#1739b289-85c6-45b7-9c67-b2b047924cf6",
                            "account", "untrusted", "player", "untrusted"));
                    malformed = observer.get("select", extra).toCompletableFuture();
                    step++;
                }
                case 19 -> {
                    if (!read.isDone() || !opening.isDone() || !malformed.isDone() || !restored.isDone()) return;
                    SelectorScenario.verifyRemote(restored.join());
                    check(written.equals(Files.getLastModifiedTime(shipped)), "相同快照在重连后重复烘焙");
                    try (var files = Files.list(shipped.getParent())) {
                        check(files.filter(path -> path.toString().endsWith(".bake")).count() == 2, "批量补取缺少独立的脚本成品");
                    }
                    log("Batch bake: reused GUI and fetched script in one system command");
                    log("Remote pack: reopened world reused validated product with HTML, CSS and nested Lua");
                    check("INVALID_INPUT".equals(malformed.join().get("errorCode").orElseThrow().toJava(String.class)),
                            "服务端接受了客户端指定的玩家或账号");
                    check("demo:expedition#12345678-aaaa-bbbb-cccc-100000000003".equals(
                            read.join().get("controlPackKey").orElseThrow().toJava(String.class)), "真实存档未恢复选包");
                    check("ui.json".equals(opening.join().get("gui").orElseThrow().toJava(String.class)),
                            "重新登录后未同步到本地 player");
                    var request = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of(
                            "key", "commandsystem:starter#1739b289-85c6-45b7-9c67-b2b047924cf6"));
                    read = observer.get("select", request).toCompletableFuture();
                    step++;
                }
                case 20 -> {
                    if (!read.isDone()) return;
                    check("ACCOUNT_LIMIT".equals(read.join().get("errorCode").orElseThrow().toJava(String.class)),
                            "未遵守当前世界的服务端账号上限");
                    read = observer.get("current", null).toCompletableFuture();
                    step++;
                }
                case 21 -> {
                    if (!read.isDone()) return;
                    check("demo:expedition#12345678-aaaa-bbbb-cccc-100000000003".equals(
                            read.join().get("controlPackKey").orElseThrow().toJava(String.class)),
                            "满额失败丢失原选择");
                    log("World reopened: selection restored before H, client player synced, extra identity fields rejected, serverconfig limit kept original binding");
                    game.level.disconnect();
                    game.disconnect(new TitleScreen());
                    game.setScreen(new TitleScreen());
                    step++;
                }
                case 22 -> {
                    if (game.getSingleplayerServer() != null || game.level != null) return;
                    step = -1;
                    game.stop();
                    log("PASS");
                }
            }
        } catch (Throwable error) {
            error.printStackTrace();
            log("FAIL step " + step + " shown=" + shown + " " + error);
            step = -1;
            game.stop();
        }
    }

    private static Path shipped;
    private static java.nio.file.attribute.FileTime written;
    private static CompletableFuture<DataObject> restored;

    private static void refresh() {
        read = observer.get("read", null).toCompletableFuture().orTimeout(10, TimeUnit.SECONDS);
    }

    private static void verify(String expected) {
        var root = read.join().get("root").orElseThrow().toJava(FileWebImport.class);
        check(expected.equals(root.data().get("test").orElseThrow().toJava(String.class)), "文件网内容错误");
        check(!dirty.getAsBoolean(), "完成读取后仍为脏");
    }

    private static void edit(String json) throws IOException {
        Files.writeString(FILE, json, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
    }

    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    static void log(String line) {
        try {
            Files.writeString(Path.of(REPORT), line + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }
}
