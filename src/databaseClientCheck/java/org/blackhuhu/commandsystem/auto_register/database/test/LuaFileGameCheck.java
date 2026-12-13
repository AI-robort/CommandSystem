package org.blackhuhu.commandsystem.auto_register.database.test;

import net.minecraft.server.MinecraftServer;
import org.blackhuhu.commandsystem.api.sub_system.file_web.FileWeb;
import org.blackhuhu.commandsystem.api.sub_system.file_web.FileWebReader;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaEvent;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaFrame;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaRef;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_value.ValueContainer;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;
import org.blackhuhu.commandsystem.subsystem.backend.lua.LuaSession;
import org.blackhuhu.commandsystem.subsystem.database.DatabasePaths;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** 检查期间只改磁盘源码。观察真实游戏心跳是否切换原 Ref，不手动刷新文件网。 */
final class LuaFileGameCheck implements AutoCloseable {
    private static final String PATH = "command_system:lua_probe/main.lua";
    private static final Path DIR = DatabasePaths.root().resolve("lua_probe");
    private static final String MAIN = """
            -- import "comment.lua" as unused
            import "lib/helper.lua" as helper
            count = 0
            function sample(input)
                count = count + 1
                local result, n = helper.calc(input)
                return result + %d, count, n
            end
            function parked() return helper.hold() + %d end
            """;
    private static final String CHILD = """
            import '../leaf.lua' as leaf
            n = 0
            function calc(x)
                n = n + 1
                flow.sleep(5)
                flow.sleep(1, "ticks")
                return x * %d + leaf.amount(), n
            end
            function hold()
                local reply = flow.await("lua.abort", "lua.afterEdit")
                assert(reply == "resume")
                return leaf.amount()
            end
            """;

    private enum Step { LOADING, CALL, WAIT, PARKING, PARKED, RELEASED }
    private Step step = Step.LOADING;
    private final Consumer<String> log;
    private final CompletableFuture<LuaRef> client, server;
    private List<LuaRef> refs;
    private List<LuaFrame> frames;
    private List<UUID> ids;
    private List<Long> versions;
    private int round;
    private int wait;

    LuaFileGameCheck(MinecraftServer game, UUID player, Consumer<String> log) throws IOException {
        this.log = log;
        Files.createDirectories(DIR.resolve("lib"));
        write("main.lua", MAIN.formatted(10, 10));
        write("lib/helper.lua", CHILD.formatted(2));
        write("leaf.lua", leaf(1));
        client = open(LuaSession.open(DatabaseNetwork.clientBackend(), null, null));
        server = game.submit(() -> open(DatabaseNetwork.serverLua(game.getPlayerList().getPlayer(player), null)))
                .thenCompose(future -> future);
    }

    private static CompletableFuture<LuaRef> open(LuaSession source) {
        return source.instantiateFile(PATH).thenCompose(ref ->
                source.instantiateFile(PATH, ref.refKey()).thenApply(same -> {
                    check(ref == same, "按 refKey 读取时重复创建了实例");
                    return same;
                })).whenComplete((ref, error) -> source.close()).toCompletableFuture();
    }

    private void write(String name, String source) throws IOException {
        Files.writeString(DIR.resolve(name), source);
        log.accept("LUA_DISK write=" + name);
    }

    private static String leaf(int n) { return "function amount() return " + n + " end\n"; }

