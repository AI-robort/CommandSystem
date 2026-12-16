# GuiVM 按入口键装配界面

H 键页面和无人机都通过逻辑键打开。GUI 后端通过 [Build](../../database/command_system/build_config/README.md) 主动查 `gui` 键，读取配置并按需构建文件网。GuiVM 从渲染缓存接收成品。GUI 配置文件可以叫 `gui.json`、`panel.json` 或其他 JSON 文件名。

## Screen 如何打开

宿主提供 [GuiRegistry.Configured](../GuiRegistry.java) 视图，默认查本地项目。无人机宿主事先取得已选包视图。Screen 只需传入入口键和可选初值。

```java
GuiVM.Configured selector = gui.create("selector");
GuiVM.Configured test = gui.create("test", initial);

var packGui = gui.forScope(Build.Scope.CONTROL_PACK);
GuiVM.Configured drone = packGui.create(DroneView.GUI, initial);
```

- `create(String)` 使用空初值。H 键页面可通过第二个重载传入 `shortcut`，无人机传入 `pack`、`x`、`y`、`z`。初值由宿主提供，不能覆盖入口或授予权限。
- 两种范围彼此隔离，`selector` 和 `test` 不依赖选包。`DroneView.GUI` 为 `drone`。缺失、不合法、未授权或尚未选包时不得跨范围回退，也不得将入口键重新解释成文件路径。
- 在客户端渲染线程创建，[GuiVM.Configured](../GuiVM.java) 立即返回。通过 [RenderCache.Provider](../../database/cache/RenderCache.java) 绑定后端提供的渲染缓存并异步取得静态配置，渲染线程创建和发布各层。`ready()` 报告首版结果，不能阻塞等待。无人机另需等观察区块就绪。
- [GuiSource.Keyed](GuiSource.java) 的 `scope()` 和 `entryKey()` 在本次打开期间固定。`entryPath()` 反映实际发布的配置路径。打开同一键两次也有各自的界面 ID、初值、渲染层、输入和监听。
- 缩放窗口或临时遮挡不重建界面。宿主结束使用时调用 `close()`。程序直接指定层的 `create(List<String>, DataObject)` 保留原有参数协议。

## 无人机示例

假设包根 `build.json` 的 `client_build.gui.drone` 为 `ui/panel.json`，下列内容放在该包的 `ui/panel.json`。只在选择 HTML 层时需要 HTML 文件。

```json
{
  "import": { "main": "pages/main.html" },
  "layers": [
    { "key": "html", "data": { "page": "main" } }
  ],
  "keybindings": {
    "command_system:html.onclick": [
      { "key": "MouseLeft", "state": "short" }
    ]
  }
}
```

GUI 后端通过 `build.read("gui", "drone")` 取得路径与参数，主动请求文件网持有此入口。文件网从 `controlPack:ui/panel.json` 发现 `pages/main.html`，解析为 `controlPack:ui/pages/main.html`。页面继续用自己的 import 加载 CSS、Lua 和子模板。这里只改 `import.main` 就能修改页面来源，`data.page` 仍为 `main`。

## H 键选包页

本地 `client_build.gui.selector` 指向 `CustomGuiSetting:gui.json` 时，入口在 `config/command_system/custom_gui_setting/gui.json`。示例只使用默认输入。

```json
{
  "import": { "main": "main.html" },
  "layers": [
    { "key": "html", "data": { "page": "main" } }
  ]
}
```

默认页面安装时如果为了保留旧文字演示而选择 `packs.html`，只改新建配置的 `import.main`，保留用户已有的构建文件、界面和绑定。

## 配置与工厂

| 字段 | 契约 |
|---|---|
| `import` | 可选对象，别名映射到原始引用。只有这里的值会形成依赖，由 [JsonFile](../../sub_system/file_web/JsonFile.java) 与文件网统一处理 |
| `layers` | 必填的有序数组，允许为空。每项单独声明一层 |
| `layers[i].key` | 非空白、区分大小写且不重复。未注册的层使本次装配失败 |
| `layers[i].data` | 可选的本层对象，省略时为空。HTML 的 `page` 填直接导入的别名，禁止传入路径 |
| `keybindings` | 可选的有序对象，省略或为空时保留默认输入。行为名含点号时不拆分，见[输入协议](../input/README.md) |

拒绝重复字段、错误类型或用 `null` 占位。静态 [GuiConfig](GuiConfig.java) 保存层、按键表和导入别名对应的只读成品快照。每份快照包含实际来源和成品数据，只有 GUI 后端负责文件读取。工厂按 [RegisterRenderLayer.order](../RegisterRenderLayer.java) 从小到大构造，同序号保持数组顺序。由底向顶绘制，输入只交给最上方的激活层。

`RenderLayer.Factory.create` 只收到本层配置和界面上下文。HTML 工厂调用 [RenderContext.Configured](../RenderContext.java) 的 `imported(data.getString("page"), CompiledFile.class)` 取得本版已编译的页面。文件与依赖由 GUI 后端持有，工厂不自行打开路径或查询文件网。缺少别名、类型不符或越界均拒绝本次装配。`initial()` 返回本次业务快照，不进入共享配置缓存。

## 热更新与释放

1. 只改 `build.json` 中 `test` 的值时，已打开的测试界面在后台准备新文件图。`selector` 和其他无关入口不更新。保留原 GuiVM、界面 ID 和初值，准备期间旧画面继续渲染和处理输入。
2. 只改按键表时保留原层、页面状态和 Lua Ref。同序号重排只调整顺序。判断层能否复用时还要核对其使用的别名、实际目标身份和授权范围。只改 HTML、CSS 或 Lua 内容仍走原有增量更新。
3. 新增、替换的层先绑定隔离视图。需要异步准备的层通过 `RenderLayer.Preparing.ready()` 报告结果，不能依赖首次绘制。成功后复核入口与文件版本，在两次渲染或输入分发之间整体发布路径、层、命中关系和按键表。撤销受影响的捕获和手势，旧操作至多收到一次 `CANCEL`，旧键松开不得触发新行为。
4. 成功后按逆序释放被替换或移除的层。失败时关闭本轮新建的层，调用 `RenderCache.discard` 归还候选，将原因保存在 `lastError()`。`configuration()` 和 `entryPath()` 仍指向上次成功的版本，修复后可以再次更新。绑定失效直接关闭，不能继续显示旧账号或旧包数据。关闭后所有迟到结果失效。
