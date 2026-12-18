package org.blackhuhu.commandsystem.database;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** 连接内的请求和订阅使用独立编号。账号标签只能用来核对服务端选定的绑定。 */
public final class DatabaseProtocol {
    public static final int MAX_PENDING = 256;
    public static final int MAX_SUBSCRIPTIONS = 1024;
    public static final long TIMEOUT = TimeUnit.SECONDS.toNanos(30);

    private DatabaseProtocol() {}

    /** 供其他连接通道判断绑定是否更换，不包含账号资料。 */
    public record Versions(long epoch) {}

    public record Tag(UUID account, long epoch) {
        public DataObject message(DataObjectCodec objects, String op, Map<String, ?> fields) {
            var data = new LinkedHashMap<String, Object>();
            data.put("op", op);
            data.put("epoch", epoch);
            if (account != null) data.put("accountId", account);
            fields.forEach((key, value) -> {
                if (data.containsKey(key)) throw new IllegalArgumentException("重复的消息字段 " + key);
                data.put(key, value);
            });
            return objects.fromMap(data);
        }

        public static Tag from(DataObject message, DataObjectCodec objects) {
            long epoch = message.get("epoch", objects, Long.class);
            if (epoch < 0) throw new IllegalArgumentException("无效的绑定版本");
            return new Tag(epoch == 0 ? null : message.get("accountId", objects, UUID.class), epoch);
        }
    }
}
