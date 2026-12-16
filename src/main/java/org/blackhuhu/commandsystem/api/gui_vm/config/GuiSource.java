package org.blackhuhu.commandsystem.api.gui_vm.config;

import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build;

/** 界面的实际文件来源。宿主按键打开界面，路径只用于观察已完成的解析结果。 */
@FunctionalInterface
public interface GuiSource {
    /**
     * 本视图对应的完整文件键。候选层看到自己的配置路径，GuiVM 只在发布成功后切换。
     * @throws IllegalStateException GuiVM 尚未首次发布，或此视图已经失效
     */
    String entryPath();

    /** 本次打开的稳定身份。来源与键固定，实际文件路径可以随 build.json 变化。 */
    interface Keyed extends GuiSource {
        /** 由宿主选定的入口范围。 */
        Build.Scope scope();

        /** client_build.gui 内的原始键，例如 selector、test 或 drone。 */
        String entryKey();
    }
}
