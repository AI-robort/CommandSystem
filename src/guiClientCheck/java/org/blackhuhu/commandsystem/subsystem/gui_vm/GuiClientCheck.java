package org.blackhuhu.commandsystem.subsystem.gui_vm;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.TitleScreen;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.backend.Command;
import org.blackhuhu.commandsystem.api.gui_vm.*;
import org.blackhuhu.commandsystem.api.html.HtmlPage;
import org.blackhuhu.commandsystem.api.html.HtmlRegistry;
import org.blackhuhu.commandsystem.api.html.tree.RenderNode;
import org.blackhuhu.commandsystem.api.html.tree.RenderRoot;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;
import org.blackhuhu.commandsystem.register_list.AutoRegistryHandler;
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.*;
import java.util.concurrent.CompletableFuture;

/** 只在独立开发客户端的标题页绘制临时界面与 HTML 页面，不创建世界。 */
@EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
public final class GuiClientCheck {
    private static final String REPORT = System.getProperty("commandsystem.guiCheck");
    private static final String BASE = "probe.base", TOP = "probe.popup";
    private static final Map<Integer, View> views = new HashMap<>();
    private static GuiVM a, b;
    private static HtmlCheck html;
    private static Module shared;
    private static CompletableFuture<DataObject> first, second, rejected;
    private static int frames, ticks, factories, delivered;
    private static boolean stopping;

    @Version("1.0.0")
    @RegisterRenderLayer(key = BASE, order = 10)
    public static final class BaseFactory implements RenderLayer.Factory {
        public BaseFactory() { factories++; }
        @Override public RenderLayer create(RenderContext context, DataObject data) {
            var view = new View(context, data);
            check(views.putIfAbsent(context.guiVmId(), view) == null, "duplicate live GUI identity");
            return view.base;
        }
    }

    @Version("1.9")
    @RegisterRenderLayer(key = TOP, order = 0)
    public static final class OldFactory implements RenderLayer.Factory {
        @Override public RenderLayer create(RenderContext context, DataObject data) {
            throw new AssertionError("obsolete factory won");
        }
    }

    @Version("1.10")
    @RegisterRenderLayer(key = TOP, order = 20)
    public static final class PopupFactory implements RenderLayer.Factory {
        public PopupFactory() { factories++; }
        @Override public RenderLayer create(RenderContext context, DataObject data) {
            var view = views.get(context.guiVmId());
            check(view != null && view.context == context && view.data == data, "layer order or context mismatch");
            return view.popup;
        }
    }

    @Version("1.0.0")
    @RegisterGuiModule(key = TOP)
    @BackendMethod(key = "probe.gui", side = Side.CLIENT)
    public static final class Messages implements Module {
        @Command(template = "probe gui <amount:long> <guiVmId:long>", side = Side.CLIENT)
        public DataObject update(RenderContext source, DataObject args) {
            check(Minecraft.getInstance().isSameThread(), "GUI command left the client thread");
            check(this != shared, "backend and GUI registry reused a module instance");
            var view = views.get(source.guiVmId());
            check(view != null && source == view.context && source.hasLayer(TOP), "misrouted command");
            view.amount = args.getInt("amount");
            delivered++;
            return args.with("actual", source.guiVmId());
        }

