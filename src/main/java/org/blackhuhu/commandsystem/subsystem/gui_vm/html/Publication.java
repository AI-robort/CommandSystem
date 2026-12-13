package org.blackhuhu.commandsystem.subsystem.gui_vm.html;

import org.blackhuhu.commandsystem.api.sub_system.lua.lua_notification.NotificationToken;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.util.infrastructure.ProducerStamp;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Objects;
import java.util.function.Consumer;

/** 同一文件或模板的各版共用通知源。候选只持有来源，在提交时才更换当前值。 */
public final class Publication<T> {
    private final ArrayList<WeakReference<NotificationToken<T>>> listeners = new ArrayList<>();
    private volatile T current;
    private boolean broadcasting;

    public static Stamp revision() {
        ProducerStamp clock = new ProducerStamp();
        clock.now();
        return new Revision(clock.value());
    }

    public record Revision(long value) implements Stamp {
        @Override public boolean same(Stamp other) { return other != null && value == other.value(); }
    }

    public synchronized NotificationToken<T> subscribe(Consumer<? super T> listener) {
        Objects.requireNonNull(listener);
        NotificationToken<T> token = new NotificationToken<>() {
            public T get() { return current; }
            public void update(T value) { listener.accept(value); }
        };
        listeners.removeIf(ref -> ref.get() == null);
        listeners.add(new WeakReference<>(token));
        return token;
    }

    public synchronized boolean select(T value) {
        if (current == value) return false;
        current = value;
        return true;
    }

    public void broadcast() {
        ArrayList<WeakReference<NotificationToken<T>>> copy;
        T value;
        synchronized (this) {
            if (broadcasting) throw new IllegalStateException("重复广播");
            listeners.removeIf(ref -> ref.get() == null);
            copy = new ArrayList<>(listeners);
            value = current;
            broadcasting = true;
        }
        RuntimeException failure = null;
        try {
            for (var ref : copy) {
                var token = ref.get();
                if (token == null) continue;
                try { token.update(value); }
                catch (RuntimeException problem) {
                    if (failure == null) failure = problem;
                    else if (failure != problem) failure.addSuppressed(problem);
                }
            }
        } finally {
            synchronized (this) { broadcasting = false; }
        }
        if (failure != null) throw failure;
    }
}
