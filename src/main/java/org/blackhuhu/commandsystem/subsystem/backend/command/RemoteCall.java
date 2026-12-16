package org.blackhuhu.commandsystem.subsystem.backend.command;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandMessage.Reply;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandMessage.Request;
import org.blackhuhu.commandsystem.util.data_object.DataObjectContents;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/** 已受理的单次网络调用。只保留校验依据和冻结回执，不保留执行中的指令帧。 */
final class RemoteCall {
    final CommandLink channel;
    final Request request;
    final long started = System.nanoTime();
    final long revision;
    final List<BooleanSupplier> checks = new ArrayList<>();
    Reply reply;
    int bytes;
    private DataObject prepared;

    RemoteCall(CommandLink channel, Request request, long revision) {
        this.channel = channel;
        this.request = request;
        this.revision = revision;
    }

    void dropResult() {
        prepared = null;
        reply = null;
    }

    boolean canRun() {
        return channel.accepted(request) == this && channel.publicEntry(request.routeId());
    }

    boolean visible() {
        if (!channel.live() || !channel.publicEntry(request.routeId())) return false;
        try {
            for (var check : checks) if (!check.getAsBoolean()) return false;
            return true;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    /** 同步结果在 commit 之前连同外层协议一起试编码。 */
    DataObject prepare(DataObject data) {
        if (data == prepared) return prepared;
        var frozen = DataObjectContents.readOnly(CommandResults.forwarded(data));
        int length = channel.encodedLength(new Reply(request.sessionId(), request.requestId(),
                request.subscriptionId(), revision, frozen));
        bytes = length + request.input().length() * 2;
        prepared = frozen;
        return frozen;
    }
}
