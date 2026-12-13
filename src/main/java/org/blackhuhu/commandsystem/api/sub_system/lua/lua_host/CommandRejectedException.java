package org.blackhuhu.commandsystem.api.sub_system.lua.lua_host;

import java.io.Serial;
import java.util.Objects;

/** Lua 指令宿主可向调用方公开的业务拒绝原因。 */
public final class CommandRejectedException extends Exception {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 创建业务拒绝。
     *
     * @param message 可直接回传调用方的拒绝说明，非 null
     * @throws NullPointerException 拒绝说明为 null
     */
    public CommandRejectedException(String message) {
        super(Objects.requireNonNull(message, "拒绝说明不能为空"));
    }
}
