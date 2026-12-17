package org.blackhuhu.commandsystem.backend.command;

import org.blackhuhu.commandsystem.api.backend.command.CommandFrame;
import org.blackhuhu.commandsystem.api.backend.command.CommandFrameStore;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.database.bridge.BridgeTransaction;
import org.blackhuhu.commandsystem.util.infrastructure.ProducerStamp;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** 每个后端按调用标识管理事务。帧和父子调用关系只由指令系统持有。 */
final class CommandFrameStoreImpl implements CommandFrameStore {
    private final Map<UUID, BridgeTransaction> views = new ConcurrentHashMap<>();
    private final ProducerStamp stamp = new ProducerStamp();

    private record Version(long value) implements Stamp {
        @Override public boolean same(Stamp other) { return other != null && value == other.value(); }
    }

    @Override public Stamp committedStamp() { return new Version(stamp.value()); }

    @Override public BridgeTransaction open(CommandFrame frame) {
        if (!(frame instanceof CommandFrameImpl call) || call.state() != CommandFrame.State.OPEN)
            throw new IllegalStateException("无效的调用帧");
        var origin = call.origin();
        var parent = frame.parentId().map(id -> {
            var owner = views.get(id);
            if (owner == null) throw new IllegalStateException("父帧未打开");
            return owner;
        }).orElse(null);
        var view = new BridgeTransaction(parent, origin.database, call.boundIdentity(), origin::live, frame.readOnly());
        if (views.putIfAbsent(frame.id(), view) != null) throw new IllegalStateException("重复开帧");
        return view;
    }

    private BridgeTransaction owned(CommandFrame frame) {
        var view = views.get(frame.id());
        if (view == null || frame.failure().isPresent()) throw new IllegalStateException("帧已失效");
        return view;
    }

    @Override public void merge(CommandFrame parent, CommandFrame child) {
        owned(parent).absorb(owned(child));
        views.remove(child.id());
    }

    @Override public Stamp commit(CommandFrame frame) throws Exception {
        owned(frame).commit(stamp::now);
        views.remove(frame.id());
        return committedStamp();
    }

    @Override public void discard(CommandFrame frame) {
        var view = views.remove(frame.id());
        if (view != null) view.discard();
    }
}
