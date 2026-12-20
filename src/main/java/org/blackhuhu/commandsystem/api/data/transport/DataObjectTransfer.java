package org.blackhuhu.commandsystem.api.data.transport;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;

import java.util.Optional;
import java.util.UUID;

/**
 * 单条连接、单个传输方向上的对象分段与重组。由网络层按连接隔离并串行调用。
 * 连接身份来自实际会话。业务处理器只接收重组成功的完整对象。
 */
public interface DataObjectTransfer extends AutoCloseable {
    /** 限制单段字节、单对象段数、并发接收数、在途总字节和单次传输寿命。 */
    record Limits(int partBytes, int partsPerObject, int inFlight, long bufferedBytes, long timeoutMillis) {}

    /** 不可变分段。index 从 0 开始，totalBytes 表示完整对象编码后的字节数。 */
    interface Part {
        UUID transferId();
        int index();
        int count();
        int totalBytes();

        /** 返回该段内容的独立副本。 */
        byte[] bytes();
    }

    Limits limits();

    /**
     * 通过 {@link org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry#objectCodec} 调用已登记的对象格式一次，
     * 将得到的字节按序分段，每次传输使用新 ID。
     */
    Iterable<Part> split(DataObject object);

    /**
     * 在分配前检查对象及传输限额，接收同一 ID 的乱序分段。未收齐返回 empty。
     * 收齐后核对总长度再解码一次，成功或失败均释放本次缓存。
     * 非法序号、重复段、元数据冲突或超限时丢弃该次传输并抛出 IllegalArgumentException。
     */
    Optional<DataObject> accept(Part part);

    /** 由网络层定期调用，按本地单调时间释放超时传输，返回清理的传输数。 */
    int expire();

    /** 断开连接时释放全部在途数据。可重复关闭，关闭后不能再收发。 */
    @Override
    void close();
}
