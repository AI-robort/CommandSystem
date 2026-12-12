package org.blackhuhu.commandsystem.subsystem.backend.lua;

import net.minecraft.server.dedicated.DedicatedServer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.backend.lua.LuaCallable;
import org.blackhuhu.commandsystem.api.backend.lua.LuaExecutor.State;
import org.blackhuhu.commandsystem.api.backend.lua.LuaFunctionRegistry;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaCodeLibrary;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaRef;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;
import org.blackhuhu.commandsystem.register_list.AutoRegistryHandler;
import org.blackhuhu.commandsystem.subsystem.database.lua_code_library.LuaCodeLibraryImpl;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.data_object.DataObjectCodecImpl;
import org.squiddev.cobalt.LuaThread;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** 仅随 runLuaServerCheck 装载。运行在真实独立服，账号通过服务端注册表创建。 */
@EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.DEDICATED_SERVER)
public final class LuaServerCheck {
    private static final String REPORT = System.getProperty("commandsystem.luaServerCheck");
    private static final boolean RELOAD = Boolean.getBoolean("commandsystem.luaReload");
    private static final boolean FULL = Boolean.getBoolean("commandsystem.luaFullLoad");
    private static final boolean BURST = Boolean.getBoolean("commandsystem.luaBurst");
    private static final int ACCOUNTS = BURST ? 100 : FULL ? 128 : 64;
    private static final int LANES = 2, DEPTH = BURST ? 50 : FULL ? 4 : 6, WAVES = BURST ? 1 : 32;
    private static final int HEADS = ACCOUNTS * LANES, BATCH = HEADS * DEPTH;
    private static final AtomicInteger TICKS = new AtomicInteger();
    private static CompletableFuture<Void> run;
    private static boolean passed;

    @SubscribeEvent
    public static void start(ServerStartedEvent event) {
        if (REPORT == null) return;
        try {
            check(event.getServer() instanceof DedicatedServer && event.getServer().isDedicatedServer(), "wrong server");
            log("STARTING " + event.getServer().getClass().getName());
            var probe = new LuaServerCheck();
            probe.prepare(DatabaseNetwork.server(event.getServer()));
            // 只在协调线程等待结果，服务端线程照常推进游戏，执行器由生产事件驱动。
            run = CompletableFuture.runAsync(probe::stress).orTimeout(180, TimeUnit.SECONDS);
        } catch (Throwable error) {
            run = CompletableFuture.failedFuture(error);
        }
    }

    @SubscribeEvent
    public static void tick(ServerTickEvent.Post event) {
        TICKS.incrementAndGet();
        if (run == null || !run.isDone()) return;
        try {
            run.join();
            passed = true;
        } catch (Throwable error) {
            var trace = new StringWriter();
            error.printStackTrace(new PrintWriter(trace));
            log("FAIL\n" + trace);
        } finally {
            run = null;
            event.getServer().halt(false);
        }
    }

    @SubscribeEvent
    public static void stop(ServerStoppedEvent event) {
        if (passed) log("STOPPED ticks=" + TICKS + "\nPASS");
    }

