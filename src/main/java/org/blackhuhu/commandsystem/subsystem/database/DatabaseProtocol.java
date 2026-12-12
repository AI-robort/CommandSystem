package org.blackhuhu.commandsystem.subsystem.database;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry.CONTROL_PACK_KEY;

/** 连接内的请求和订阅使用独立编号。账号标签只能用来核对服务端选定的绑定。 */
public final class DatabaseProtocol {
    public static final int MAX_PENDING = 256;
    public static final int MAX_SUBSCRIPTIONS = 1024;
    public static final long TIMEOUT = TimeUnit.SECONDS.toNanos(30);

    private DatabaseProtocol() {}

    /** 旧账号没有该字段。显式空值和错误类型均由 getString 拒绝。 */
    public static String packKey(DataObject snapshot) {
        if (!snapshot.values().containsKey(CONTROL_PACK_KEY)) return null;
        String key = snapshot.getString(CONTROL_PACK_KEY);
        if (key.isBlank()) throw new IllegalArgumentException("控制包键不能为空白");
        return key;
    }

    /** 仅在同一绑定中比较版本，取消选择同样递增。版本不随账号存档保存。 */
    public record PackChoice(String key, long version) {
        public static final PackChoice NONE = new PackChoice(null, 0);
        private static final String VERSION = "controlPackVersion";

        public PackChoice {
            if (version < 0 || key != null && (version == 0 || key.isBlank())) {
                throw new IllegalArgumentException("无效的控制包选择或版本");
            }
        }

        public DataObject binding(DataObjectCodec objects, Tag tag) {
            var result = tag.message(objects, "binding").put(VERSION, version);
            if (key != null) result.put(CONTROL_PACK_KEY, key);
            return result.build();
        }

        public static PackChoice from(DataObject packet, Tag tag) {
            long version = packet.values().containsKey(VERSION) ? packet.getLong(VERSION) : 0;
            if (tag.account() == null && version != 0) throw new IllegalArgumentException("无账号绑定时不能选包");
            return new PackChoice(packKey(packet), version);
        }
    }

    /** 账号管理持有的一次选包周期。失效与登记互斥，失效信号在账号锁外发送。 */
    public static final class PackState {
        private final String key;
        private final Object identity = new Object();
        private final DirtyListeners listeners = new DirtyListeners();
        private volatile boolean live = true;

        public PackState(String key) { this.key = Objects.requireNonNull(key); }

        public PackSelection capture(BooleanSupplier access) {
            return new PackSelection(this, access);
        }

        public synchronized DirtyListeners retire() {
            live = false;
            return listeners;
        }
    }

    /** 一次获准的读取。不能通过键或账号 UUID 重新构造已经失效的绑定。 */
    public static final class PackSelection {
        private final PackState state;
        private final BooleanSupplier access;

        private PackSelection(PackState state, BooleanSupplier access) {
            this.state = state;
            this.access = Objects.requireNonNull(access);
        }

        public String key() { return state.key; }
        public Object identity() { return state.identity; }
        public boolean valid() { return state.live && access.getAsBoolean(); }

        public void check() {
            if (!valid()) throw new SecurityException("控制包选择或账号绑定已失效");
        }

        public boolean watch(DirtyMarkTransfer dirty) {
            synchronized (state) {
                if (!valid()) return false;
                state.listeners.add(dirty);
                return true;
            }
        }
    }

    public record Tag(UUID account, long epoch) {
        public DataObject.Builder message(DataObjectCodec objects, String op) {
            var builder = objects.builder().put("op", op).put("epoch", epoch);
            if (account != null) builder.put("accountId", account);
            return builder;
        }

        public static Tag from(DataObject message) {
            long epoch = message.getLong("epoch");
            if (epoch < 0) throw new IllegalArgumentException("无效的绑定版本");
            return new Tag(epoch == 0 ? null : message.get("accountId", UUID.class), epoch);
        }
    }
}
