package org.blackhuhu.commandsystem.util.data_object;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.data.codec.JavaDataCodec;
import org.blackhuhu.commandsystem.api.data.codec.LuaDataCodec;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.squiddev.cobalt.LuaTable;
import org.squiddev.cobalt.LuaValue;
import org.squiddev.cobalt.ValueFactory;

import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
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

    private static final class Script implements LuaDataCodec<Position> {
        final AtomicInteger writes = new AtomicInteger();
        final AtomicInteger reads = new AtomicInteger();
        public Class<Position> javaType() { return Position.class; }
        public LuaValue toLua(Position value) { writes.incrementAndGet(); return ValueFactory.valueOf(value.x); }
        public Position fromLua(LuaValue value) { reads.incrementAndGet(); return new Position(value.toInteger()); }
    }

    public static void run() throws Exception {
        localAndNested();
        conversions();
        race();
        System.out.println("ValueVersionCheck OK: local, three forms, nested, baseline, readonly, stale conversion");
    }

    private static void localAndNested() {
        var objects = DataObjectTypeRegister.builtins().create();
        var pos = new Position(1);
        var child = objects.builder().put("pos", pos).put("s", "same").build();
        var root = objects.fromMap(Map.of("a", child, "b", child, "list", List.of(child)));
        var other = objects.builder().put("ref", child).build();
        var removed = other.without("ref");
        var removedStamp = removed.stamp();
        var otherStamp = other.stamp();
        var local = DataObjectTypeRegister.builtins().create();
        var mixed = local.fromMap(Map.of("embedded", root));
        check(mixed.get("embedded.a.pos", Position.class) == pos, "local embedding forced a wire round trip");
        var mixedVersion = mixed.stamp();
        var old = root.stamp();
        var base = root.baseline();
        var sibling = child.get("s").orElseThrow();
        var same = sibling.stamp();
        check(child.get("pos", Position.class) == pos, "unregistered reference");
        pos.x++;
        check(old.same(root.stamp()), "external changes require submission");
        fail(NoSuchElementException.class, () -> root.markChanged("a.pos", "missing"));
        check(old.same(root.stamp()), "invalid batch changed root");
        root.markChanged("a.pos", "b.pos");
        check(!mixedVersion.same(mixed.stamp()), "local codec boundary broke parent propagation");
        check(!old.same(root.stamp()) && !otherStamp.same(other.stamp()) && removedStamp.same(removed.stamp()),
                "shared parents, nesting or removal");
        check(same.same(sibling.stamp()) && root.get("a.pos").orElseThrow().snapshotStamp(BINARY).isEmpty(), "eager conversion");
        check(base.diff(root).getObject("set").values().size() == 3, "missed shared or list parent");
        fail(IllegalArgumentException.class, () -> objects.encode(root));
        fail(IllegalArgumentException.class, () -> objects.registry().toLua(child.get("pos").orElseThrow()));
        var nested = root.get("a").orElseThrow();
        fail(IllegalArgumentException.class, () -> nested.commitJava(root));
        var list = root.get("list").orElseThrow();
        fail(IllegalArgumentException.class, () -> list.commitJava(List.of(root)));
        nested.commitJava(objects.fromMap(Map.of("v", 42)));
        var replacement = nested.stamp();
        child.markChanged("pos");
        check(replacement.same(nested.stamp()), "stale parent link");

        var data = objects.fromMap(Map.of("inner", Map.of("x", 1L), "y", 2L));
        var remote = objects.decode(objects.encode(data));
        DataObject published = DataObjectContents.readOnly(data);
        var history = data.baseline();
        var prior = data.revision();
        data.get("inner.x").orElseThrow().commitJava(3L);
        check(!prior.equals(data.revision()) && published.getLong("inner.x") == 1, "revision or detached publish");
        fail(UnsupportedOperationException.class, () -> published.get("inner.x").orElseThrow().commitJava(7L));
        var updated = remote.apply(objects.decode(objects.encode(history.diff(data))));
        check(updated.getLong("inner.x") == 3 && updated.revision().equals(data.revision()), "mutable baseline network delta");
    }

    private static void conversions() throws Exception {
        var registry = new DataCodecRegistryImpl();
        var wire = new Wire();
        var script = new Script();
        registry.registerJava(TYPE, wire);
        registry.registerLua(TYPE, script);
        registry.freeze();
        var pos = new Position(1);
        var field = registry.fromJava(pos);
        var first = field.stamp();
        check(field.snapshotStamp(LUA).isEmpty() && field.snapshotStamp(BINARY).isEmpty(), "preheated");
        check(registry.toLua(field).toInteger() == 1 && field.bytes()[0] == 1, "initial conversion");
        pos.x = 2;
        field.commitJava(pos);
        check(first.same(field.snapshotStamp(LUA).orElseThrow()) && first.same(field.snapshotStamp(BINARY).orElseThrow()),
                "commit overwrote consumer stamps");
        check(registry.toLua(field).toInteger() == 2 && script.writes.get() == 2 && wire.writes.get() == 1, "independent consumers");
        field.commitLua(TYPE, ValueFactory.valueOf(3));
        var changed = field.stamp();
        check(field.bytes()[0] == 3 && field.bytes()[0] == 3 && script.reads.get() == 1 && wire.writes.get() == 2,
                "Lua to Java to binary");
        for (var form : DataValue.Form.values())
            check(changed.same(field.snapshotStamp(form).orElseThrow()), "missing intermediate stamp " + form);
        var incoming = new byte[]{4};
        field.commitBytes(TYPE, incoming);
        incoming[0] = 5;
        check(registry.toLua(field).toInteger() == 4 && wire.reads.get() == 1, "binary to Lua");
        check(registry.toJava(field, Position.class).x == 4 && wire.reads.get() == 1, "intermediate cache");

        var builder = registry.codec().builder();
        for (int i = 0; i < 100; i++) builder.put("p" + i, new Position(i));
        var many = builder.build();
        int writes = wire.writes.get();
        registry.codec().encode(many);
        many.get("p9", Position.class).x = 103;
        many.markChanged("p9", "p9");
        var revised = registry.codec().decode(registry.codec().encode(many));
        check(wire.writes.get() - writes == 101 && revised.get("p9", Position.class).x == 103,
                "unchanged fields encoded twice");

        var builtins = DataObjectTypeRegister.builtins().create().registry();
        var nil = builtins.fromLua(DataTypes.NULL, org.squiddev.cobalt.Constants.NIL);
        check(nil.isNull() && nil.bytes().length == 0, "explicit nil");
        var table = new LuaTable();
        table.rawset(1, ValueFactory.valueOf("x"));
        var lua = builtins.fromLua(DataTypes.LIST, table);
        table.rawset(1, ValueFactory.valueOf("y"));
        ((LuaTable) builtins.toLua(lua)).rawset(1, ValueFactory.valueOf("z"));
        check(((LuaTable) builtins.toLua(lua)).rawget(1).toString().equals("x"), "Lua table leaked");
        var holder = builtins.codec().builder().put("list", lua).build();
        check(lua.snapshotStamp(JAVA).isEmpty(), "eager Lua container decode");
        var stamp = holder.stamp();
        holder.getList("list").getFirst().commitJava("new");
        check(!stamp.same(holder.stamp()) && ((LuaTable) builtins.toLua(lua)).rawget(1).toString().equals("new"),
                "Lua children detached after lazy decode");
        var only = new DataCodecRegistryImpl();
        only.registerLua(TYPE, script);
        only.freeze();
        var partial = only.fromJava(pos);
        check(only.toLua(partial).toInteger() == 2, "standalone Lua codec");
        fail(IllegalArgumentException.class, partial::bytes);
        check(partial.snapshotStamp(BINARY).isEmpty(), "failed conversion changed stamp");
    }

    private static void race() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var registry = new DataCodecRegistryImpl();
        registry.registerJava(TYPE, new Wire() {
            @Override public byte[] encodeJava(Position value) {
                if (value.x == 1) {
                    entered.countDown();
                    try { check(release.await(5, TimeUnit.SECONDS), "blocked write"); }
                    catch (InterruptedException failure) { throw new AssertionError(failure); }
                }
                return super.encodeJava(value);
            }
        });
        registry.freeze();
        var field = registry.fromJava(new Position(1));
        var slow = CompletableFuture.runAsync(() -> fail(ConcurrentModificationException.class, field::bytes));
        try {
            check(entered.await(5, TimeUnit.SECONDS), "conversion not started");
            field.commitJava(new Position(2));
            check(field.bytes()[0] == 2, "new version blocked");
        } finally {
            release.countDown();
        }
        slow.get(5, TimeUnit.SECONDS);
        check(field.bytes()[0] == 2, "stale conversion published");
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
