## 项目必守规则

开始相关工作前核对以下规则，交付前逐条检查实际结果。

- `zzz_read_only_interface` 及其子目录由用户维护，禁止修改其中的文件。测试可通过这些对外接口调用功能。
- 用户在 `.codex/config.toml` 的 `[permissions.commandsystem.filesystem.":workspace_roots"]` 中设为 `"read"` 的路径同样只读，包含今后新增的子目录和文件。不得通过移动、删除上级目录或申请提权绕过保护。
- 数据库内部接口放在 `org.blackhuhu.commandsystem.api.database`，具体实现放在 `org.blackhuhu.commandsystem.database`。
- 所有文件监听统一使用随逻辑客户端、逻辑服务端各自生命周期启停的公共文件监听服务。各模块不得自行创建文件监听线程。
- 公共文件监听服务只接收文件路径和外部持有的 `DirtyMarkTransfer`。服务弱引用脏标记，确认文件变化后调用 `markDirty()`，标记被回收后自动解除对应监听。
