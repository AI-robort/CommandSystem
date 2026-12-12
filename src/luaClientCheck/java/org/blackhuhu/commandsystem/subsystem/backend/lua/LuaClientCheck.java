package org.blackhuhu.commandsystem.subsystem.backend.lua;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.*;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.AutoRegistry;
import org.blackhuhu.commandsystem.api.backend.lua.LuaCallable;
import org.blackhuhu.commandsystem.api.backend.lua.LuaFunctionRegistry;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaCodeLibrary;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaRef;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;
import org.blackhuhu.commandsystem.register_list.AutoRegistryHandler;
import org.blackhuhu.commandsystem.subsystem.database.lua_code_library.LuaCodeLibraryImpl;
import org.blackhuhu.commandsystem.util.Side;
import org.squiddev.cobalt.LuaThread;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** 只由 runLuaClientCheck 装载。使用游戏已装配的两端核心，绝不在测试中手动驱动执行器。 */
@EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
public final class LuaClientCheck {
    private static final String REPORT = System.getProperty("commandsystem.luaCheck");
    private static final AtomicInteger CLIENT = new AtomicInteger(), SERVER = new AtomicInteger();
    private static boolean opened, stopping;
    private static CompletableFuture<Void> checks;

    @SubscribeEvent
    public static void serverTick(ServerTickEvent.Post event) {
        SERVER.incrementAndGet();
    }

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (REPORT == null || stopping) return;
        Minecraft game = Minecraft.getInstance();
        try {
            if (CLIENT.incrementAndGet() > 2400) throw new AssertionError("Client check timed out at " + game.screen);
            if (!opened && game.screen instanceof TitleScreen && game.getOverlay() == null) {
                opened = true;
                log("STARTING");
                game.createWorldOpenFlows().createFreshLevel("lua_check", new LevelSettings("Lua check", GameType.CREATIVE,
                        false, Difficulty.PEACEFUL, true, new GameRules(), WorldDataConfiguration.DEFAULT),
                        new WorldOptions(734L, false, false), registries -> registries.registryOrThrow(Registries.WORLD_PRESET)
                                .getHolderOrThrow(WorldPresets.FLAT).value().createWorldDimensions(), game.screen);
                return;
            }
            if (checks == null) {
                var server = game.getSingleplayerServer();
                if (!opened || game.level == null || game.player == null || server == null || game.screen != null) return;
                check(AutoRegistry.isReady(), "FML automatic registration incomplete");
                log("IN_WORLD clientTick=" + CLIENT + " serverTick=" + SERVER);
                log("CORE " + LuaKernelImpl.class.getResource("LuaKernelImpl.class"));
                log("COBALT " + LuaThread.class.getResource("LuaThread.class"));
                var client = library(DatabaseNetwork.client());
                UUID player = game.player.getUUID();
                checks = server.submit(() -> {
                    var db = DatabaseNetwork.server(server);
                    UUID account = UUID.randomUUID();
                    db.putAccount(account, AutoRegistryHandler.createDataObjects().builder()
                            .put(ServerDatabaseRegistry.ACCOUNT_ID, account)
                            .put(ServerDatabaseRegistry.PLAYER_ID, player).build());
                    var library = library(db.storageByAccount(account).orElseThrow());
                    check(library == library(db.storageByPlayer(player).orElseThrow()), "account mapping mismatch");
                    return library;
                }).thenAcceptAsync(remote -> {
                    check(client.kernel() != remote.kernel(), "logical sides share a kernel");
                    new Probe(client, Side.CLIENT, CLIENT).run();
                    new Probe(remote, Side.SERVER, SERVER).run();
                }).orTimeout(60, TimeUnit.SECONDS);
                return;
            }
            if (!checks.isDone()) return;
            checks.join();
            stopping = true;
            // 与暂停菜单的退出顺序一致，先通知集成服务端断开，再等待世界保存。
            game.level.disconnect();
            game.disconnect();
            check(game.getSingleplayerServer() == null, "integrated server did not stop");
            log("DISCONNECTED clientTick=" + CLIENT + " serverTick=" + SERVER);
            log("PASS");
        } catch (Throwable error) {
            stopping = true;
            var output = new StringWriter();
            error.printStackTrace(new PrintWriter(output));
            log("FAIL\n" + output);
        } finally {
            if (stopping) game.stop();
        }
    }

    private static LuaCodeLibraryImpl library(DatabaseRegistry db) {
        return (LuaCodeLibraryImpl) db.get(LuaCodeLibrary.KEY, LuaCodeLibrary.class).orElseThrow();
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static synchronized void log(String text) {
        try {
            Files.writeString(Path.of(REPORT), text + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException failure) { throw new UncheckedIOException(failure); }
    }

    private static final class Probe {
        private final LuaCodeLibraryImpl library;
        private final LuaKernelImpl kernel;
        private final AtomicInteger ticks;
        private final Side side;
        private final CyclicBarrier overlap = new CyclicBarrier(2);
        private final Set<Thread> workers = ConcurrentHashMap.newKeySet();
        private final Set<Thread> serial = ConcurrentHashMap.newKeySet();
        private final Map<LuaRef, LuaThread> coroutines = new ConcurrentHashMap<>();
        private final Map<LuaRef, Integer> arrived = new ConcurrentHashMap<>();
        private final Map<LuaRef, Integer> slept = new ConcurrentHashMap<>();
        private final AtomicInteger returned = new AtomicInteger(), reads = new AtomicInteger();

        Probe(LuaCodeLibraryImpl library, Side side, AtomicInteger ticks) {
            this.library = library;
            this.kernel = (LuaKernelImpl) library.kernel();
            this.side = side;
            this.ticks = ticks;
        }

        void run() {
            var state = kernel.state;
            log(side + " VM=" + System.identityHashCode(state) + " module=" + state.getClass().getModule()
                    + " loader=" + state.getClass().getClassLoader() + " LuaStateMixin=" + ((Object) state instanceof LuaThreadAccess));
            check((Object) state instanceof LuaThreadAccess && kernel.side() == side, "missing LuaStateMixin or wrong side");
            check(kernel.functions().byPrefix("flow").contains("sleep")
                    && kernel.functions().byPrefix("command").contains("exec"), "automatic Lua hosts missing");
            for (String name : List.of("arrive", "resume", "worker", "serial")) {
                LuaFunctionRegistry.Handler observer = (context, arguments) -> {
                    observe(context, name);
                    return CompletableFuture.completedFuture(List.of());
                };
                kernel.functions().register("probe", name, side, LuaCallable.RunThread.LUA,
                        name.equals("serial") ? LuaFunctionRegistryImpl.serialSafe(observer) : observer);
            }
            try (var first = library.instantiate("probe.lua"); var second = library.instantiate("probe.lua")) {
                check(first.rootInstance() == second.rootInstance(), "two code templates");
                var one = first.call("meet");
                var two = second.call("meet");
                await(one);
                await(two);
                check(workers.size() == 2 && coroutines.size() == 2 && coroutines.get(first) != coroutines.get(second),
                        "same worker or coroutine used by two frames");
                check(slept.size() == 2 && Collections.min(slept.values()) >= 5, "sleep did not span five real ticks");
                log(side + " PARALLEL workers=" + workers.stream().map(Thread::getName).sorted().toList()
                        + " coroutines=" + coroutines.values().stream().map(System::identityHashCode).toList()
                        + " resumedAfterTicks=" + slept.values());
                List<LuaRef.Frame> pending = new ArrayList<>();
                for (int i = 0; i < 64; ++i) {
                    pending.add(first.call("add"));
                    pending.add(second.call("add"));
                }
                for (var frame : pending) await(frame);
                await(first.call("verify"));
                await(second.call("verify"));
                check(serial.size() == 1 && Collections.disjoint(serial, workers) && returned.get() == 128 && reads.get() == 2,
                        "shared access did not migrate and return");
                check(library.pendingCalls().isEmpty(), "incomplete cleanup");
                log(side + " SERIAL thread=" + serial.iterator().next().getName()
                        + " shared=128 private=[65,65] rejoined=" + returned + " pending=0");
            } catch (Exception e) { throw new CompletionException(e); }
            finally {
                for (String method : kernel.functions().byPrefix("probe")) kernel.functions().unregister("probe", method);
            }
        }

        private void observe(LuaFunctionRegistry.Context context, String name) {
            LuaRef ref = context.ref().orElseThrow();
            var active = LuaSlice.active(kernel.state);
            check(context.source() == side && active != null && active.current == kernel.state.getCurrentThread(),
                    "unexpected Cobalt thread");
            check(kernel.executor().currentNode().orElseThrow().ownerRef() == ref
                    && kernel.executor().currentFrame().orElseThrow().invocation().callId().equals(context.callId()),
                    "cross-frame context");
            switch (name) {
                case "arrive" -> {
                    workers.add(Thread.currentThread());
                    check(coroutines.putIfAbsent(ref, active.current) == null, "duplicate entry");
                    // 测试专用。两个工作线程必须同时进入该端同一 VM，串行执行无法通过屏障。
                    try { overlap.await(8, TimeUnit.SECONDS); }
                    catch (Exception failure) { throw new AssertionError("no parallelism", failure); }
                    check(kernel.state.getCurrentThread() == coroutines.get(ref), "currentThread overwritten by peer");
                    arrived.put(ref, ticks.get());
                }
                case "resume" -> {
                    check(coroutines.get(ref) == active.current, "resumed another coroutine");
                    slept.put(ref, ticks.get() - arrived.get(ref));
                }
                case "worker" -> {
                    check(Thread.currentThread().getName().contains("-worker-"), "did not rejoin the worker pool");
                    returned.incrementAndGet();
                }
                case "serial" -> {
                    check(Thread.currentThread().getName().contains("-serial-"), "missing AccessMixin");
                    serial.add(Thread.currentThread());
                    reads.incrementAndGet();
                }
                default -> throw new AssertionError(name);
            }
        }

        private static void await(LuaRef.Frame frame) throws Exception {
            frame.results().toCompletableFuture().get(15, TimeUnit.SECONDS);
        }
    }
}
