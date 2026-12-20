# 只读接口保护

编辑项目的 [`.codex/config.toml`](../../.codex/config.toml)。在 `[permissions.commandsystem.filesystem.":workspace_roots"]` 下为每个只读目录或文件添加一行，放在下一个表头之前。

```toml
"src/main/java/org/blackhuhu/commandsystem/api/database/table/read_only_interface" = "read"
"src/main/java/org/blackhuhu/commandsystem/api/database/handle/read_only_interface" = "read"
```

路径相对于项目根目录，使用 `/`，无需写 `/**`。目录下所有层级和新文件都受保护。仅有同名、未列出的其他目录仍可写。建议先建好目录再启用保护。

## 启用

1. 在 Codex 打开本仓库根目录，确认项目受信任，并使用 `commandsystem` 权限配置。
2. 在桌面端「设置 → Hooks」或 CLI 的 `/hooks` 中，核对并信任 `readonly-guard@commandsystem-local` 的 `PreToolUse` 和 `PermissionRequest`。钩子需要本机 Python 3.11 或更高版本。更新插件后如提示重新审查，请检查新脚本。
3. 更改路径后重新打开项目并新建会话，确保沙箱使用新配置。钩子每次运行都会读取路径清单。

## 保护范围

[Codex 文件系统权限](https://learn.chatgpt.com/docs/permissions)将指定目录设为沙箱只读。项目插件通过[工具调用前钩子](https://learn.chatgpt.com/docs/hooks)检查补丁、常见命令、结构化文件操作和权限申请，命中时拒绝整次调用。批量修改请把受保护路径排除在外。整棵工作树的替换操作可能被保守拦截。

这套保护只针对本地 Codex 工作流。编辑器中的人工操作照常进行。未信任的钩子不会运行。旧式沙箱选项、全权限模式或获准的沙箱外命令可能不执行上述权限配置。钩子不能完整解析任意脚本、交互式输入或独立的外部工具，不能充当系统级文件锁。

## 自检

从项目根目录运行 `python -X utf8 -B plugins/readonly-guard/tests/test_guard.py`。测试使用独立临时项目和模拟工具输入，覆盖多路径、补丁、移动、删除、硬链接、目录联接和正常读取。Windows 需要允许在临时目录创建硬链接和目录联接。
