package org.blackhuhu.commandsystem.api.database.handle;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.bridge.PermissionBridge;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletionStage;

/**
 * 《数据库.md》构建依赖图 · 第二批 · 句柄接口及参数类型（{@code contract}）。
 * 表示签发后返回的句柄。该节点依赖身份证方法和数据桥方法，供数据库注册表和第四批句柄实现使用。
 */
public interface DataHandle {

    String errorKey = "";

    Map<String, PermissionBridge> getBridge();

    CompletionStage<DataObject> get(String key, DataObject data);

    //错误码会在这里做,正常是200,错误会返回上面的@errorKey
    Optional<String> key();

}
