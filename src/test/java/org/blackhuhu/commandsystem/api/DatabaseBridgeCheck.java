package org.blackhuhu.commandsystem.api;

import net.neoforged.api.distmarker.Dist;
import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.register_list.DatabaseMethodRegister;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;

/** 使用 FML 实际扫描结果验证数据库版本选择、四种函数签名及客户端代理声明。 */
public final class DatabaseBridgeCheck {
    private static int created;

    private abstract static class Storage implements Module {
        final int id = ++created;
        DataObject initial;
        @Override public void init(DataObject data) { initial = data; }
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
        @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) { return Optional.empty(); }
        @Override public void saveOnRelease() {}
        @Override public boolean release(String key) { return false; }
    }

    @Version("1") @RegisterDatabase(key = "role", side = Side.COMMON)
    private static final class Old extends Storage {
        @DataGetter(key = "removed", side = Side.COMMON)
        private DataObject removed(DataObject args) { throw new AssertionError("旧版方法不能执行"); }
    }

    @Version("2") @RegisterDatabase(key = "role", side = Side.CLIENT)
    private static final class Local extends Storage {
        @DataGetter(key = "local", side = Side.CLIENT)
        private DataObject local(DataObject args) { return args.with("local", true); }
    }

    @Version("3") @RegisterDatabase(key = "role", side = Side.SERVER)
    private static final class Remote extends Storage {
        @DataGetter(key = "plain", side = Side.SERVER)
        private DataObject plain(DataObject args) {
            check(initial != null && args.values().isEmpty(), "读取前必须初始化，且不能注入账号字段");
            return args.with("id", id);
        }

        @DataGetter(key = "watch", side = Side.COMMON)
        private DataObject watch(DataObject args, DirtyMarkTransfer dirty) {
            return args.with("watch", dirty != null);
        }

        @DataGetter(key = "async", side = Side.COMMON)
        private CompletionStage<DataObject> async(DataObject args) {
            return CompletableFuture.completedFuture(plain(args));
        }

        @DataGetter(key = "asyncWatch", side = Side.COMMON)
        private CompletionStage<DataObject> asyncWatch(DataObject args, DirtyMarkTransfer dirty) {
            return CompletableFuture.completedFuture(watch(args, dirty));
        }
    }

    @Version("1") @RegisterDatabase(key = "secret", side = Side.SERVER)
    private static final class ServerOnly extends Storage {
        @DataGetter(key = "secret.public", side = Side.COMMON)
        private DataObject read(DataObject args, DirtyMarkTransfer dirty) { return args; }
    }

    @Version("1") @RegisterDatabase(key = "bad", side = Side.SERVER)
    private static final class Account extends Storage {
        @DataGetter(key = "a", side = Side.SERVER)
        DataObject a(DataObject account, DataObject args) { return args; }
    }

    @Version("1") @RegisterDatabase(key = "bad", side = Side.SERVER)
    private static final class AccountWatch extends Storage {
        @DataGetter(key = "a", side = Side.SERVER)
        DataObject a(DataObject account, DataObject args, DirtyMarkTransfer dirty) { return args; }
    }

    @Version("1") @RegisterDatabase(key = "bad", side = Side.SERVER)
    private static final class Static extends Storage {
        @DataGetter(key = "a", side = Side.SERVER)
        static DataObject a(DataObject args) { return args; }
    }

    @Version("1") @RegisterDatabase(key = "bad", side = Side.SERVER)
    private static final class WrongReturn extends Storage {
        @DataGetter(key = "a", side = Side.SERVER)
        CompletionStage<String> a(DataObject args) { return CompletableFuture.completedFuture("bad"); }
    }

    @Version("1") @RegisterDatabase(key = "bad", side = Side.SERVER)
    private static final class Raw extends Storage {
        @SuppressWarnings("rawtypes")
        @DataGetter(key = "a", side = Side.SERVER)
        CompletionStage a(DataObject args) { return CompletableFuture.completedFuture(args); }
    }

    @Version("1") @RegisterDatabase(key = "bad", side = Side.SERVER)
    private static final class WrongSide extends Storage {
        @DataGetter(key = "a", side = Side.CLIENT)
        DataObject a(DataObject args) { return args; }
    }

    @Version("1") @RegisterDatabase(key = "bad", side = Side.SERVER)
    private static final class Duplicate extends Storage {
        @DataGetter(key = "a", side = Side.SERVER)
        DataObject a(DataObject args) { return args; }
        @DataGetter(key = "a", side = Side.COMMON)
        CompletionStage<DataObject> b(DataObject args) { return CompletableFuture.completedFuture(args); }
    }

    public static void main(String[] args) throws Exception {
        var bridge = scan(Dist.CLIENT, Remote.class, Local.class, Old.class, ServerOnly.class);
        var client = new DatabaseRegistryImpl();
        var server = new DatabaseRegistryImpl();
        var thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        try {
            thread.setContextClassLoader(new ClassLoader(original) {
                @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                    if (name.equals(Remote.class.getName()) || name.equals(ServerOnly.class.getName())) {
                        throw new AssertionError("客户端加载了服务端存储类 " + name);
                    }
                    return super.loadClass(name, resolve);
                }
            });
            bridge.install(Side.CLIENT, client);
        } finally {
            thread.setContextClassLoader(original);
        }
        bridge.install(Side.SERVER, server);
        var empty = DataObjectTypeRegister.builtins().create().builder().build();
        client.init(empty);
        server.init(empty);
        check(created == 0, "扫描、登记和初始化不能提前构造存储");
        check(!client.has("secret", Module.class) && client.supportsWatch("secret.public"), "仅在客户端登记请求桩");
        check(client.supportsWatch("watch") && client.supportsWatch("asyncWatch"), "代理须采用服务端胜出版本");
        check(!server.isCommon("plain") && server.isCommon("async") && server.isCommon("watch"), "跨端可见性");
        unknown(client, "plain", empty);
        unknown(server, "local", empty);
        unknown(server, "removed", empty);
        check(created == 0, "无效读取不能触发懒加载");
        check(client.read("local", empty).toCompletableFuture().join().getBoolean("local"), "客户端胜出类");
        int id = server.read("plain", empty).toCompletableFuture().join().getInt("id");
        check(created == 2 && server.read("async", empty).toCompletableFuture().join().getInt("id") == id,
                "同步和异步函数应复用同一存储");
        check(server.release("role"), "结束读取后应能释放实例");
        check(server.read("plain", empty).toCompletableFuture().join().getInt("id") != id, "读取函数不得捕获旧实例");
        var dirty = new DirtyMarkTransfer();
        check(!server.read("watch", empty).toCompletableFuture().join().getBoolean("watch"), "普通读取应传 null");
        check(server.read("watch", empty, dirty).toCompletableFuture().join().getBoolean("watch"), "同步监听");
        check(server.read("asyncWatch", empty, dirty).toCompletableFuture().join().getBoolean("watch"), "异步监听");
        for (Class<?> bad : new Class<?>[]{Account.class, AccountWatch.class, Static.class, WrongReturn.class,
                Raw.class, WrongSide.class, Duplicate.class}) {
            var invalid = scan(Dist.DEDICATED_SERVER, bad);
            try {
                invalid.install(Side.SERVER, new DatabaseRegistryImpl());
                throw new AssertionError("不该接受无效声明 " + bad);
            } catch (IllegalArgumentException expected) {
                check(expected.getMessage().contains(bad.getName()), "失败应保留错误类名");
            }
        }
        System.out.println("DatabaseBridgeCheck passed");
    }

    private static DatabaseMethodRegister scan(Dist dist, Class<?>... types) throws Exception {
        var bridge = new DatabaseMethodRegister();
        AutoRegistry.scan(VersionRegistrationCheck.read(types), dist, "test",
                Map.of(RegisterDatabase.class.getName(), bridge));
        return bridge;
    }

    private static void unknown(DatabaseRegistryImpl table, String key, DataObject args) {
        try {
            table.read(key, args).toCompletableFuture().join();
            throw new AssertionError("不应包含 " + key);
        } catch (CompletionException expected) {
            check(expected.getCause() != null, "失败应保留原因");
        }
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
