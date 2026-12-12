package org.blackhuhu.commandsystem.subsystem.database;

import net.minecraft.client.gui.GuiGraphics;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemData;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemDataRegistry;
import org.blackhuhu.commandsystem.api.database.command_system.RegisterCommandSystemData;
import org.blackhuhu.commandsystem.api.database.file_web.FileWeb;
import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.gui_vm.RegisterRenderLayer;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.gui_vm.RenderLayer;
import org.blackhuhu.commandsystem.api.html.HtmlPage;
import org.blackhuhu.commandsystem.api.html.HtmlRegistry;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;
import org.blackhuhu.commandsystem.register_list.AutoRegistryHandler;
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** 在真实游戏帧里接管已准备的页面，点击后由 HTML 内的 Lua 异步读取当前包。 */
final class CommandSystemClientProbe implements AutoCloseable {
    private static final String PAGE = "pack://ui/view.html";
    private static final String CAPTURE = "test.capture";
    private static RenderContext context;
    private final FileWeb web;
    private final GuiVM vm;
    private final HtmlPage page;
    private boolean clicked, received;
    private Throwable error;

    @Version("1")
    @RegisterCommandSystemData(key = "test.sources", side = Side.CLIENT)
    public static final class Sources implements CommandSystemDataRegistry.Registration {
        @Override public void register(CommandSystemDataRegistry registry) {
            registry.registerFile("test.theme", "theme.json");
            registry.registerCache("test.sample", CacheProbe.KEY);
        }
    }

    @Version("1")
    @RegisterRenderLayer(key = CAPTURE, order = 0)
    public static final class Capture implements RenderLayer.Factory {
        @Override public RenderLayer create(RenderContext current, DataObject data) {
            context = current;
            return new RenderLayer() {
                @Override public boolean isActive() { return false; }
                @Override public void setActive(boolean active) {}
                @Override public boolean isFocused() { return false; }
                @Override public void setFocused(boolean focused) {}
                @Override public void render(GuiGraphics g, int x, int y, float tick) {}
                @Override public void close() { context = null; }
            };
        }
    }

    static void setup(Path root) throws IOException {
        Files.writeString(root.resolve("theme.json"), "{\"title\":\"demo\"}");
        var ui = Files.createDirectories(root.resolve("custom/observer/ui"));
        Files.writeString(ui.resolve("view.css"), ".label {width: 100px; height: 20px; color: white; bg: #123456}");
        Files.writeString(ui.resolve("view.html"), """
                <import>view.css</import>
                <lua>
                label = 'waiting'
                function pressed()
                    local pack = command.read('manifest')
                    label = pack.name
                end
                </lua>
                <template><text class="label" text:="label" onclick="pressed()"/></template>
                """);
    }

    static CompletableFuture<DataObject> prepare() {
        var db = DatabaseNetwork.client();
        var request = AutoRegistryHandler.createDataObjects().builder().put("key", "test.theme").build();
        return db.read(CommandSystemData.READ, request).thenCompose(theme -> {
            check(theme.getString("title").equals("demo"), "file query");
            return db.read(CommandSystemData.READ, request.with("key", "test.sample"));
        }).thenCompose(cache -> {
            check(cache.getString("label").equals("published"), "cache fields");
            return db.read(CommandSystemData.PREPARE, request.with("key", PAGE));
        }).toCompletableFuture();
    }

    CommandSystemClientProbe(DataObject receipt) {
        check(receipt.getBoolean("success") && receipt.values().size() == 1, "invalid preparation receipt");
        web = DatabaseNetwork.client().get(FileWeb.KEY, FileWeb.class).orElseThrow();
        var root = web.getNode(PAGE).orElseThrow();
        var gui = DatabaseNetwork.ClientEvents.gui();
        vm = gui.create(List.of(CAPTURE, HtmlRegistry.KEY), receipt.with("html.path", PAGE));
        page = gui.get(HtmlRegistry.KEY, HtmlRegistry.class).orElseThrow().page(context).orElseThrow();
        check(web.getNode(PAGE).orElseThrow() == root, "GUI did not reuse prepared root");
    }

    void draw(GuiGraphics graphics) {
        if (error != null || received) return;
        try {
            vm.render(graphics, 0, 0, 0);
            page.lastError().ifPresent(e -> { throw new AssertionError("HTML frame", e); });
            var tree = page.root().orElseThrow();
            int x, y;
            var lock = tree.treeLock().readLock();
            lock.lock();
            try {
                var button = tree.nodes().getFirst();
                String label = button.values().get("text");
                if (clicked) {
                    received = "viewer".equals(label);
                    return;
                }
                check("waiting".equals(label), "initial Lua value");
                var boxes = tree.childBoxes();
                x = tree.box().frame().x() + boxes.window().x() + boxes.canvas().x() + button.frame().x() + 2;
                y = tree.box().frame().y() + boxes.window().y() + boxes.canvas().y() + button.frame().y() + 2;
            } finally {
                lock.unlock();
            }
            check(vm.mouseClicked(x, y, 0), "prepared HTML event missed");
            vm.mouseReleased(x, y, 0);
            clicked = true;
        } catch (Throwable failure) {
            error = failure;
        }
    }

    boolean done() {
        if (error != null) throw new AssertionError("prepared page failed", error);
        return received;
    }

    @Override public void close() {
        vm.close();
        check(page.root().isEmpty() && web.getNode(PAGE).isEmpty(), "prepared root was not released");
    }

    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }
}
