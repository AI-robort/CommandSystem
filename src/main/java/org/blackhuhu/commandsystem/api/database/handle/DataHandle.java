package org.blackhuhu.commandsystem.api.database.handle;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.bridge.PermissionBridge;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletionStage;

/**
 * 一次句柄申请的结果。签发时同步返回句柄，调用其中的数据桥时才按需加载数据。
 * 可通过 {@link #key()} 查看申请状态，通过 {@link #getBridges()} 查看获准的操作。
 */
public interface DataHandle {
    /** 句柄申请失败时，{@link #key()} 返回的错误标识。 */
    String errorKey = "error";

    /**
     * 返回本次申请获准使用的数据桥。映射的键由句柄的业务协议约定，例如 {@code "profile"}。
     * 部分获准时只包含获准的桥，申请被拒绝时映射为空。
     */
    Map<String, PermissionBridge> getBridges();

    /**
     * 按操作键调用对应的权限桥。桥会复核权限，并在需要时异步等待数据存储实例初始化。
     *
     * @param key {@link #getBridges()} 中的操作键，与申请句柄时使用的注册键用途不同
     * @param data 本次调用的参数，支持无参调用的桥可传 {@code null}
     * @return 本次调用的异步结果，业务失败时结果中包含错误码
     */
    CompletionStage<DataObject> get(String key, DataObject data);

    /** 返回句柄申请的状态码。成功时为 {@code "200"}，失败时为 {@link #errorKey}。 */
    Optional<String> key();
}
