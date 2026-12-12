package org.blackhuhu.commandsystem.subsystem.database.lua_code_library;

import com.google.common.base.Utf8;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/** 同一调用内按指令出现次序匹配。重跑必须匹配原文，不能把旧回执交给新指令。 */
final class LuaCommandLog {
    // null 表示请求已登记、结果尚不确定。重启后没有依据判定该请求未生效，禁止自动补发。
    record Step(String input, DataObject reply) {
        Step { Objects.requireNonNull(input); }
    }

    private final DataObjectCodec codec;
    private final Runnable changed;
    private final List<Step> steps;
    private int cursor;
    private long bytes;

    LuaCommandLog(DataObjectCodec codec, Runnable changed, List<Step> saved) {
        this.codec = codec;
        this.changed = changed;
        steps = new ArrayList<>(saved);
        for (var step : saved) {
            bytes += Utf8.encodedLength(step.input());
            if (step.reply() != null) bytes += codec.encode(step.reply()).length;
        }
    }

    synchronized List<Step> snapshot() { return List.copyOf(steps); }

    CompletionStage<DataObject> execute(String input, Supplier<CompletionStage<DataObject>> dispatch) {
        final int index;
        synchronized (this) {
            if (cursor < steps.size()) {
                var saved = steps.get(cursor);
                if (!saved.input().equals(input)) throw new IllegalStateException("重跑指令与存档不一致，步骤 " + (cursor + 1));
                if (saved.reply() == null) throw new IllegalStateException("存档指令结果未知，拒绝重复提交，步骤 " + (cursor + 1));
                cursor++;
                return CompletableFuture.completedFuture(saved.reply());
            }
            int size = Utf8.encodedLength(input);
            // 已发出的最后一条指令必须能记录回执。达到限额时只拒绝下一次提交。
            if (steps.size() >= codec.limits().elements() || bytes + size > codec.limits().objectBytes()) {
                throw new IllegalStateException("Lua 调用的指令记录超限");
            }
            index = cursor++;
            steps.add(new Step(input, null));
            bytes += size;
            changed.run();
        }
        // 已超时或取消的帧可能永远收不到回包，不能让外部阶段长期持有账号记录。
        var reference = new WeakReference<>(this);
        return dispatch.get().thenApply(reply -> {
            var log = reference.get();
            if (log != null) log.complete(index, Objects.requireNonNull(reply));
            return reply;
        });
    }

    private synchronized void complete(int index, DataObject reply) {
        bytes += codec.encode(reply).length;
        steps.set(index, new Step(steps.get(index).input(), reply));
        changed.run();
    }
}
