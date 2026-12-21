package org.blackhuhu.commandsystem.api.subsystem.file_save;

/**
 * 文件注册类可选实现。每轮资源就绪后，只对本端选版胜出的注册项调用一次。
 * 回调使用独立的无参实例，不依赖玩家、账号上下文、attach 或 init。
 * 同步声明本模块的默认文件，返回后不能继续使用写入器。
 */
@FunctionalInterface
public interface Config {
    void create(ConfigWriter writer);
}
