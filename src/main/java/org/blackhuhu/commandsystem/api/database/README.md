# 数据库

[DatabaseRegistry](DatabaseRegistry.java) 管理当前逻辑端的数据存储、读取入口和内存缓存。数据库初始化只更新业务模块的初始化数据。客户端和集成服务端各自装配注册表，服务端按账号隔离实例与缓存。

## 注册与读取

1. 用 [RegisterDatabase](RegisterDatabase.java) 声明存储键和归属端。注册桥按端和键选择版本，首次访问时才构造存储实例。
2. 用 [DataGetter](DataGetter.java) 声明存储内的查询模板。读取键由存储键、冒号和具体查询键组成。比如 `role:42/health` 命中 `role` 的 `<id>/health` 后，执行端将字符串 `42` 绑定到参数 `id`。若请求已含同名参数，拒绝读取。
3. 读取方法接收 `DataObject`，返回 `DataObject` 或 `CompletionStage<DataObject>`。需要监听的查询增加 [DirtyMarkTransfer](DirtyMarkTransfer.java) 末参。数据源在变更提交后置脏，调用方负责置净和刷新。

存储类声明 `COMMON` 时两端各自创建实例。查询方法声明 `COMMON` 时由客户端转发给服务端执行，服务端按真实连接和账号绑定核验权限。切换账号或断开连接后，旧请求和订阅不能转交给新的绑定。

## 句柄与授权

已绑定的数据库入口通过 `identity()` 提供[数据库身份证](identity/DatabaseIdentity.java)。调用方用 `database.open(identity, key, request)` 申请本人数据的句柄。数据库核验身份和账号归属后，才调用 [RegisterDataHandle](bridge/RegisterDataHandle.java) 登记的签发方法。签发键与查询键独立，具体用法见[数据句柄与桥协议](bridge/README.md)。

## 缓存与烘焙

通过 `database.cache()` 获取当前范围的 [Cache](cache/Cache.java)。原始快照按来源对象和版本戳复用，成品还须匹配烘焙器实例。同版并发请求共享计算，缓存随存储范围释放。可选的 `Cache.KeyedSource` 只提供进度归类所需的业务键。

存储可用 [Bake](cache/Bake.java) 标注签名为 `CompletionStage<Void> prepare(Cache cache)` 的实例方法。第二阶段将胜出类的烘焙方法按端和存储键登记到独立的 [BakeRegistry](../../database/BakeRegistry.java)。首次初始化成功后，数据库按清单在后台调度这些方法。手工注册的存储没有预先扫描的清单，首次使用时才解析烘焙方法。读取和预热共享内存结果，释放后重建的实例会重新调度。通过 `bakeProgress(moduleKey)` 查询当前模块的进度。
