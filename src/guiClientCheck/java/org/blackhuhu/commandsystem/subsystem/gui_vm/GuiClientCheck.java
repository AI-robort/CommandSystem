package org.blackhuhu.commandsystem.subsystem.gui_vm;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.TitleScreen;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.backend.Command;
import org.blackhuhu.commandsystem.api.gui_vm.*;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiInputFrame;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiInputRouter;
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

/** 仅在独立开发客户端的标题页叠加两份临时界面，不创建世界。 */
@EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
public final class GuiClientCheck {
    private static final String REPORT = System.getProperty("commandsystem.guiCheck");
    private static final String BASE = "probe.base", TOP = "probe.popup";
    private static final Map<Integer, View> views = new HashMap<>();
    private static GuiVM a, b;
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
            boolean active = true;
            int clicks, keys;

            Layer(String key) { this.key = key; }
            @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
                drawn.add(key);
                int x = data.getInt("x");
                if (this == base) graphics.fill(x, 8, x + 32, 24, 0xff172431);
                else graphics.fill(x + 2, 10, x + 4 + amount, 22, 0xff71d9a9);
            }
            @Override public boolean isMouseOver(double x, double y) { return true; }
            @Override public boolean onInput(GuiInputFrame frame, GuiInputRouter router) {
                return router.dispatch(List.of(), List.of(), input -> {
                    if (input.type() != GuiInputFrame.Type.PRESS) return false;
                    check(input == frame && input.gesture() == GuiInputFrame.Gesture.DEFAULT, "missing default frame");
                    if (input.mouseButton() >= 0) {
                        clicks++;
                        setActive(false);
                        return false;
                    }
                    keys++;
                    return true;
                });
            }
            @Override public void setActive(boolean value) { active = value; }
            @Override public boolean isActive() { return active; }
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
        if (ticks > 1200) fail(new AssertionError("client timeout, screen=" + Minecraft.getInstance().screen));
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
            if (!second.isDone() || !rejected.isDone()) return;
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

    private static void start() {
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
