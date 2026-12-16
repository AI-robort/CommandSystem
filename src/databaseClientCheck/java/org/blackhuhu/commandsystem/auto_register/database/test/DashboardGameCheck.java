package org.blackhuhu.commandsystem.auto_register.database.test;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.FormattedCharSequence;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.FileModule;
import org.blackhuhu.commandsystem.api.sub_system.file_web.FileWeb;
import org.blackhuhu.commandsystem.api.sub_system.html.css.CssProperty;
import org.blackhuhu.commandsystem.api.sub_system.html.register.RegisterRender;
import org.blackhuhu.commandsystem.api.sub_system.html.register.RegisterRenderPass;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.data.ValueSource;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.render.RenderMethod;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.render.RenderPass;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.auto_register.custom_gui_setting.CustomGuiSettingFiles;
import org.blackhuhu.commandsystem.dashboard.ControlPackScreen;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;
import org.blackhuhu.commandsystem.subsystem.database.DatabasePaths;
import org.joml.Vector3f;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import static org.blackhuhu.commandsystem.subsystem.database.FileSystemModule.filesOf;

/** 在独立测试世界使用已注册的按键打开真实 Screen。测试绘制方法只记录最终交付的文字和位置。 */
public final class DashboardGameCheck {
    private static final Path DIR = DatabasePaths.root().resolve("custom_gui_setting");
    private static final String PREFIX = CustomGuiSettingFiles.KEY + ":";
    private static final String MAIN = PREFIX + "main.html";
    private static final Map<String,RenderArea> drawn = new HashMap<>();
    private static final String LONG_HINT = "这是有内边距的多行正文，文字换行后应当撑开容器。".repeat(2);

    /** 走真实 Screen 和文字绘制方法，核对变换后的文字行与 GuiGraphics 裁剪栈。 */
    static final class TextProbe extends GuiGraphics {
        final ArrayList<String> lines = new ArrayList<>();
        final ArrayList<Float> centers = new ArrayList<>();
        final ArrayList<Float> middleY = new ArrayList<>();
        final ArrayList<String> clipped = new ArrayList<>();
        final Map<String,RenderArea> boxes = new HashMap<>();
        final ArrayList<RenderArea> verticalBars = new ArrayList<>();

        TextProbe(Minecraft game) { super(game, game.renderBuffers().bufferSource()); }

        @Override public void fill(int x, int y, int right, int bottom, int color) {
            // 测试页没有边框。记录实际提交并落在裁剪区内的窄竖条，分别核对轨道和滑块。
            if (right > x && right - x <= 4 && bottom - y > right - x
                    && containsPointInScissor(x, y) && containsPointInScissor(right - 1, bottom - 1)) {
                verticalBars.add(new RenderArea(x, y, right - x, bottom - y));
            }
        }
        @Override public void fillGradient(int x, int y, int right, int bottom, int topColor, int bottomColor) {}

        @Override public int drawString(Font font, FormattedCharSequence text, int x, int y, int color, boolean shadow) {
            var line = new StringBuilder();
            text.accept((index, style, point) -> { line.appendCodePoint(point); return true; });
            int width = font.width(text);
            var matrix = pose().last().pose();
            var start = new Vector3f(x, y, 0).mulPosition(matrix);
            var end = new Vector3f(x + width, y + font.lineHeight, 0).mulPosition(matrix);
            lines.add(line.toString());
            centers.add((start.x + end.x) / 2);
            middleY.add((start.y + end.y) / 2);
            if (!containsPointInScissor((int) Math.floor(start.x), (int) Math.floor(start.y))
                    || !containsPointInScissor((int) Math.ceil(end.x) - 1, (int) Math.ceil(end.y) - 1)) {
                clipped.add(line + " [" + start.x + "," + start.y + " - " + end.x + "," + end.y + "]");
            }
            return x + width;
        }
    }

    private void verifyText(Minecraft game, String phase) {
        var probe = new TextProbe(game);
        drawn.clear();
        game.screen.render(probe, 0, 0, 0);
        check(drawn.size() == 5, "本帧没有完整绘制五个文字节点");
        String content = String.join("", probe.lines).replace(" ", "");
        var missing = drawn.keySet().stream().filter(t -> !content.contains(t.replace(" ", ""))).toList();
        log.accept("DASHBOARD_TEXT " + phase + " lines=" + probe.lines.size()
                + " missing=" + missing + " clipped=" + probe.clipped);
        check(missing.isEmpty() && probe.clipped.isEmpty(), "文字缺失或超出裁剪区");
        if (phase.equals("open")) {
            check(firstCenters.equals(probe.centers), "鼠标悬停或 CSS 刷新后文字发生跳动 " + probe.centers);
            log.accept("DASHBOARD_ALIGN stableAfterHoverAndCss=true");
        }
        if (drawn.containsKey(LONG_HINT)) {
            var hint = drawn.get(LONG_HINT);
            var footer = drawn.entrySet().stream().filter(e -> e.getKey().contains("Esc")).findFirst().orElseThrow().getValue();
            check(probe.lines.size() > 5 && hint.h() >= 2 * game.font.lineHeight + 8
                    && footer.y() >= hint.y() + hint.h(), "多行文字没有撑开父容器");
            log.accept("DASHBOARD_WRAP hint=" + hint + " footerY=" + footer.y());
        }
    }