    boolean tick() throws IOException {
        if (++wait > 300) throw new AssertionError("Lua hot reload timeout " + step + "/" + round + " " +
                (refs == null ? "" : refs.stream().map(ref -> ref.version().timestamp() + " " + ref.updateError()).toList()));
        switch (step) {
            case LOADING -> {
                if (!client.isDone() || !server.isDone()) return false;
                refs = List.of(client.join(), server.join());
                ids = refs.stream().map(LuaRef::refKey).toList();
                check(!ids.getFirst().equals(ids.getLast()), "双端共用了 refKey");
                log.accept("LUA_REF_KEY bothSides=true sameObject=true isolatedKeys=true");
                check(refs.getFirst().runtime().kernel() != refs.getLast().runtime().kernel(), "共用了两端核心");
                for (var ref : refs) {
                    check(ref.rootNode().path().equals(PATH) && ref.version().instances().get("helper")
                            .instances().containsKey("leaf"), "文件图缺少间接依赖");
                }
                sample();
            }
            case CALL -> {
                if (!complete()) return false;
                int expected = new int[]{17, 27, 33, 39, 39, 41}[round];
                for (var frame : frames) {
                    var result = frame.results().stream().map(ValueContainer::toJava).toList();
                    check(result.equals(List.of((long) expected, (long) round + 1, (long) round + 1)),
                            "Lua 值或私有状态不符 " + result);
                }
                check(ids.equals(refs.stream().map(LuaRef::refKey).toList()), "Ref 被替换");
                versions = refs.stream().map(r -> r.version().timestamp()).toList();
                log.accept("LUA_FILE bothSides=true round=" + round + " result=" + expected
                        + " counters=" + (round + 1) + " versions=" + versions + " sameRef=true");
                step = Step.WAIT;
                switch (++round) {
                    case 1 -> write("main.lua", MAIN.formatted(20, 20));
                    case 2 -> write("lib/helper.lua", CHILD.formatted(4));
                    case 3 -> {
                        frames = refs.stream().map(ref -> ref.call("parked")).toList();
                        step = Step.PARKING;
                    }
                    case 4 -> write("leaf.lua", "function amount( broken syntax");
                    case 5 -> write("leaf.lua", leaf(9));
                    case 6 -> {
                        refs.forEach(LuaRef::close);
                        step = Step.RELEASED;
                    }
                    default -> throw new AssertionError("多余的 Lua 回执");
                }
                wait = 0;
            }
            case PARKING -> {
                if (frames.stream().anyMatch(frame -> frame.state() != LuaFrame.State.SUSPENDED)) return false;
                write("leaf.lua", leaf(7));
                step = Step.WAIT;
            }
            case WAIT -> {
                for (int i = 0; i < refs.size(); i++) {
                    var ref = refs.get(i);
                    if (round == 4) {
                        if (ref.updateError() == null) return false;
                        check(ref.version().timestamp() == versions.get(i)
                                && ref.updateError().toString().contains("leaf.lua"), "编译失败覆盖旧版本或缺少路径");
                    } else if (ref.version().timestamp() <= versions.get(i) || ref.updateError() != null) return false;
                }
                if (round == 3) {
                    for (var ref : refs) {
                        ref.runtime().executor().onEvent(new LuaEvent("lua.afterEdit", "resume", 1));
                    }
                    step = Step.PARKED;
                } else {
                    if (round == 4) log.accept("LUA_INVALID retained=true error=" + refs.getFirst().updateError());
                    sample();
                }
            }
            case PARKED -> {
                if (!complete()) return false;
                for (var frame : frames) check(frame.result().toJava().equals(21L), "旧帧恢复到了新依赖");
                log.accept("LUA_SUSPENDED oldDependency=true result=21");
                log.accept("LUA_FLOW bothSides=true milliseconds=true ticks=true multiKeyAwait=true");
                sample();
            }
            case RELEASED -> {
                if (refs.stream().anyMatch(ref -> !ref.isClosed())) return false;
                var web = DatabaseNetwork.client().get(FileWeb.KEY, FileWebReader.class).orElseThrow();
                check(web.getNode(PATH).isEmpty() && web.getNode("command_system:lua_probe/leaf.lua").isEmpty(),
                        "归还后仍持有文件网");
                log.accept("LUA_HOT_RELOAD main=true imported=true transitive=true recovery=true released=true");
                return true;
            }
        }
        return false;
    }

    private void sample() {
        frames = refs.stream().map(ref -> ref.call("sample", ValueContainer.ofJava(3))).toList();
        step = Step.CALL;
        wait = 0;
    }

    private boolean complete() {
        for (var frame : frames) {
            if (!frame.isDone()) return false;
            if (frame.state() != LuaFrame.State.DONE) throw new AssertionError("文件调用失败 " + frame.state(), frame.error());
        }
        return true;
    }

    private static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }

    @Override public void close() {
        if (refs != null) refs.forEach(ref -> ref.runtime().destroy(ref));
    }
}
