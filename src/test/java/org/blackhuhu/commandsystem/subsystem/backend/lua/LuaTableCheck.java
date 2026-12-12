package org.blackhuhu.commandsystem.subsystem.backend.lua;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.modscan.ModClassVisitor;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.lua.LuaApiHost;
import org.blackhuhu.commandsystem.api.backend.lua.LuaCallable;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaCodeLibrary;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.register_list.LuaApiHostRegister;
import org.objectweb.asm.ClassReader;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** 经真实脚本验证 Ref 投影写回与按宿主形参解释空表。 */
final class LuaTableCheck {
    @Version("1") @LuaApiHost(prefix = "selection")
    private static final class Selection {
        @LuaCallable int count(List<Integer> ids) { return ids.size(); }
        @LuaCallable List<Integer> empty() { return List.of(); }
        @LuaCallable int nested(Map<String, List<Integer>> groups) { return groups.get("ids").size(); }
    }

    static void run(LuaKernelImpl kernel, LuaCodeLibrary library, Path dir) throws Exception {
        Files.writeString(dir.resolve("table-check.lua"), """
                function inspect()
                    assert(unit.id == nil and unit.slots[1] == nil and unit.slots[2] == 42)
                    assert(selection.count({}) == 0 and selection.count(selection.empty()) == 0)
                    assert(selection.count({1, 2}) == 2 and selection.nested({ids={}}) == 0)
                    assert(not pcall(selection.count, {bad=1}))
                    return unit.hp
                end
                function edit() unit.hp = unit.hp - 1 end
                function reorder()
                    unit.members[1], unit.members[2] = unit.members[2], unit.members[1]
                    unit.slots[2] = 43
                    unit.name = nil
                    unit = unit
                end
                """);
        var scan = new ModFileScanData();
        var visitor = new ModClassVisitor();
        new ClassReader(Selection.class.getName()).accept(visitor,
                ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        visitor.buildData(scan.getClasses(), scan.getAnnotations());
        var bridge = LuaApiHostRegister.builtins();
        for (var annotation : scan.getAnnotations()) {
            if (annotation.annotationType().getClassName().equals(LuaApiHost.class.getName())) {
                bridge.register(annotation, Dist.CLIENT, "test", "1");
            }
        }
        kernel.functions().reload(bridge);
        try (var ref = library.instantiate("table-check.lua")) {
            var codec = DataObjectTypeRegister.builtins().create();
            var id = UUID.randomUUID();
            var other = UUID.randomUUID();
            var source = codec.registry().fromJava(codec.builder()
                    .put("hp", 10).put("id", id).put("name", "worker").putNull("target")
                    .put("speed", 1.0).put("offset", -0.0).put("orders", List.of()).put("slots", Arrays.asList(id, 42, null))
                    .put("members", List.of(Map.of("id", id, "hp", 1), Map.of("id", other, "hp", 2))).build());
            var node = ref.rootValue();
            var dirty = new DirtyMarkTransfer();
            var before = kernel.executor().atBoundary(library, () -> {
                node.write("unit", source);
                node.read("unit", dirty);
                return node.valueStamp();
            }).toCompletableFuture().get(5, TimeUnit.SECONDS);
            var result = ref.call("inspect").results().toCompletableFuture().get(5, TimeUnit.SECONDS);
            check(codec.registry().toJava(result.getFirst(), Long.class) == 10 && !dirty.isDirty()
                    && before.same(node.valueStamp()), "只读 Lua 表不能触发脏标记或改变值戳");
            ref.call("edit").results().toCompletableFuture().get(5, TimeUnit.SECONDS);
            DataObject unit = ref.snapshot().root().values().getObject("unit");
            check(dirty.markClean() && unit.getInt("hp") == 9 && id.equals(unit.get("id", UUID.class))
                    && unit.get("target").orElseThrow().isNull() && unit.getDouble("speed") == 1.0
                    && Double.compare(unit.getDouble("offset"), -0.0) == 0 && unit.getList("orders").isEmpty(),
                    "只改生命值时其他字段和类型应保留");
            ref.call("reorder").results().toCompletableFuture().get(5, TimeUnit.SECONDS);
            unit = ref.snapshot().root().values().getObject("unit");
            var slots = unit.getList("slots");
            check(slots.size() == 3 && id.equals(codec.registry().toJava(slots.getFirst(), UUID.class))
                    && codec.registry().toJava(slots.get(1), Long.class) == 43 && slots.getLast().isNull(),
                    "保留列表中不可见的首尾槽位");
            DataObject first = codec.registry().toJava(unit.getList("members").getFirst(), DataObject.class);
            check(first.getInt("hp") == 2 && other.equals(first.get("id", UUID.class)) && unit.get("name").isEmpty(),
                    "列表重排时隐藏字段应跟随子表，删除可见字段应生效");
        } finally {
            kernel.functions().reload();
        }
    }

    private static void check(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }
}