    @Version("1.0.0") @RegisterRenderPass(value = "dashboard-check", since = "1")
    public static final class CheckStyle implements CssProperty {
        @Override public RenderPass renderFactory(String value) { return null; }
    }

    @Version("1.0.0") @RegisterRender(value = "dashboard-check", since = "1")
    public static final class Draw implements RenderMethod {
        @Override public void render(GuiGraphics graphics, int x, int y, float tick, RenderArea area,
                                     ValueSource.Snapshot value) {
            if (!(Minecraft.getInstance().screen instanceof ControlPackScreen)) return;
            if (value.property("text") != null) drawn.put(value.property("text"), area);
            if (graphics instanceof TextProbe probe) probe.boxes.put(value.property("id"), area);
        }
    }

    private final DataObject empty;
    private final FileWeb web;
    private final Consumer<String> log;
    private final DirtyMarkTransfer dirty = new DirtyMarkTransfer();
    private final CompletableFuture<DataObject> page, theme, nested, binary;
    private final String original;
    private final InputConstants.Key h = InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_H);
    private CompletableFuture<DataObject> changed;
    private final int previewSeconds = Math.clamp(Integer.getInteger("commandsystem.dashboardPreviewSeconds", 0), 0, 60);
    private long previewUntil;
    private List<Float> firstCenters;
    private int step, wait;
    private DashboardFlowCheck flow;
    private Object cached;
    private ControlPackScreen active;

    DashboardGameCheck(DataObject empty, FileWeb web, Consumer<String> log) throws IOException {
        this.empty = empty;
        this.web = web;
        this.log = log;
        var database = DatabaseNetwork.client();
        check(filesOf(database).has(CustomGuiSettingFiles.KEY, FileModule.class)
                && ControlPackScreen.ENTRY.equals("selector") && Files.isRegularFile(DIR.resolve("gui.json")), "选包页面文件根或入口错误");
        // 保留单列首帧对齐、换行和滚动回归检查，双栏选包由 PackGameCheck 验证。
        for (var name : List.of("main.html", "theme.css")) {
            try (var in = DashboardGameCheck.class.getResourceAsStream("/dashboard-fixture/" + name)) {
                Files.copy(java.util.Objects.requireNonNull(in), DIR.resolve(name),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        }
        original = Files.readString(DIR.resolve("main.html"));
        check(original.contains("控制包选择") && Files.isRegularFile(DIR.resolve("theme.css")), "示例缺失");
        Files.createDirectories(DIR.resolve("nested/pages"));
        Files.writeString(DIR.resolve("nested/pages/hello.txt"), "你好，控制包");
        Files.write(DIR.resolve("nested/icon.bin"), new byte[] { (byte) 0xff, 42 });
        binary = database.read(PREFIX + "nested/icon.bin", empty).toCompletableFuture();
        page = database.read(MAIN, empty, dirty).toCompletableFuture();
        theme = database.read(PREFIX + "theme.css", empty).toCompletableFuture();
        nested = database.read(PREFIX + "nested/pages/hello.txt", empty).toCompletableFuture();
    }

    boolean tick(Minecraft game) throws IOException {
        if (previewUntil != 0 && System.nanoTime() < previewUntil) return false;
        if (++wait > 300) throw new AssertionError("dashboard timeout " + step + ", screen=" + game.screen + ", drawn=" + drawn);
        switch (step) {
            case 0 -> {
                if (!page.isDone() || !theme.isDone() || !nested.isDone() || !binary.isDone()) return false;
                check(page.join().getString("body").equals(original) && theme.join().getString("body").contains("#heading")
                        && nested.join().getString("body").equals("你好，控制包"), "数据库正文不符");
                check(Arrays.equals(binary.join().get("bytes", byte[].class), new byte[] { (byte) 0xff, 42 }), "非文本内容损坏");
                check(Arrays.stream(game.options.keyMappings).anyMatch(key -> key.getName().equals("key.commandsystem.control_packs")
                        && key.getKey().equals(h)), "默认 H 键未注册");
                check(game.screen == null, "测试前存在其他界面");
                log.accept("DASHBOARD_DATABASE main=true css=true nested=true binary=true key=H");
                KeyMapping.click(h);
            }
            case 1 -> {
                if (!(game.screen instanceof ControlPackScreen screen) || web.getNode(MAIN).isEmpty()
                        || web.getNode(PREFIX + "theme.css").isEmpty()) return false;
                check(!screen.isPauseScreen(), "页面暂停了游戏");
                // 必须在写 CSS 和发送输入之前取样，后续的样式刷新可能掩盖首次装载的继承错误。
                var first = new TextProbe(game);
                screen.render(first, 0, 0, 0);
                if (first.lines.isEmpty()) return false;
                float center = screen.width / 2.0f;
                log.accept("DASHBOARD_FIRST_PAINT expected=" + center + " centers=" + first.centers);
                check(first.lines.size() >= 5 && first.clipped.isEmpty()
                        && first.centers.stream().allMatch(x -> Math.abs(x - center) <= 1.5f),
                        "首屏文字未继承居中对齐 " + first.lines);
                firstCenters = List.copyOf(first.centers);
                screen.mouseMoved(center, screen.height / 2.0);
                // 仅在测试目录追加观察点，保留用户实际使用的组件、文字、布局和绘制方法。
                Files.writeString(DIR.resolve("theme.css"), "\ntext { dashboard-check: on; }\n", java.nio.file.StandardOpenOption.APPEND);
            }
            case 2 -> {
                if (drawn.size() < 5) return false;
                check(drawn.containsKey("控制包选择") && drawn.keySet().stream().anyMatch(t -> t.contains("Esc")), "页面文字缺失");
                var box = drawn.get("控制包选择");
                check(box.w() > 0 && box.h() >= 18 && box.x() >= 0 && box.y() >= 0
                        && box.x() + box.w() <= game.screen.width && box.y() + box.h() <= game.screen.height, "标题越界");
                log.accept("DASHBOARD_OPEN texts=" + drawn.size() + " title=" + box);
                verifyText(game, "open");
                game.screen.resize(game, game.screen.width, game.screen.height);
                drawn.clear();
                String updated = original.replace("控制包选择", "测试热更新")
                        .replaceFirst("<text id=\"hint\"[^>]+/>", "<text id=\"hint\" "
                                + "style=\"padding: 4px 6px; margin-left: 12px;\" text=\"" + LONG_HINT + "\"/>");
                Files.writeString(DIR.resolve("main.html"), updated);
            }
            case 3 -> {
                if (!dirty.isDirty() || !drawn.containsKey("测试热更新")) return false;
                check(drawn.containsKey(LONG_HINT), "未热更新到长文本");
                verifyText(game, "reload");
                if (previewSeconds > 0) {
                    previewUntil = System.nanoTime() + previewSeconds * 1_000_000_000L;
                    log.accept("DASHBOARD_PREVIEW seconds=" + previewSeconds);
                }
                changed = DatabaseNetwork.client().read(MAIN, empty, dirty).toCompletableFuture();
            }
            case 4 -> {
                if (!changed.isDone()) return false;
                check(changed.join().getString("body").contains("测试热更新"), "文件读取未刷新");
                DatabaseNetwork.client().unwatchFile(MAIN, dirty);
                check(game.screen.keyPressed(GLFW.GLFW_KEY_H, 0, 0) && game.screen == null, "H 未关闭界面");
                log.accept("DASHBOARD_HOT_RELOAD resize=true html=true css=true closeH=true");
            }
            case 5 -> {
                cached = web.getNode(MAIN).orElseThrow();
                drawn.clear();
                KeyMapping.click(h);
            }
            case 6 -> {
                if (!(game.screen instanceof ControlPackScreen) || !drawn.containsKey("测试热更新")) return false;
                check(cached == web.getNode(MAIN).orElseThrow(), "重开没有复用后端预热结果");
                active = (ControlPackScreen) game.screen;
                verifyText(game, "reopen");
                flow = new DashboardFlowCheck(DIR.resolve("main.html"), log);
            }
            case 7 -> {
                if (!flow.tick(game)) return false;
                Files.writeString(DIR.resolve("redirected.html"), "<template><text text='REDIRECTED'/></template>");
                Files.writeString(DIR.resolve("new.json"), """
                        {"import":{"view":"redirected.html"},"layers":[{"key":"html","data":{"page":"view"}}]}
                        """);
                Files.writeString(DatabasePaths.root().resolve("build.json"), """
                        {"client_build":{"gui":{"selector":{"path":"CustomGuiSetting:new.json","params":{"version":2}}}}}
                        """);
                drawn.clear();
            }
            case 8 -> {
                check(game.screen == active, "入口切换更换了 Screen");
                var frame = new TextProbe(game);
                active.render(frame, 0, 0, 0);
                if (!frame.lines.contains("REDIRECTED") || web.getNode(MAIN).isPresent()) return false;
                log.accept("BUILD_REDIRECT live=true sameScreen=true previousGraphReleased=true");
                check(game.screen.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0) && game.screen == null, "Esc 未关闭界面");
                Files.writeString(DatabasePaths.root().resolve("build.json"), "{}");
            }
            case 9 -> {
                if (web.getNode(PREFIX + "redirected.html").isPresent() || web.getNode(PREFIX + "new.json").isPresent()) return false;
                log.accept("DASHBOARD_CLOSE reopen=true escape=true released=true");
                return true;
            }
        }
        wait = 0;
        step++;
        return false;
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