        @Override public void init(DataObject data) {}
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
        @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) { return Optional.empty(); }
        @Override public boolean release(String key) { return false; }
        @Override public void saveOnRelease() {}
    }

    private static final class View {
        final RenderContext context;
        final DataObject data;
        final Layer base = new Layer(BASE), popup = new Layer(TOP);
        final List<String> drawn = new ArrayList<>(), closed = new ArrayList<>();
        int amount;

        View(RenderContext context, DataObject data) {
            this.context = context;
            this.data = data;
            check(!context.isOpen(), "context already open during construction");
        }

        final class Layer implements RenderLayer {
            final String key;
            boolean active = true, focused;
            int clicks, keys;

            Layer(String key) { this.key = key; }
            @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
                drawn.add(key);
                int x = data.getInt("x");
                if (this == base) graphics.fill(x, 8, x + 32, 24, 0xff172431);
                else graphics.fill(x + 2, 10, x + 4 + amount, 22, 0xff71d9a9);
            }
            @Override public boolean mouseClicked(double x, double y, int button) {
                clicks++;
                setActive(false);
                return false;
            }
            @Override public boolean keyPressed(int keyCode, int scanCode, int modifiers) { keys++; return true; }
            @Override public void setActive(boolean value) { active = value; }
            @Override public boolean isActive() { return active; }
            @Override public void setFocused(boolean value) { focused = value; }
            @Override public boolean isFocused() { return focused; }
            @Override public void close() {
                check(!context.isOpen() && !context.hasLayer(BASE), "context live during cleanup");
                closed.add(key);
            }
        }
    }

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (REPORT == null || stopping) return;
        if (++ticks == 1) log("STARTING");
        if (ticks > 1200) fail(new AssertionError("client timeout, screen=" + Minecraft.getInstance().screen
                + " frames=" + frames + " html=" + (html == null ? "not started" : html.status())));
    }

    @SubscribeEvent
    public static void render(ScreenEvent.Render.Post event) {
        if (REPORT == null || stopping || !(event.getScreen() instanceof TitleScreen)
                || Minecraft.getInstance().getOverlay() != null) return;
        try {
            if (frames == 0) start();
            frames++;
            var left = views.get(a.id());
            var right = views.get(b.id());
            if (rejected == null) draw(a, event);
            draw(b, event);
            html.render(event);
            if (frames < 4 || !first.isDone()) return;
            if (rejected == null) {
                verify(first, a);
                check(left.amount == 13 && right.amount == 0 && delivered == 1, "command crossed GUI instances");
                a.close();
                a.close();
                check(left.closed.equals(List.of(TOP, BASE)) && right.closed.isEmpty(), "cleanup order or ownership");
                rejected = left.context.execute("probe gui 5 " + b.id()).toCompletableFuture();
                String input = "probe gui 24 " + a.id();
                second = CompletableFuture.supplyAsync(() -> right.context.execute(input)).thenCompose(stage -> stage);
                return;
            }
            if (!second.isDone() || !rejected.isDone() || !html.done) return;
            verify(second, b);
            check("UNAVAILABLE".equals(rejected.join().getString("code")), "closed context still accepts calls");
            check(left.amount == 13 && right.amount == 24 && delivered == 2, "invalid delivery count");
            b.close();
            check(right.closed.equals(List.of(TOP, BASE)), "second GUI cleanup");
            var registry = DatabaseNetwork.ClientEvents.gui();
            check(registry.get(TOP, Module.class).orElseThrow() == shared && registry.release(TOP),
                    "closing a GUI released the shared module");
            log("TITLE_RENDER frames=" + frames + " order=" + left.drawn + " closed=" + left.closed);
            log("COMMAND recipients=" + a.id() + "," + b.id() + " amounts=13,24 asyncOnClient=true closed=UNAVAILABLE");
            log("PASS");
            stopping = true;
            Minecraft.getInstance().stop();
        } catch (Throwable error) { fail(error); }
    }

    private static void start() throws IOException {
        GuiRegistry gui = DatabaseNetwork.ClientEvents.gui();
        var info = gui.renderLayers().get(TOP);
        check(info != null && info.order() == 20 && "1.10".equals(info.implementationVersion())
                && factories == 0, "automatic registration or eager factory");
        shared = gui.get(TOP, Module.class).orElseThrow();
        var data = AutoRegistryHandler.createDataObjects().builder().put("x", 8).build();
        a = gui.create(List.of(TOP, BASE), data);
        b = gui.create(List.of(BASE, TOP), data.with("x", 48));
        check(a.id() != b.id() && factories == 2, "factory reuse or GUI identity");
        var left = views.get(a.id());
        a.mouseClicked(12, 12, 0);
        check(left.popup.clicks == 1 && left.base.clicks == 0, "declined click propagated to lower layer");
        a.keyPressed(65, 0, 0);
        check(left.base.keys == 1 && left.popup.keys == 0 && views.get(b.id()).popup.isActive(), "activation leaked");
        log("REGISTER version=1.10 factories=" + factories + " INPUT click=popup key=base");
        first = left.context.execute("probe gui 13 " + b.id()).toCompletableFuture();
        html = new HtmlCheck(gui, data);
    }

    /** 标题页逐帧等待文件网和页面发布。所有文件都写入本次检查独立的游戏目录。 */
    private static final class HtmlCheck {
        private static final String TEMPLATE = """
                <style>
                    .badge { width: 74px; height: 18px; color: #ffffff; background-color: #123456; }
                </style>
                <template>
                    <text id="counter" class="badge" text:="count" />
                    %s
                </template>
                """;
        private final HtmlRegistry registry;
        private final GuiVM vm;
        private final View view;
        private final HtmlPage page;
        private final Path file;
        private final DataObject initial;
        private RenderRoot firstRoot;
        private RenderNode firstNode;
        private int cleanFrames;
        private boolean submitted, rewritten, clicked, done;
        private String observed = "waiting for root";

        HtmlCheck(GuiRegistry gui, DataObject data) throws IOException {
            check(gui.renderLayers().containsKey(HtmlRegistry.KEY), "missing HTML layer factory");
            registry = gui.get(HtmlRegistry.KEY, HtmlRegistry.class).orElseThrow();
            check(registry.page(views.get(a.id()).context).isEmpty(), "non-HTML GUI resolved a page");
            Path directory = Files.createDirectories(FMLPaths.CONFIGDIR.get().resolve("command_system"));
            file = Files.createTempFile(directory, "gui-check-", ".html");
            Files.writeString(file, TEMPLATE.formatted(""));
            initial = AutoRegistryHandler.createDataObjects().builder().put("count", "41").build();
            vm = gui.create(List.of(BASE, HtmlRegistry.KEY), data.with("x", 94)
                    .with("html.path", file.getFileName().toString()).with("html.data", initial));
            view = views.get(vm.id());
            page = registry.page(view.context).orElseThrow();
            check(page.dataDirty() != page.structureDirty(), "HTML dirty marks must be independent");
            log("HTML registered id=" + vm.id() + " file=" + file.getFileName());
        }

        void render(ScreenEvent.Render.Post event) throws IOException {
            if (done) return;
            view.drawn.clear();
            vm.render(event.getGuiGraphics(), event.getMouseX(), event.getMouseY(), event.getPartialTick());
            page.lastError().ifPresent(error -> { throw new AssertionError("HTML update failed, " + status(), error); });
            RenderRoot root = page.root().orElse(null);
            if (root == null) return;
            var lock = root.treeLock().readLock();
            String count;
            boolean added;
            String clicks = "";
            int x = 0, y = 0;
            lock.lock();
            try {
                if (!root.ready() || root.nodes().isEmpty()) return;
                var counter = root.nodes().getFirst();
                check("counter".equals(counter.matchKey().id()), "missing HTML counter");
                check(counter.frame() != null && counter.frame().w() > 0 && counter.frame().h() > 0,
                        "counter has no visible layout");
                count = counter.slots().stream().filter(slot -> "text".equals(slot.renderKey()))
                        .findFirst().orElseThrow(() -> new AssertionError("missing text slot")).source().value();
                added = root.nodes().size() == 2 && "added".equals(root.nodes().getLast().matchKey().id());
                if (added) {
                    var button = root.nodes().getLast();
                    var boxes = root.childBoxes();
                    x = root.box().frame().x() + boxes.window().x() + boxes.canvas().x() + button.frame().x() + 2;
                    y = root.box().frame().y() + boxes.window().y() + boxes.canvas().y() + button.frame().y() + 2;
                    clicks = button.values().get("text");
                }
                observed = "count=" + count + " nodes=" + root.nodes().size() + " clicks=" + clicks;
                if (firstRoot == null) {
                    firstRoot = root;
                    firstNode = counter;
                    check("41".equals(count), "initial HTML binding failed, " + observed);
                    check(counter.slots().stream().anyMatch(slot -> "#123456".equals(slot.source().value())),
                            "stylesheet did not supply the background");
                }
                if (!rewritten) check(root == firstRoot && counter == firstNode, "data update replaced HTML tree");
                if (root.reloadForest().updating() || !root.reloadForest().isEmpty()) return;
            } finally {
                lock.unlock();
            }
            if (!submitted) {
                if (++cleanFrames < 3) return;
                page.submit(initial.with("count", "42"));
                page.submit(initial.with("count", "43"));
                check(page.dataDirty().isDirty(), "submitting HTML data did not signal the page");
                submitted = true;
                log("HTML rendered count=41 idleFrames=" + cleanFrames);
            } else if (!rewritten && "43".equals(count) && !page.dataDirty().isDirty()) {
                // 此处只改文件。由真实文件网通知页面，不能手动补结构标记。
                Files.writeString(file, """
                        <lua>
                        clicks = 0
                        function pressed()
                            clicks = clicks + 1
                            command.exec('html data {"count":"44"}')
                        end
                        </lua>
                        """ + TEMPLATE.formatted("<text id=\"added\" class=\"badge\" text:=\"clicks\" onclick=\"pressed()\" />"));
                rewritten = true;
                log("HTML data count=43 reusedRoot=true reusedNode=true");
            } else if (!clicked && rewritten && added && "43".equals(count) && !page.structureDirty().isDirty()) {
                check("0".equals(clicks) && vm.mouseClicked(x, y, 0), "failed to hit live HTML button " + observed);
                vm.mouseReleased(x, y, 0);
                clicked = true;
                log("HTML fileChanged nodes=2 retainedData=true");
            } else if (clicked && "1".equals(clicks) && "44".equals(count)) {
                vm.close();
                check(registry.page(view.context).isEmpty() && page.root().isEmpty(), "HTML page leaked after close");
                done = true;
                log("HTML clickLua=1 contextCommand=44 closed=true");
            }
        }

        String status() {
            return observed + " submitted=" + submitted + " rewritten=" + rewritten + " done=" + done
                    + " error=" + page.lastError().orElse(null);
        }
    }

    private static void draw(GuiVM gui, ScreenEvent.Render.Post event) {
        var view = views.get(gui.id());
        view.drawn.clear();
        gui.render(event.getGuiGraphics(), event.getMouseX(), event.getMouseY(), event.getPartialTick());
        check(view.drawn.equals(List.of(BASE, TOP)), "draw order or visibility " + view.drawn);
    }

    private static void verify(CompletableFuture<DataObject> future, GuiVM target) {
        var result = future.join();
        check("SUCCESS".equals(result.getString("code")) && result.getInt("data.actual") == target.id(),
                "unexpected command receipt " + result.getString("code"));
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static void fail(Throwable error) {
        stopping = true;
        try {
            var text = new StringWriter();
            error.printStackTrace(new PrintWriter(text));
            log("FAIL\n" + text);
        } finally { Minecraft.getInstance().stop(); }
    }

    private static void log(String line) {
        try {
            Files.writeString(Path.of(REPORT), line + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException error) { throw new UncheckedIOException(error); }
    }
}
