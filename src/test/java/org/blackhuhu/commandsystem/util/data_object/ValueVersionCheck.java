package org.blackhuhu.commandsystem.util.data_object;

import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.codec.JavaDataCodec;
import org.blackhuhu.commandsystem.api.data.codec.LuaDataCodec;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.util.data_object.codec.DataCodecRegistry;
import org.squiddev.cobalt.*;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.blackhuhu.commandsystem.api.data.DataValue.Form.*;

public final class ValueVersionCheck {
    private static final DataType TYPE = new DataType("check:mutable", 2);

    private static final class Position {
        int x;
        Position(int x) { this.x = x; }
    }

    private static class Wire implements JavaDataCodec<Position> {
        final AtomicInteger writes = new AtomicInteger();
        final AtomicInteger reads = new AtomicInteger();
        public Class<Position> javaType() { return Position.class; }
        public byte[] encodeJava(Position value) { writes.incrementAndGet(); return new byte[]{(byte)value.x}; }
        public Position decodeJava(byte[] bytes) { reads.incrementAndGet(); return new Position(bytes[0]); }
    }

    public static void run() throws Exception {
        localAndNested();
        conversions();
        luaAndLocal();
        race();
        System.out.println("ValueVersionCheck OK: immutable snapshots, local references, Lua, binary, deltas, concurrent reads");
    }

    private static void localAndNested() {
        var objects = DataObjectTypeRegister.builtins().create();
        var pos = new Position(1);
        var child = objects.builder().putLocal("pos", pos).put("s", "same").build();
        var root = objects.fromMap(Map.of("a", child, "b", child, "list", List.of(child)));
        var local = DataObjectTypeRegister.builtins().create();
        var mixed = local.fromMap(Map.of("embedded", root));
        check(mixed.get("embedded.a.pos", Position.class) == pos, "embedding lost local identity");
        var original = objects.encode(root);
        var old = root.stamp();
        var base = root.baseline();
        pos.x++;
        check(old.same(root.stamp()) && pos == root.get("a.pos", Position.class), "local identity or stamp changed");
        check(base.diff(root).getObject("set").values().isEmpty() && base.revision().equals(root.revision()),
                "local reference affected wire data");
        check(!DataObjectContents.hasLocal(objects.decode(original)), "nested local field leaked");
        fail(IllegalArgumentException.class, () -> root.getDataValue("a.pos"));
        fail(IllegalArgumentException.class, () -> objects.builder().put("pos", pos));
        fail(IllegalArgumentException.class, () -> objects.registry().fromJava(List.of(child.values().get("pos"))));

        var derived = root.with("a.s", "changed");
        check(derived.getString("a.s").equals("changed") && derived.getString("b.s").equals("same")
                && mixed.getString("embedded.a.s").equals("same"), "shared child was modified");
        check(derived.getDataValue("list") == root.getDataValue("list")
                && derived.getDataValue("b") == root.getDataValue("b"), "untouched fields should be shared");
        check(old.same(root.stamp()) && !old.same(derived.stamp()) && Arrays.equals(original, objects.encode(root)),
                "deriving a snapshot changed the original");
        check(derived.with("a", root).getString("a.a.s").equals("same"), "old snapshot cannot form a cycle");
        var cyclic = new java.util.HashMap<String, Object>();
        cyclic.put("self", cyclic);
        fail(IllegalArgumentException.class, () -> root.with("a", cyclic));

        var remote = objects.decode(original);
        var updated = remote.apply(objects.decode(objects.encode(base.diff(derived))));
        check(updated.getString("a.s").equals("changed") && updated.revision().equals(derived.revision())
                && remote.getString("a.s").equals("same"), "baseline delta modified its input");
        check(Arrays.equals(objects.encode(updated), objects.encode(derived)), "baseline delta differs from full data");
    }

