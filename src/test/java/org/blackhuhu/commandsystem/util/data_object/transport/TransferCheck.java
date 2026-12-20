package org.blackhuhu.commandsystem.util.data_object.transport;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Limits;
import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromMap;

public final class TransferCheck {
    private TransferCheck() {}

    /** 故意允许错误的元数据和可变数组，模拟来自连接的分段。 */
    private record Input(UUID transferId, int index, int count, int totalBytes, byte[] bytes) implements Part {}

    public static void run(DataCodecRegistry codec) {
        DataObject object = fromMap(codec, Map.of("name", "分段测试")).withLocal("ref", new Object());
        int total = codec.objectCodec().encode(object, codec).length;
        int size = Math.ceilDiv(total, 4);
        Limits limits = new Limits(size, 4, 2, total, 10);
        AtomicLong clock = new AtomicLong();
        try (var single = new DataObjectTransfer(codec, new Limits(total, 1, 1, total, 10))) {
            Part part = split(single, object).getFirst();
            check(part.count() == 1 && single.accept(part).orElseThrow().equals(object.without("ref")));
        }

        var receiver = new DataObjectTransfer(codec, limits, clock::get);
        List<Part> parts = split(receiver, object);
        Part first = parts.getFirst();
        Part second = parts.get(1);
        UUID id = first.transferId();
        check(parts.size() == 4 && first.totalBytes() == total);
        byte[] mutable = first.bytes();
        mutable[0]++;
        check(first.bytes()[0] != mutable[0]);
        Part other = split(receiver, object).getFirst();
        check(!id.equals(other.transferId()));

        // 同一 ID 在两条连接中相互隔离。乱序到达后仍按原下标拼接。
        try (var otherConnection = new DataObjectTransfer(codec, limits, clock::get)) {
            check(otherConnection.accept(first).isEmpty());
            for (int i = parts.size() - 1; i > 0; i--) {
                check(receiver.accept(parts.get(i)).isEmpty());
            }
            DataObject restored = receiver.accept(first).orElseThrow();
            check(restored.get("name").orElseThrow().toJava(String.class).equals("分段测试"));
            check(restored.get("ref").isEmpty());
            check(otherConnection.accept(second).isEmpty());
        }

        byte[] external = first.bytes();
        receiver.accept(new Input(id, 0, 4, total, external));
        external[0]++;
        invalid(() -> receiver.accept(other)); // 已为第一条传输预留全部字节
        receiver.accept(second);
        receiver.accept(parts.get(2));
        check(receiver.accept(parts.getLast()).orElseThrow().equals(object.without("ref")));

        for (Part bad : List.of(first, new Input(id, -1, 4, total, second.bytes()),
                new Input(id, 4, 4, total, second.bytes()), new Input(id, 1, 4, total - 1, second.bytes()),
                new Input(id, 1, 4, total, new byte[size + 1]), new Input(id, 1, 4, total, new byte[0]),
                new Input(id, 1, Integer.MAX_VALUE, Integer.MAX_VALUE, second.bytes()))) {
            check(receiver.accept(first).isEmpty());
            invalid(() -> receiver.accept(bad));
        }
        // 收齐后解码失败也必须释放传输额度。
        receiver.accept(new Input(id, 0, 2, 2, new byte[1]));
        invalid(() -> receiver.accept(new Input(id, 1, 2, 2, new byte[1])));
        check(receiver.accept(other).isEmpty());
        clock.set(9_000_000);
        check(receiver.expire() == 0);
        clock.set(10_000_000);
        check(receiver.expire() == 1 && receiver.expire() == 0);
        receiver.accept(first);
        clock.addAndGet(10_000_000);
        invalid(() -> receiver.accept(second));
        check(receiver.expire() == 0);
        receiver.accept(first);
        receiver.close();
        receiver.close();
        check(receiver.expire() == 0);
        expect(IllegalStateException.class, () -> receiver.split(object));
        expect(IllegalStateException.class, () -> receiver.accept(first));

        try (var limited = new DataObjectTransfer(codec, new Limits(size, 4, 1, 2L * total, 10), clock::get)) {
            limited.accept(first);
            invalid(() -> limited.accept(other));
            check(limited.accept(second).isEmpty());
        }
        try (var tiny = new DataObjectTransfer(codec, new Limits(1, 1, 1, total, 10))) {
            invalid(() -> tiny.split(object));
        }
    }

    private static List<Part> split(DataObjectTransfer transfer, DataObject object) {
        List<Part> result = new ArrayList<>();
        transfer.split(object).forEach(result::add);
        return result;
    }

    private static void check(boolean passed) {
        if (!passed) {
            throw new AssertionError("分段传输检查失败");
        }
    }

    private static void invalid(Runnable action) {
        expect(IllegalArgumentException.class, action);
    }

    private static void expect(Class<? extends RuntimeException> type, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException e) {
            if (type.isInstance(e)) {
                return;
            }
            throw e;
        }
        throw new AssertionError("应抛出 " + type.getSimpleName());
    }
}
