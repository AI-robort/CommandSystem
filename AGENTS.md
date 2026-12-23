## 项目必守规则

开始相关工作前核对以下规则，交付前逐条检查实际结果。

- `zzz_read_only_interface` 及其子目录由用户维护，禁止修改其中的文件。测试可通过这些对外接口调用功能。
- 用户在 `.codex/config.toml` 的 `[permissions.commandsystem.filesystem.":workspace_roots"]` 中设为 `"read"` 的路径同样只读，包含今后新增的子目录和文件。不得通过移动、删除上级目录或申请提权绕过保护。
- 数据库内部接口放在 `org.blackhuhu.commandsystem.api.database`，具体实现放在 `org.blackhuhu.commandsystem.database`。
- `api/zzz_read_only_interface/database` 下的只读文件是数据库的对外契约，必须按原接口实现并使用，不能另设替代入口绕过它们。
- 数据库面向玩家的功能测试只通过已注册的句柄申请和调用业务操作，使用 `DataHandle.get` 取得结果，脏状态从该句柄获准的桥读取。测试端不得直接调存储、读写账号表或自行包装数据桥。
- 所有模块的注册表声明和注册处理器（包括句柄注册）统一放在 `org.blackhuhu.commandsystem.register_list`，运行时实现留在各自模块。
- 所有文件监听统一使用随逻辑客户端、逻辑服务端各自生命周期启停的公共文件监听服务。各模块不得自行创建文件监听线程。
- 公共文件监听服务只接收文件路径和外部持有的 `DirtyMarkTransfer`。服务弱引用脏标记，确认文件变化后调用 `markDirty()`，标记被回收后自动解除对应监听。
