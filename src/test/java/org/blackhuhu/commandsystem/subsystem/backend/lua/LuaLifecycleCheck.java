package org.blackhuhu.commandsystem.subsystem.backend.lua;

import net.minecraft.nbt.Tag;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.file_web.FileWeb;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaCodeLibrary;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaRef;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.database.lua_code_library.LuaCodeLibraryImpl;
import org.blackhuhu.commandsystem.subsystem.database.lua_code_library.LuaSaveCodec;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.blackhuhu.commandsystem.api.database.lua_code_library.LuaCodeLibrary.UpdateResult.*;

final class LuaLifecycleCheck {
    static void run(LuaKernelImpl kernel, LuaCodeLibrary library, Path dir) throws Exception {
        var database = ((LuaCodeLibraryImpl) library).database();
        var files = database.get(FileWeb.KEY, FileWeb.class).orElseThrow();
        limitsAndReload(kernel, (LuaCodeLibraryImpl) library, files, dir);
        closing(kernel, dir);
    }

    private static void limitsAndReload(LuaKernelImpl kernel, LuaCodeLibraryImpl owner, FileWeb files, Path dir)
            throws Exception {
        var codec = DataObjectTypeRegister.builtins().create(new DataObjectCodec.Limits(256, 2, 8, 160, 4, 8));
        var child = dir.resolve("checked.lua");
        Files.writeString(child, "function score() return 1 end");
        var main = dir.resolve("lifecycle.lua");
        String source = "import checked.lua as helper\nx = 2\nfunction score() return helper.score() end";
        Files.writeString(main, source);
        try (var library = new LuaCodeLibraryImpl()) {
            library.bind(kernel, owner.database(), files, codec, () -> {});
            try (var ref = library.instantiate("lifecycle.lua")) {
                var file = files.getNode("checked.lua").orElseThrow();
                var page = ref.rootInstance().page();
                Files.writeString(child, "syntax error !");
                file.retryReload();
                check(ref.checkUpdate() == FAILED, "应保留旧版并报告编译失败");
                var failure = page.updateError().orElseThrow();
                try (var sibling = library.instantiate("lifecycle.lua")) {
                    var result = sibling.call("score").results().toCompletableFuture().get(5, TimeUnit.SECONDS);
                    check(codec.registry().toJava(result.getFirst(), Long.class) == 1L, "未沿用旧版");
                    check(ref.checkUpdate() == FAILED && page.updateError().orElseThrow() == failure,
                            "同一坏版本被重复编译");
                }
                Files.writeString(child, "function score() return 3 end");
                file.retryReload();
                check(ref.checkUpdate() == UPDATED && page.updateError().isEmpty(), "依赖修正后未恢复");

                Files.writeString(child, "fieldNameTooLong = 0");
                file.retryReload();
                check(ref.checkUpdate() == FAILED, "允许发布无法存档的默认字段");
                Files.writeString(child, "function score() return 4 end");
                file.retryReload();
                check(ref.checkUpdate() == UPDATED, "修正默认字段后未恢复");

                library.boundary(() -> {
                    var node = ref.rootValue();
                    var field = codec.registry().fromJava("a".repeat(110));
                    node.write("label", field);
                    var stamp = node.valueStamp();
                    for (String key : new String[]{"tooLongToSave", "y", "x"}) {
                        try {
                            node.write(key, field);
                            throw new AssertionError("允许写入超出键、字段数或总字节数上限的值 " + key);
                        } catch (IllegalArgumentException expected) {
                            check(node.valueStamp().same(stamp), "无效写入推进了值版本");
                        }
                    }
                    return null;
                });
                Files.writeString(main, source + "\ny = 3");
                files.getNode("lifecycle.lua").orElseThrow().retryReload();
                check(ref.checkUpdate() == FAILED && page.updateError().isEmpty(), "默认值与旧值合并后未校验上限");
                check(ref.snapshot().root().values().getInt("x") == 2, "失败写入破坏了旧值");
                LuaSaveCodec.encode(library.snapshot(), codec);
            }
        }
    }

    private static void closing(LuaKernelImpl kernel, Path dir) throws Exception {
        var codec = DataObjectTypeRegister.builtins().create();
        Files.writeString(dir.resolve("retire.lua"), "function pause() flow.sleep(1) end");
        LuaCodeLibrary.Snapshot saved, legacy;
        try (var db = LuaRuntimeCheck.open(kernel, dir)) {
            var lib = db.get(LuaCodeLibrary.KEY, LuaCodeLibrary.class).orElseThrow();
            var ref = lib.instantiate("retire.lua");
            var first = ref.call("pause");
            var second = ref.call("pause");
            ref.close();
            var tag = LuaSaveCodec.encode(lib.snapshot(), codec);
            saved = LuaSaveCodec.decode(tag, codec);
            check(saved.pendingCalls().size() == 2, "平滑关闭丢失已接收请求");
            lib.destroy(ref);
            for (var frame : new LuaRef.Frame[]{first, second}) {
                frame.results().handle((value, error) -> error).toCompletableFuture().get(5, TimeUnit.SECONDS);
            }
            tag.putInt("format", 1);
            tag.getList("refs", Tag.TAG_COMPOUND).getCompound(0).remove("closing");
            tag.getList("calls", Tag.TAG_COMPOUND).forEach(call -> ((net.minecraft.nbt.CompoundTag) call).remove("commands"));
            legacy = LuaSaveCodec.decode(tag, codec);
        }
        try (var db = LuaRuntimeCheck.open(kernel, dir)) {
            var lib = db.get(LuaCodeLibrary.KEY, LuaCodeLibrary.class).orElseThrow();
            lib.restore(legacy);
            var ref = lib.ref(legacy.refs().keySet().iterator().next()).orElseThrow();
            ref.close();
            check(lib.pendingCalls().size() == 2 && !ref.isClosed(), "等待重跑的旧请求被提前清理");
            lib.destroy(ref);
            check(lib.pendingCalls().isEmpty() && ref.isClosed(), "强制销毁未清理等待重跑的请求");
        }
        try (var db = LuaRuntimeCheck.open(kernel, dir)) {
            var lib = db.get(LuaCodeLibrary.KEY, LuaCodeLibrary.class).orElseThrow();
            var key = saved.refs().keySet().iterator().next();
            lib.restore(saved);
            check(lib.ref(key).isEmpty(), "关闭中的存档被重新公开");
            check(lib.replayPendingCalls() == 2 && lib.ref(key).isEmpty(), "已关闭入口未正确重跑");
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!lib.pendingCalls().isEmpty()) {
                if (System.nanoTime() > deadline) throw new AssertionError("关闭中的请求未结束");
                kernel.executor().tick();
                Thread.sleep(1);
            }
            check(lib.snapshot().refs().isEmpty() && lib.getPage("retire.lua").isEmpty(), "重跑完成后 Ref 复活");
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
