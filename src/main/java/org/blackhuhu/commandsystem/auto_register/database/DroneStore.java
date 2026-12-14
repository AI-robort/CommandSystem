package org.blackhuhu.commandsystem.auto_register.database;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.drone.DroneState;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** 只保存一架无人机的不可变视角快照。新会话不接受上一架无人机的迟到更新。 */
@Version("1.0.0")
@RegisterDatabase(key = DroneState.KEY, side = Side.CLIENT)
public final class DroneStore implements DroneState {
    private volatile Snapshot state;

    @Override public Optional<Snapshot> current() { return Optional.ofNullable(state); }

    @Override public synchronized void open(Snapshot initial) {
        if (state != null) throw new IllegalStateException("无人机已有绑定");
        state = Objects.requireNonNull(initial);
    }

    @Override public synchronized boolean update(Snapshot next) {
        if (state == null || !state.id().equals(next.id()) || !state.packKey().equals(next.packKey())) return false;
        state = next;
        return true;
    }

    @Override public synchronized void clear(UUID id) {
        if (state != null && state.id().equals(id)) state = null;
    }

    @Override public void init(DataObject initial) {}
    @Override public synchronized void saveOnRelease() { state = null; }
    @Override public boolean has(String key, Class<?> type, Class<?>... also) { return false; }
    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... also) { return Optional.empty(); }
    @Override public boolean release(String key) { return false; }
}