    private static void log(String line) {
        try {
            Files.writeString(Path.of(REPORT), line + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private record Account(UUID id, UUID player, LuaCodeLibraryImpl library, List<LuaRef> refs) {}
    private record Visit(int nonce, LuaThread coroutine, int tick) {}
    private record Work(int owner, int lane, int seq, LuaRef.Frame frame) {}
    private record Gate(CountDownLatch arrived, CompletableFuture<Void> release) {}

    private final DataObjectCodecImpl objects = AutoRegistryHandler.createDataObjects();
    private final List<Account> accounts = new ArrayList<>();
    private final Set<String> workers = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Visit> active = new ConcurrentHashMap<>();
    private final Set<UUID> entered = ConcurrentHashMap.newKeySet();
    private final Map<Integer, UUID> completed = new ConcurrentHashMap<>();
    private final Set<UUID> calls = new HashSet<>();
    private final Set<UUID> verified = new HashSet<>();
    private final Set<Thread> executing = ConcurrentHashMap.newKeySet();
    private final AtomicInteger peak = new AtomicInteger();
    private volatile Gate gate;
    private LuaKernelImpl kernel;

    private LuaCodeLibraryImpl library(DatabaseRegistry db) {
        return (LuaCodeLibraryImpl) db.get(LuaCodeLibrary.KEY, LuaCodeLibrary.class).orElseThrow();
    }

    private void prepare(ServerDatabaseRegistry db) throws IOException {
        var pages = Collections.newSetFromMap(new IdentityHashMap<>());
        var libraries = Collections.newSetFromMap(new IdentityHashMap<>());
        Path keys = Path.of(REPORT).resolveSibling("ref-keys.txt");
        var expectedKeys = RELOAD ? Files.readAllLines(keys).stream().map(UUID::fromString).toList() : List.<UUID>of();
        LuaCodeLibrary.Snapshot seed = null;
        for (int i = 0; i < ACCOUNTS; ++i) {
            // 账号和玩家使用不同的 UUID，重启仅按原键查找，不能补建账号或 Ref。
            UUID id = new UUID(1, i + 1), player = new UUID(2, i + 1);
            if (!RELOAD) db.putAccount(id, objects.builder().put(ServerDatabaseRegistry.ACCOUNT_ID, id)
                    .put(ServerDatabaseRegistry.PLAYER_ID, player).build());
            var lib = library(db.storageByAccount(id).orElseThrow());
            check(libraries.add(lib) && lib == library(db.storageByPlayer(player).orElseThrow()), "account mapping " + id);
            List<LuaRef> refs = new ArrayList<>();
            if (i == 0) {
                kernel = (LuaKernelImpl) lib.kernel();
                check(kernel.side() == Side.SERVER && (Object) kernel.state instanceof LuaThreadAccess, "missing Mixin");
                kernel.functions().register("stress", "enter", Side.SERVER, LuaCallable.RunThread.LUA,
                        (ctx, args) -> observe(ctx, args, true));
                kernel.functions().register("stress", "resumed", Side.SERVER, LuaCallable.RunThread.LUA,
                        (ctx, args) -> observe(ctx, args, false));
            }
            if (RELOAD) {
                check(expectedKeys.size() == LANES && lib.pendingCalls().isEmpty(), "unexpected saved calls");
                for (UUID key : expectedKeys) refs.add(lib.ref(key).orElseThrow());
            } else if (i == 0) {
                for (int lane = 0; lane < LANES; ++lane) refs.add(lib.instantiate("stress.lua"));
                seed = lib.snapshot();
                Files.write(keys, refs.stream().map(r -> r.refKey().toString()).toList());
            } else {
                // 复用空白快照，强制所有账号使用相同的两把 Ref 键。
                lib.restore(seed);
                for (var ref : accounts.getFirst().refs) refs.add(lib.ref(ref.refKey()).orElseThrow());
            }
            check(lib.kernel() == kernel && pages.add(refs.getFirst().rootInstance()), "wrong VM or shared page " + id);
            for (var ref : refs) check(ref.rootInstance() == refs.getFirst().rootInstance(), "page split " + id);
            accounts.add(new Account(id, player, lib, refs));
        }
        log("COBALT " + LuaThread.class.getResource("LuaThread.class"));
        long keysInUse = accounts.stream().flatMap(a -> a.refs.stream()).map(LuaRef::refKey).distinct().count();
        check(keysInUse == LANES, "accounts did not share the same test Ref keys");
        log("READY accounts=" + accounts.size() + " libraries=" + libraries.size() + " pages=" + pages.size()
                + " refs=" + HEADS + " distinctRefKeys=" + keysInUse + " kernels=1 VM="
                + System.identityHashCode(kernel.state) + " LuaStateMixin=true");
    }

    private int number(DataValue value) {
        return Math.toIntExact(objects.registry().toJava(value, Number.class).longValue());
    }

    private DataValue value(int n) { return objects.registry().fromJava((long) n); }

    private CompletionStage<List<DataValue>> observe(LuaFunctionRegistry.Context ctx, List<DataValue> args, boolean enter) {
        Thread thread = Thread.currentThread();
        executing.add(thread);
        try {
            peak.accumulateAndGet(executing.size(), Math::max);
            workers.add(thread.getName());
            int owner = number(args.get(0)), lane = number(args.get(1)), seq = number(args.get(2)), nonce = number(args.get(3));
            var account = accounts.get(owner - 1);
            var ref = account.refs.get(lane - 1);
            var profile = ((ServerDatabaseRegistry) ctx.database()).account();
            var slice = LuaSlice.active(kernel.state);
            check(nonce == nonce(owner, lane, seq) && ctx.source() == Side.SERVER
                    && account.id.equals(profile.get(ServerDatabaseRegistry.ACCOUNT_ID, UUID.class))
                    && account.player.equals(profile.get(ServerDatabaseRegistry.PLAYER_ID, UUID.class))
                    && ctx.ref().orElseThrow() == ref && kernel.executor().currentNode().orElseThrow().ownerRef() == ref
                    && kernel.executor().currentFrame().orElseThrow().invocation().callId().equals(ctx.callId())
                    && slice != null && slice.current == kernel.state.getCurrentThread(), "context mismatch " + nonce);
            if (enter) {
                check(entered.add(ctx.callId()), "duplicate entry " + ctx.callId() + " nonce=" + nonce);
                active.put(ctx.callId(), new Visit(nonce, slice.current, TICKS.get()));
                var reply = List.of(args.get(3));
                if ((seq - 1) % DEPTH == 0) {
                    Gate current = gate;
                    current.arrived.countDown();
                    return current.release.thenApply(ignored -> reply);
                }
                return CompletableFuture.completedFuture(reply);
            }
            var before = active.remove(ctx.callId());
            check(before != null && before.nonce == nonce && before.coroutine == slice.current
                    && TICKS.get() > before.tick && completed.putIfAbsent(nonce, ctx.callId()) == null,
                    "resume mismatch " + nonce);
            return CompletableFuture.completedFuture(List.of());
        } finally {
            executing.remove(thread);
        }
    }

    private static int nonce(int owner, int lane, int seq) { return (owner * 10 + lane) * 1000 + seq; }

    private List<DataValue> await(LuaRef.Frame frame) throws Exception {
        return frame.results().toCompletableFuture().get(15, TimeUnit.SECONDS);
    }

    private void stress() {
        long start = System.nanoTime();
        try {
            if (RELOAD) {
                verify();
                log("RELOADED accounts=" + ACCOUNTS + " restoredRefs=" + HEADS + " privateCount=" + DEPTH * WAVES
                        + " pageLocalsReset=true pending=0");
                return;
            }
            for (int wave = 0; wave < WAVES; ++wave) {
                batch(wave);
                if (wave == 0 || (wave + 1) % 4 == 0)
                    log("WAVE " + (wave + 1) + "/" + WAVES + " calls=" + calls.size() + " ticks=" + TICKS
                            + " queuedAndRunning=" + BATCH + " overlappingRefs=" + HEADS + " pendingAfter=0");
            }
            check(calls.size() == BATCH * WAVES && calls.equals(entered) && calls.equals(verified)
                    && completed.size() == calls.size(), "submitted, entered, resumed or verified call IDs differ");
            check(peak.get() >= 2, "no parallelism");
            verify();
            log("VERIFIED calls=" + calls.size() + " uniqueEntries=" + entered.size()
                    + " uniqueResumes=" + completed.size() + " matchedResults=" + verified.size()
                    + " contextChecks=" + (entered.size() + completed.size()) + " peakHosts=" + peak
                    + " workers=" + new TreeSet<>(workers) + " millis=" + (System.nanoTime() - start) / 1_000_000);
            log("ISOLATION pageCountPerAccount=" + LANES * DEPTH * WAVES + " refCountPerRef=" + DEPTH * WAVES
                    + " checkedSnapshots=" + HEADS + " pending=0");
        } catch (Exception failure) {
            throw new CompletionException(failure);
        } finally {
            if (gate != null) gate.release.complete(null);
            kernel.functions().unregister("stress", "enter");
            kernel.functions().unregister("stress", "resumed");
        }
    }

    private void batch(int wave) throws Exception {
        gate = new Gate(new CountDownLatch(HEADS), new CompletableFuture<>());
        var jobs = new ArrayList<Work>(BATCH);
        for (int depth = 1; depth <= DEPTH; ++depth) {
            int seq = wave * DEPTH + depth;
            for (int owner = 1; owner <= ACCOUNTS; ++owner) {
                var account = accounts.get(owner - 1);
                for (int lane = 1; lane <= LANES; ++lane) {
                    var ref = account.refs.get(lane - 1);
                    LuaRef.Frame frame;
                    try {
                        frame = ref.call("work", value(owner), value(lane), value(seq));
                    } catch (RuntimeException failure) {
                        throw new AssertionError("rejected after " + jobs.size() + " submissions, owner=" + owner
                                + " lane=" + lane + " seq=" + seq, failure);
                    }
                    var id = frame.invocation().callId();
                    check(calls.add(id), "duplicate callId " + id);
                    jobs.add(new Work(owner, lane, seq, frame));
                }
            }
        }
        if (!gate.arrived.await(10, TimeUnit.SECONDS)) {
            for (var job : jobs) if (job.frame.results().toCompletableFuture().isDone()) await(job.frame);
            throw new AssertionError("missing queue heads " + gate.arrived.getCount());
        }
        check(active.size() == HEADS, "missing simultaneous requests");
        if (BURST) verifyBacklog(jobs);
        for (int i = 0; i < accounts.size(); i++) {
            var account = accounts.get(i);
            var pending = account.library.pendingCalls();
            check(pending.size() == LANES * DEPTH, "wrong queue depth " + account.id);
            for (var request : pending) check(number(request.arguments().getFirst()) == i + 1,
                    "pending call leaked " + account.id);
        }
        gate.release.complete(null);
        var seen = new boolean[ACCOUNTS][LANES * DEPTH];
        for (var job : jobs) {
            int key = nonce(job.owner, job.lane, job.seq);
            var id = job.frame.invocation().callId();
            List<DataValue> result;
            try {
                result = await(job.frame);
            } catch (Exception failure) {
                throw new AssertionError("call failed " + id + " owner=" + job.owner + " lane=" + job.lane
                        + " seq=" + job.seq + " state=" + kernel.executor().state(job.frame), failure);
            }
            check(kernel.executor().state(job.frame) == State.DONE && result.size() == 5, "bad completion " + id);
            int serial = number(result.get(4)) - 1 - wave * LANES * DEPTH;
            check(number(result.get(0)) == key && number(result.get(1)) == job.owner * 10 + job.lane
                    && number(result.get(2)) == job.seq && number(result.get(3)) == job.owner
                    && id.equals(completed.get(key))
                    && serial >= 0 && serial < LANES * DEPTH && !seen[job.owner - 1][serial],
                    "return value or page sequence mismatch " + id + " nonce=" + key + " serial=" + serial);
            check(verified.add(id), "duplicate result " + id);
            seen[job.owner - 1][serial] = true;
        }
        check(active.isEmpty() && completed.size() == calls.size(), "orphaned callbacks");
        for (var account : accounts) check(account.library.pendingCalls().isEmpty(), "pending calls " + account.id);
    }

    private void verifyBacklog(List<Work> jobs) throws InterruptedException {
        // 宿主进入屏障后，执行器还需一次时间片收尾才能将队首标为 SUSPENDED。
        var executor = kernel.executor();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        for (var job : jobs.subList(0, HEADS)) {
            while (executor.state(job.frame) != State.SUSPENDED && System.nanoTime() < deadline) Thread.sleep(1);
        }
        var states = new EnumMap<State, Integer>(State.class);
        for (var job : jobs) {
            var state = executor.state(job.frame);
            states.merge(state, 1, Integer::sum);
            check(state == (job.seq == 1 ? State.SUSPENDED : State.QUEUED),
                    "unexpected state " + state + " callId=" + job.frame.invocation().callId() + " seq=" + job.seq);
        }
        check(jobs.size() == 10_000 && completed.isEmpty(), "batch was split or a call finished before release");
        int saved = 0;
        for (int i = 0; i < accounts.size(); ++i) {
            var account = accounts.get(i);
            var pending = account.library.snapshot().pendingCalls();
            check(pending.size() == LANES * DEPTH, "incomplete pending snapshot " + account.id);
            for (int j = 0; j < pending.size(); ++j) {
                // 按深度、账号、Ref 轮流提交。每个账号的快照必须保留其自身的原始提交顺序。
                var job = jobs.get(j / LANES * HEADS + i * LANES + j % LANES);
                var request = pending.get(j);
                check(request.callId().equals(job.frame.invocation().callId())
                        && request.refKey().equals(account.refs.get(job.lane - 1).refKey())
                        && number(request.arguments().get(0)) == job.owner
                        && number(request.arguments().get(1)) == job.lane
                        && number(request.arguments().get(2)) == job.seq,
                        "snapshot request mismatch " + account.id + " callId=" + request.callId());
                ++saved;
            }
        }
        log("BURST submitted=" + jobs.size() + " states=" + states + " pendingInSnapshots=" + saved
                + " resumedBeforeRelease=" + completed.size());
    }

    private void verify() throws Exception {
        for (int owner = 1; owner <= ACCOUNTS; ++owner) {
            var account = accounts.get(owner - 1);
            int sum = 0;
            for (int lane = 1; lane <= LANES; ++lane)
                for (int seq = 1; seq <= DEPTH * WAVES; ++seq) sum += nonce(owner, lane, seq);
            var saved = account.library.snapshot();
            check(saved.refs().size() == LANES && saved.pendingCalls().isEmpty(), "incomplete snapshot " + account.id);
            for (int lane = 1; lane <= LANES; ++lane) {
                var ref = account.refs.get(lane - 1);
                var values = saved.refs().get(ref.refKey()).root().values();
                var result = await(ref.call("readPage"));
                int tag = owner * 10 + lane;
                check(number(result.get(0)) == (RELOAD ? 0 : owner)
                        && number(result.get(1)) == (RELOAD ? 0 : LANES * DEPTH * WAVES)
                        && number(result.get(2)) == (RELOAD ? 0 : sum) && number(result.get(3)) == tag
                        && number(result.get(4)) == DEPTH * WAVES && number(values.values().get("refOwner")) == tag
                        && number(values.values().get("refCount")) == DEPTH * WAVES
                        && !values.values().containsKey("pageOwner"), "final state mismatch " + tag);
            }
            check(account.library.pendingCalls().isEmpty(), "leaked verification call " + account.id);
        }
    }
}