    private static void conversions() {
        var registry = new DataCodecRegistry();
        var wire = new Wire();
        registry.registerJava(TYPE, wire);
        registry.freeze();
        var pos = new Position(1);
        var field = registry.fromJava(pos);
        var first = field.stamp();
        check(first.same(field.snapshotStamp(BINARY).orElseThrow()) && field.snapshotStamp(LUA).isEmpty(), "Java write");
        pos.x = 2;
        check(field.bytes()[0] == 1, "stored original Java object");
        var second = registry.fromJava(pos);
        check(second.bytes()[0] == 2 && field.bytes()[0] == 1 && !first.same(second.stamp())
                && wire.writes.get() == 2, "independent Java snapshots");
        var incoming = new byte[]{4};
        var fromBytes = registry.fromBytes(TYPE, incoming);
        incoming[0] = 5;
        check(registry.toJava(fromBytes, Position.class).x == 4 && wire.reads.get() == 1, "input array leaked");

        var builder = registry.codec().builder();
        for (int i = 0; i < 100; i++) builder.put("p" + i, new Position(i));
        var many = builder.build();
        int writes = wire.writes.get();
        registry.codec().encode(many);
        many.get("p9", Position.class).x = 103;
        check(many.get("p9", Position.class).x == 9, "mutable Java result leaked");
        var next = many.with("p9", new Position(103));
        check(many.get("p9", Position.class).x == 9, "derived data changed original input");
        var revised = registry.codec().decode(registry.codec().encode(next));
        check(wire.writes.get() - writes == 1 && revised.get("p9", Position.class).x == 103,
                "unchanged fields encoded twice");

        var only = new DataCodecRegistry();
        only.freeze();
        fail(IllegalArgumentException.class, () -> only.fromJava(pos));
        var partial = only.fromLua(TYPE, ValueFactory.valueOf(1));
        fail(IllegalArgumentException.class, partial::bytes);
        check(partial.snapshotStamp(BINARY).isEmpty(), "failed conversion changed stamp");
    }

    private static void luaAndLocal() {
        var codec = DataObjectTypeRegister.builtins().create();
        var registry = codec.registry();
        var ref = new byte[]{1};
        var child = codec.builder().put("number", 7).putLocal("hidden", ref).build();
        var root = codec.builder().put("child", child).put("items", List.of(child)).putLocal("runtime", ref).build();
        var frozen = DataObjectContents.readOnly(root);
        check(frozen.get("child.hidden", byte[].class) == ref, "readonly delivery lost local identity");
        check(frozen == root, "immutable snapshot copied on delivery");
        fail(IllegalArgumentException.class, () -> root.get("runtime.bad"));
        var before = root.baseline();
        var localChange = root.withLocal("child.hidden", new Object()).without("runtime");
        check(root.revision().equals(localChange.revision()) && before.diff(localChange).getObject("set").values().isEmpty(),
                "local edit changed wire version");
        var childChange = root.with("child", child.withLocal("other", ref));
        check(childChange.revision().equals(before.revision()) && before.diff(childChange).getObject("set").values().isEmpty(),
                "local-only child replacement changed wire version");
        var updated = root.with("child.number", 8).withLocal("newRef", ref);
        var diff = root.diff(updated);
        check(!DataObjectContents.hasLocal(diff), "delta leaked a local value");
        var result = root.apply(diff);
        check(result.getInt("child.number") == 8 && result.get("newRef").isEmpty()
                && result.get("runtime", byte[].class) == ref, "local preservation during apply");
        fail(IllegalArgumentException.class, () -> root.apply(diff.withLocal("set.attack", ref)));
        fail(IllegalArgumentException.class, () -> root.apply(diff.with("set.runtime", 2)));
        var ordinary = root.with("runtime", 3);
        check(ordinary.apply(ordinary.diff(root)).get("runtime").isEmpty(), "data to local did not delete");
        check(codec.decode(codec.encode(root)).apply(root.diff(ordinary)).getInt("runtime") == 3,
                "local to data did not publish");

        var table = (LuaTable) registry.toLua(registry.fromJava(root));
        check(table.rawget("runtime").isNil() && ((LuaTable) table.rawget("child")).rawget("hidden").isNil(),
                "local value leaked into Lua");
        var source = new LuaTable();
        source.rawset("n", ValueFactory.valueOf(12));
        var field = registry.fromLua(DataTypes.OBJECT, source);
        source.rawset("n", ValueFactory.valueOf(13));
        ((LuaTable) registry.toLua(field)).rawset("n", ValueFactory.valueOf(14));
        check(((LuaTable) registry.toLua(field)).rawget("n").toInteger() == 12, "Lua input or output leaked");
        check(field.snapshotStamp(BINARY).isEmpty() && field.snapshotStamp(LUA).orElseThrow().same(field.stamp()),
                "Lua snapshot eagerly encoded");
        check(codec.decode(field.bytes()).getInt("n") == 12, "Lua table to wire");
        var version = field.stamp();
        source.rawset("cycle", source);
        fail(IllegalArgumentException.class, () -> registry.fromLua(DataTypes.OBJECT, source));
        check(version.same(field.stamp()), "failed Lua import changed existing table");
        var scalar = registry.fromLua(DataTypes.LONG, ValueFactory.valueOf(42));
        check(registry.toJava(scalar, Long.class) == 42L, "Lua number to Java");
        var old = scalar.stamp();
        var javaField = registry.fromJava(43L);
        check(javaField.snapshotStamp(LUA).isEmpty() && registry.toLua(javaField).toInteger() == 43
                && javaField.snapshotStamp(LUA).orElseThrow().same(javaField.stamp()), "Lua cache stamp");
        var luaField = registry.fromLua(DataTypes.LONG, ValueFactory.valueOf(44));
        check(registry.toJava(luaField, Long.class) == 44L && registry.toLua(scalar).toInteger() == 42
                && old.same(scalar.stamp()), "Lua snapshot changed");
        fail(IllegalArgumentException.class, () -> registry.toLua(registry.fromJava(Long.MAX_VALUE)));
    }

