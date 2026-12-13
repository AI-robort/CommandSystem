package org.blackhuhu.commandsystem.subsystem.backend.command;

import org.blackhuhu.commandsystem.api.backend.BackendRegistry;
import org.blackhuhu.commandsystem.util.Side;

/** 需要宿主的模块在首次惰性初始化之后、交付使用之前绑定。同一实例的重复绑定须幂等。 */
public interface BackendBinding {
    void bind(Side side, BackendRegistry backend);
}
