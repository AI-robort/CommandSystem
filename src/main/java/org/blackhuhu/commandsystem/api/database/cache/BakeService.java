package org.blackhuhu.commandsystem.api.database.cache;

import java.util.concurrent.CompletionStage;

/** 通过本端系统账号预热已登记的无参读取桥。 */
public interface BakeService {
    CompletionStage<Void> bake();
}