    private static void race() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var encodes = new AtomicInteger();
        var registry = new DataCodecRegistry();
        registry.registerJava(TYPE, new Wire());
        registry.registerLua(TYPE, new LuaDataCodec() {
            @Override public LuaValue decodeLua(byte[] bytes) { return ValueFactory.valueOf(bytes[0]); }
            @Override public byte[] encodeLua(LuaValue value) {
                encodes.incrementAndGet();
                if (value.toInteger() == 1) {
                    entered.countDown();
                    try { check(release.await(5, TimeUnit.SECONDS), "blocked write"); }
                    catch (InterruptedException failure) { throw new AssertionError(failure); }
                }
                return new byte[]{(byte) value.toInteger()};
            }
        });
        registry.freeze();
        var field = registry.fromLua(TYPE, ValueFactory.valueOf(1));
        var original = registry.codec().builder().put("p", field).build();
        var stamp = field.stamp();
        var slow = CompletableFuture.supplyAsync(field::bytes);
        try {
            check(entered.await(5, TimeUnit.SECONDS), "conversion not started");
            check(field.snapshotStamp(BINARY).isEmpty(), "unfinished conversion was published");
            var next = original.with("p", new Position(2));
            check(next.getDataValue("p").bytes()[0] == 2, "independent snapshot blocked by conversion");
        } finally {
            release.countDown();
        }
        check(slow.get(5, TimeUnit.SECONDS)[0] == 1 && field.bytes()[0] == 1 && encodes.get() == 1,
                "conversion changed original or missed cache");
        check(stamp.same(field.stamp()) && stamp.same(field.snapshotStamp(BINARY).orElseThrow()),
                "conversion changed field version");
    }

    private static void fail(Class<? extends RuntimeException> type, Runnable action) {
        try { action.run(); }
        catch (RuntimeException error) {
            if (type.isInstance(error)) return;
            throw error;
        }
        throw new AssertionError("required " + type);
    }

    private static void check(boolean success, String description) {
        if (!success) throw new AssertionError(description);
    }
}
