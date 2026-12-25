package org.blackhuhu.commandsystem.backend.command;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.network.command.CommandSession;
import org.jetbrains.annotations.ApiStatus;

import java.lang.ref.WeakReference;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;

import static org.blackhuhu.commandsystem.backend.command.CommandResults.reject;

/** 单次调用携带的来源。只在执行 Java 方法、Lua 片段或交付对应阶段时临时绑定到线程。 */
@ApiStatus.Internal
public final class CommandScope {
    private static final ThreadLocal<CommandScope> ACTIVE = new ThreadLocal<>();
    public static final CommandScope UNBOUND = new CommandScope(null, null, null, () -> false);

    private final CommandDispatcher owner;
    private final WeakReference<CommandSession> connection;
    private final CommandFrameImpl parent;
    private final BooleanSupplier permitted;

    private CommandScope(CommandDispatcher owner, CommandSession connection, CommandFrameImpl parent,
                         BooleanSupplier permitted) {
        this.owner = owner;
        this.connection = connection == null ? null : new WeakReference<>(connection);
        this.parent = parent;
        this.permitted = permitted;
    }

    static boolean active() { return ACTIVE.get() != null; }

    /** 本地服务在指令内调用时保留父帧和权限。玩家上下文不能借本端服务重新取得系统身份。 */
    public static CompletionStage<DataObject> systemCommand(CommandDispatcher owner, String input) {
        var source = ACTIVE.get();
        if (source == null) return owner.execute(new CallIdentity.SystemIdentity() {}, input);
        if (source.owner != owner || source.connection != null) return reject("FORBIDDEN");
        BooleanSupplier permitted = source.permitted == null ? () -> true : source.permitted;
        if (!permitted.getAsBoolean()) return reject("REAPPLY");
        return source.parent == null ? owner.start(null, input, permitted) : source.parent.call(input, permitted);
    }

    static CommandScope command(CommandDispatcher owner, CommandSession session, CommandFrameImpl frame) {
        return new CommandScope(owner, session, frame, null);
    }

    static CommandScope signer(CommandDispatcher owner, CommandSession session) {
        return new CommandScope(owner, session, null, null);
    }

    /** 签发视图只固定原会话。每次 ref.call 才确定父帧和本次调用的有效期。 */
    public CommandScope script(BooleanSupplier permitted) {
        if (owner == null) return UNBOUND;
        var session = connection == null ? null : connection.get();
        if (connection != null && session == null) return UNBOUND;
        var source = ACTIVE.get();
        if (source == null) return new CommandScope(owner, session, null, permitted);
        // 不允许指令通过换 Ref 改投别的玩家、切换系统身份或重新建立根指令。
        if (source.owner != owner || (source.connection == null ? session != null
                : session == null || source.connection.get() != session)) return UNBOUND;
        return new CommandScope(owner, session, source.parent, source.permitted == null
                ? permitted : () -> source.permitted.getAsBoolean() && permitted.getAsBoolean());
    }

    public Binding enter() {
        var previous = ACTIVE.get();
        ACTIVE.set(this);
        return new Binding(previous);
    }

    public static final class Binding implements AutoCloseable {
        private final CommandScope previous;
        private Binding(CommandScope previous) { this.previous = previous; }
        @Override public void close() {
            if (previous == null) ACTIVE.remove();
            else ACTIVE.set(previous);
        }
    }

    /** 将指令内的异步取柄、子调用和 Lua 结果交回原指令上下文，避免线程切换使子调用丢失归属。 */
    public static <T> CompletionStage<T> follow(CompletionStage<T> result) {
        var source = ACTIVE.get();
        return source == null ? result : new CommandStage<>(source, result);
    }

    /** 脚本只交付指令字符串，不接收身份、帧、调用端或网络连接。 */
    public static CompletionStage<DataObject> exec(String input) {
        var context = ACTIVE.get();
        if (context == null || context.owner == null || context.permitted == null) return reject("FORBIDDEN");
        if (!context.permitted.getAsBoolean()) return reject("REAPPLY");
        var session = context.connection == null ? null : context.connection.get();
        if (context.connection != null && session == null) return reject("DISCONNECTED");
        var result = context.parent != null ? context.parent.call(input, context.permitted)
                : context.owner.start(session, input, context.permitted);
        // 命令可能稍后才完成。等待者取消后，签发者不应再被未完成的指令长期持有。
        var authorization = new WeakReference<>(context.permitted);
        return result.thenApply(reply -> {
            var permission = authorization.get();
            return permission != null && permission.getAsBoolean() ? reply : CommandResults.error("REAPPLY");
        });
    }
}
