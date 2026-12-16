package org.blackhuhu.commandsystem.subsystem.database;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** 连接内的请求和订阅使用独立编号。账号标签只能用来核对服务端选定的绑定。 */
public final class DatabaseProtocol {
    public static final int MAX_PENDING = 256;
    public static final int MAX_SUBSCRIPTIONS = 1024;
    public static final long TIMEOUT = TimeUnit.SECONDS.toNanos(30);

    private DatabaseProtocol() {}

    /** 供其他连接通道判断绑定是否更换，不包含账号资料。 */
    public record Versions(long epoch, long pack) {}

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
