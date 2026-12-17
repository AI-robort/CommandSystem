# 数据库

[DatabaseRegistry](DatabaseRegistry.java) 管理当前逻辑端的数据存储、读取入口和内存缓存。数据库初始化只更新业务模块的初始化数据。客户端和集成服务端各自装配注册表，服务端按账号隔离实例与缓存。

## 注册与读取

1. 用 [RegisterDatabase](RegisterDatabase.java) 声明存储键和归属端。注册桥按端和键选择版本，首次访问时才构造存储实例。
2. 用 [DataGetter](DataGetter.java) 声明存储内的查询模板。读取键由存储键、冒号和具体查询键组成。比如 `role:42/health` 命中 `role` 的 `<id>/health` 后，执行端将字符串 `42` 绑定到参数 `id`。若请求已含同名参数，拒绝读取。
3. 读取方法接收 `DataObject`，返回 `DataObject` 或 `CompletionStage<DataObject>`。需要监听的查询增加 [DirtyMarkTransfer](DirtyMarkTransfer.java) 末参。数据源在变更提交后置脏，调用方负责置净和刷新。

存储类声明 `COMMON` 时两端各自创建实例。查询方法声明 `COMMON` 时由客户端转发给服务端执行，服务端按真实连接和账号绑定核验权限。切换账号或断开连接后，旧请求和订阅不能转交给新的绑定。

## 句柄与授权

[RegisterDataHandle](bridge/RegisterDataHandle.java) 登记句柄签发方法。调用方通过 [DataHandle.Access](bridge/DataHandle.java) 申请授权范围内的操作。签发键与查询键独立，逐次授权和失效条件见[数据句柄和桥接方法](bridge/README.md)。

## 缓存与烘焙

通过 `database.cache()` 获取当前范围的 [Cache](cache/Cache.java)。原始快照按来源对象和版本戳复用，成品还须匹配烘焙器实例。同版并发请求共享计算，缓存随存储范围释放。可选的 `Cache.KeyedSource` 只提供进度归类所需的业务键。

存储可用 [Bake](cache/Bake.java) 标注签名为 `CompletionStage<Void> prepare(Cache cache)` 的实例方法。首次初始化成功后，数据库在后台调度这些方法。读取和预热共享内存结果，释放后重建的实例会重新调度。通过 `bakeProgress(moduleKey)` 查询当前模块的进度。
