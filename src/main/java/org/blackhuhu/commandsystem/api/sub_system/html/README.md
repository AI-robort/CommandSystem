# HTML 接口索引

当前阶段只整理接口、注册注解、数据类型与契约。页面装配、文件节点工厂、解析、编译、更新、排布、输入分发和绘制均未接入运行时。

## GuiVM 如何装入 HTML

同一个 `html` 键在三张已有的注册表中分别表示共享能力、层工厂和业务数据。只有创建时选择了这一层的界面才有对应的页面和数据记录。

| 注册位置 | 声明 | 归属 |
|---|---|---|
| [GuiRegistry](../../gui_vm/GuiRegistry.java) 的直属子模块 | [RegisterGuiModule](../../gui_vm/RegisterGuiModule.java) → [HtmlRegistry](HtmlRegistry.java) | HTML 模块直接承接 [HtmlRegister](register/HtmlRegister.java) 的全部登记和查询 |
| GuiVM 的渲染层 | [RegisterRenderLayer](../../gui_vm/RegisterRenderLayer.java) → [HtmlPage.Factory](HtmlPage.java) | 每次创建界面时独立装入页面，从 `html.path` 取得文件入口，从 `html.data` 取得可选的初始业务快照 |
| 客户端数据库 | [RegisterDatabase](../../database/RegisterDatabase.java) → [RenderLayerStore](../../gui_vm/RenderLayerStore.java) | 层键选择存储，`guiVmId` 选择该层中属于本次界面的记录 |

创建时先按已登记的 `order` 从小到大排序，同序号按调用方传入列表的先后顺序构造和绘制。比如 `base=0`、`popup=10`、`html=10`，传入 `[popup, base, html]`，所得顺序为 `[base, popup, html]`。输入只交给最上方的激活层，关闭时逆序释放。

界面 A 的 HTML 层可经 [RenderContext.execute](../../gui_vm/RenderContext.java) 或所属 Lua Ref 的 `command.exec` 发出弹窗指令。后端向 [Command](../../backend/Command.java) 处理方法隐式注入 A 的原始上下文。处理方法按弹窗层的键取客户端存储，使用该上下文提交快照。存储校验 A 仍有效、已装入弹窗层且记录身份匹配，提交成功后通知该层的脏标记。即使 B 正在前台，A 的指令也只影响 A。

层构造时绑定初始数据，全部层成功后才开放跨层访问。构造回滚或界面关闭时先使上下文失效，再按原上下文解除绑定。旧编号即使再次分配，也不能用它续写或删除新界面的记录。组件显示请求、来源和快照原有的字符串 `vmKey()` 统一改用 `int guiVmId()`。

## HTML 模块怎样管理下属注册

客户端从 GUI 注册表取一次 HTML 模块，组件、CSS 属性和事件都在这个模块上查询。层工厂和每个页面共用冻结后的注册结果，页面实例各自持有调用入口和业务状态。

```java
HtmlRegistry html = gui.get(HtmlRegistry.KEY, HtmlRegistry.class).orElseThrow();
Component text = html.component("text");
CssProperty color = html.renderPass("color");
HtmlRegister.Registration click = html.registration(HtmlRegister.Domain.EVENT, "onclick");
```

注册阶段先登记各域胜出的元数据与工厂，再调用 `freeze()`。解析和编译接收同一份 `HtmlRegister`。解析事件形参、查询分域边界和生成布局计划时只读元数据，避免为每个文件提前创建组件或渲染器。

## 组件事件怎样进入 Lua

例如 `onclick` 登记了形参 `x`、`y`，组件声明为 `onclick="selectAt(x, y)"`。假设 [MarkPool](../../../util/infrastructure/MarkPool.java) 为这次声明分配了 42，编译器会在本文件的 Lua 原文后追加以下函数。

```lua
_ENV["42"] = function(x, y, ...)
    selectAt(x, y)
end
```

1. [LuaEventSource](file/scope/LuaEventSource.java) 持有编号、事件键、形参顺序和函数体。模板节点和文件列表共享同一个声明，别名不会造成重复注入。编号在声明存活期间唯一，释放后可复用。
2. [CompiledFile.luaInput()](file/CompiledFile.java) 一起交付合成源码和 Lua 导入别名。没有 `<lua>` 时从空文本开始，磁盘原文保持不变。编译失败时继续使用上次成功发布的代码页与事件表。
3. [PageLua.bind](tree/page/PageLua.java) 在装载时为每个作用域创建 [HtmlLua](tree/page/HtmlLua.java)。运行期通过 `root.lua().call(event, args)` 提交内联事件，通过 `root.lua().call("refresh")` 调用本页函数，通过 `root.lua().call(List.of("helper"), "refresh")` 调用已导入的函数。
4. 调用入口核对事件对象和当前文件快照，按编译时的形参顺序取数。未提供的参数保留 nil 位置，输入快照放在第一个变参。返回 [LuaFrame](../lua/lua_executor/LuaFrame.java) 后，分发线程继续处理输入，无须等脚本执行结束。
5. 兼容换版保留私有数据。已接收的帧沿用提交时的版本，新帧只接受当前快照中的事件。页面解绑时关闭全部作用域的入口，其他界面和本端共用的 Lua 核心继续运行。

## 双缓冲渲染树和三个帧

数据库读取文件并监听变化。文件网沿依赖图读取和解析文件，发布模板、CSS、Lua 等分类结果。运行时按 GuiVM 持有页面和渲染树。三个帧都属于这一层，绘制时没有文件读取或解析工作。

每页独占一份 [RenderTreeBuffer](tree/RenderTreeBuffer.java)。`View.current()` 是已发布树，`begin()` 返回的 `Pending` 只属于本次后台任务。首次打开还没有当前树，客户端照常创建渲染帧，用 `drawLoading()` 显示进度。总工作量未知时展示不定进度。已有页面热更新期间继续绘制和操作原页面。

| 页面帧 | 何时创建 | 数据和交接 |
|---|---|---|
| [RenderFrame](tree/render/RenderFrame.java) | 每次绘制 | 页面通过 `acquire()` 固定一次视图。绘制槽使用本版的值快照、几何和共享方法引用。整帧结束后归还视图 |
| [HtmlUpdateFrame](tree/update/HtmlUpdateFrame.java) | 首次装载或取到一批待同步工作 | [Diff](diff/Diff.java) 对照只读基准树，将变化写入候选树。只改变颜色等纯绘制内容时可复用旧几何，直接封存候选 |
| [HtmlLayoutFrame](tree/update/HtmlLayoutFrame.java) | 首次装载或布局输入失效 | 更新帧的 `complete()` 交出同一批候选树。[HtmlLayoutPass](tree/update/HtmlLayoutPass.java) 处理整页几何，再由排布帧的 `complete()` 封存 |

后台封存与前台发布分开。只有客户端帧间的 `publishReady()` 能切换整页版本。节点、样式、几何、命中区域和事件入口同时切换。输入分发从命中到提交事件都使用同一版。失败、取消或迟到的候选不能覆盖当前树，新增通知留给下一批。旧树在最后一份视图归还后才可释放或复用。

一次更新只改 [RenderRoot.Draft](tree/RenderRoot.java) 和 [RenderNode.Draft](tree/RenderNode.java)。例如 100 个文字节点使用同一个绘制键，注册表只保留一个 [RenderMethod](tree/render/RenderMethod.java) 实例。各节点的 [RenderSlot](tree/render/RenderSlot.java) 保存该实例的引用和 [ValueSource.Snapshot](tree/data/ValueSource.java)，每个节点的内容、有效样式和几何可独立变化。

原 `HtmlDataFrame` 的同步与测量职责归入更新帧，更新驱动为 `Diff.update(frame)`。[LayoutFrame](layout/LayoutFrame.java) 表示布局引擎内部单个盒子的栈帧。外部通过 `HtmlPage.acquire()` 取得视图并在使用后归还，取代旧的 `HtmlPage.root()`、`treeLock()` 和 `ready()` 读取方式。

## 逻辑身份与写时复制

兼容更新从 [Pending.forkRoot()](tree/RenderTreeBuffer.java) 开始，新一版先共用基准树的数据。取得草稿、匹配节点、重新测量和写入相同的值都不会复制节点数据。首次实际改变某一项时才分离该项和必要的祖先引用，同批再次写入沿用候选中已分离的部分。

| 标识 | 用途 |
|---|---|
| [NodeKey](tree/NodeKey.java) | 在同一逻辑父节点下寻找匹配候选。相同的键可以出现多次 |
| [RenderNode.identity()](tree/RenderNode.java) | 识别跨版本延续的节点。候选视图和旧视图可以是不同对象，兼容节点的身份引用保持相同 |
| [RenderRoot.identity()](tree/RenderRoot.java) | 识别逻辑作用域。兼容换版复用同一个 LuaRef 和调用队列，可通过 [HtmlLua.sharesRefWith](tree/page/HtmlLua.java) 核对 |
| [RenderRoot.generation()](tree/RenderRoot.java) | 标识整页的构建版本。切换版本不重新分配仍在使用的逻辑身份 |

例如节点 D 只变了文字颜色。更新帧替换 D 对应的绘制快照及必要的路径引用，保留其他绘制槽、几何和兄弟分支。若文字尺寸变化触发整页排布，仍只替换计算结果有变化的几何。两版界面通过各自的值快照绘制，共用的 Ref 不会把新值写进旧画面。

同一作用域内增删普通节点不会重建它的 Ref。移除后重建的节点不可继承旧身份或迟到通知。新增的作用域、不同的循环实例和不兼容的导入目标各自创建新 Ref。放弃候选或回收旧树时，只释放该版本独占的资源。

## 从哪里看

| 关注点 | 入口 | 契约 |
|---|---|---|
| 页面归属 | [HtmlRegistry](HtmlRegistry.java) 和 [HtmlPage](HtmlPage.java) | 按实际 `RenderContext` 查询页面。提交业务快照和置脏通知不能修改正在绘制的树 |
| 能力注册 | [HtmlRegister](register/HtmlRegister.java) | 区分组件、CSS 属性、绘制、排布、事件、分域、页面载体和错误处理器。元数据查询不创建执行器 |
| 文件输入 | [HtmlParser](file/HtmlParser.java)、[ParsedFile](file/ParsedFile.java)、[HtmlImport](file/HtmlImport.java) | 保留模块原文、参数名单和导入次序。相对路径由[文件网](../file_web/FileWebReader.java)解析 |
| 模板与作用域 | [HtmlCompiler](file/HtmlCompiler.java)、[CompiledFile](file/CompiledFile.java)、[CompiledTree](file/scope/CompiledTree.java) | 文件快照与运行期实例分开。主模板单独保存，内部模板可用位置键或 id 别名查询 |
| 页面与 Lua | [PageLua](tree/page/PageLua.java)、[HtmlLua](tree/page/HtmlLua.java)、[PageVm](tree/page/PageVm.java) | HTML 统一通过作用域的调用入口提交 Lua 帧，Lua 修改页面走带原始来源的后端指令 |
| 更新与布局 | [ReloadForest](tree/update/ReloadForest.java)、[Diff](diff/Diff.java)、[LayoutEngine](layout/LayoutEngine.java) | 通知只登记结构、样式或值更新。更新和必要的排布均完成后才允许切换版本 |
| 绘制与输入 | [RenderRoot](tree/RenderRoot.java)、[RenderNode](tree/RenderNode.java)、[TreeRenderer](tree/render/TreeRenderer.java)、[GuiInputFrame](input/GuiInputFrame.java) | 绘制读取已发布的树和几何。输入使用采样时的快照，节点私有状态不进入共享模板 |
| 生命周期 | [ShutdownManager](tree/resource/ShutdownManager.java)、[ErrorHandler](error/ErrorHandler.java) | 按归属记录关闭操作和错误处理上下文。关闭一个页面不能接管其他页面的资源 |

## 迁移范围

以同级项目 `Command_system` 的 `d6e555b` 为基线。原 `api/html` 的 97 份 Java 源文件包含 82 份类型文件及 15 份包说明。对照公开声明时包含嵌套类型、重载、构造器、注解参数与默认值、枚举常量和记录字段。

- [HtmlFileDetail](file/HtmlFileDetail.java) 与 [CssFileDetail](file/CssFileDetail.java) 来自旧文件网的节点能力接口。HTML 保留模板查询和样式容器查询，文件的持有、读取、刷新和归还仍属于文件网。
- [TemplateTable](file/TemplateTable.java) 保留原有序键表的七个操作。[ClientRenderData](file/component/ClientRenderData.java) 使用所属 GuiVM 的整数键，[ItemCache](item/cache/ItemCache.java) 和 [ItemIndex](item/cache/ItemIndex.java) 保留 HTML 直接依赖的类型和嵌套接口。此处没有迁入世界数据或缓存实现。
- 旧实现类中的四个公开嵌套接口单独提取。原 `GuiInputSession.SampleSource` 对应 [SampleSource](input/SampleSource.java)，`BasicText.Metrics` 对应 [TextMetrics](tree/render/TextMetrics.java)，`SimpleLayoutEngine.Target` 对应 [LayoutTarget](layout/LayoutTarget.java)，`SimpleScroll.Target` 对应 [Scroll.Target](tree/box/Scroll.java)。
- 数据快照、版本戳和弱订阅沿用当前项目的 [DataObject](../../DataObject.java)、[Stamp](../../util/stamp/Stamp.java) 与 [NotificationToken](../lua/lua_notification/NotificationToken.java)。页面使用所属逻辑端的 [LuaRuntime](../lua/lua_runtime/LuaRuntime.java)。同端的页面和 Ref 共用本端核心及工作池。
- 另核对了 `backups/2026-12-12-before-reset/source.zip`。补入 `HtmlPage`、`HtmlRegistry`、`HtmlImport`、`ParsedFile.importDeclarations()`、`Component.Stateful`、`CompiledTree.Node.content()`、`RenderSlot.method()` 和 `HtmlRegister.freeze()`。绘制项沿用 `SlotDraft` 的职责键、方法键与激活条件。

## 需要审阅的版本差异

| 位置 | 当前声明 | 另一版的约定 |
|---|---|---|
| [HtmlRegister](register/HtmlRegister.java) | 旧静态类的 20 个公开入口改成实例接口，查不到时返回 null，登记返回 boolean | 重置前的 10 个查询返回 Optional，按完整描述登记时返回 void |
| [Registration](register/HtmlRegister.java) | 保留老项目的 `since`、`type`、`modId` 及其构造参数顺序 | 重置前按 `type`、`implementationVersion`、`provider` 描述胜出项。能力引入版本和实现版本的含义不同 |
| 事件表 | 编译节点的 `events()` 返回 `Map<String, LuaEventSource>`，运行时节点的 `events()` 返回 `Map<String, EventMethod>` | 重置前这两处都保存函数名字符串 |
| [PageLua](tree/page/PageLua.java) | 保留现有的 `attach(RenderContext)`，补回老项目的 `attach(PageVm)`，共用 `detach()` | 两个来源各只有一个 attach 入口。两种绑定都限定在同一界面 |
| [ScreenSelectorWorld](selector/ScreenSelectorWorld.java) | 保留老项目的资源键 `command_system:selector_overlay` | 当前模组 ID 为 `commandsystem`，资源键是否改名留待确认 |

旧版中负责注册表存储、模板查询、分域判断、实例创建、子节点筛选、输入候选选择和绘制分发的方法只保留契约。数据类型保留不可变约束、兼容构造与值转换。这里的覆盖统计不代表与旧项目的静态调用方式或全部二进制接口兼容。

## 目录与类型

| 目录 | 公开类型 |
|---|---|
| 页面入口 | [HtmlPage](HtmlPage.java)、[HtmlRegistry](HtmlRegistry.java) |
| register | [HtmlRegister](register/HtmlRegister.java)、[RegisterComponent](register/RegisterComponent.java)、[RegisterEvent](register/RegisterEvent.java)、[RegisterLayout](register/RegisterLayout.java)、[RegisterRender](register/RegisterRender.java)、[RegisterRenderPass](register/RegisterRenderPass.java)、[RegisterScope](register/RegisterScope.java) |
| [file](file/package-info.java) | [CompiledFile](file/CompiledFile.java)、[ContentFeature](file/ContentFeature.java)、[ContentNode](file/ContentNode.java)、[CssFileDetail](file/CssFileDetail.java)、[ElementData](file/ElementData.java)、[FileFeatures](file/FileFeatures.java)、[HtmlCompiler](file/HtmlCompiler.java)、[HtmlFileDetail](file/HtmlFileDetail.java)、[HtmlImport](file/HtmlImport.java)、[HtmlParser](file/HtmlParser.java)、[ParsedFile](file/ParsedFile.java)、[ScreenPageSource](file/ScreenPageSource.java)、[TemplateTable](file/TemplateTable.java)、[TextData](file/TextData.java) |
| [file/component](file/component/package-info.java) | [ClientRenderData](file/component/ClientRenderData.java)、[Component](file/component/Component.java)、[ScopeComponent](file/component/ScopeComponent.java) |
| [file/scope](file/scope/package-info.java) | [CompiledTree](file/scope/CompiledTree.java)、[LuaEventSource](file/scope/LuaEventSource.java)、[ScopeMethod](file/scope/ScopeMethod.java) |
| css | [CssCombinator](css/CssCombinator.java)、[CssEngine](css/CssEngine.java)、[CssExecutor](css/CssExecutor.java)、[CssIdentity](css/CssIdentity.java)、[CssParser](css/CssParser.java)、[CssProperty](css/CssProperty.java)、[CssRule](css/CssRule.java)、[CssRuleList](css/CssRuleList.java) |
| [diff](diff/package-info.java) | [Diff](diff/Diff.java)、[LoadRequest](diff/LoadRequest.java) |
| [tree](tree/package-info.java) | [RenderTreeBuffer](tree/RenderTreeBuffer.java)、[NodeKey](tree/NodeKey.java)、[NodeState](tree/NodeState.java)、[RenderNode](tree/RenderNode.java)、[RenderRoot](tree/RenderRoot.java) |
| [tree/page](tree/page/package-info.java) | [HtmlLua](tree/page/HtmlLua.java)、[PageLua](tree/page/PageLua.java)、[PageVm](tree/page/PageVm.java)、[RegisterPageLua](tree/page/RegisterPageLua.java) |
| [tree/box](tree/box/package-info.java) | [ChildBoxes](tree/box/ChildBoxes.java)、[RenderArea](tree/box/RenderArea.java)、[RenderBox](tree/box/RenderBox.java)、[Scroll](tree/box/Scroll.java) |
| [tree/data](tree/data/package-info.java) | [NodeWatch](tree/data/NodeWatch.java)、[ValueSource](tree/data/ValueSource.java) |
| [tree/event](tree/event/package-info.java) | [EventKey](tree/event/EventKey.java)、[EventMethod](tree/event/EventMethod.java) |
| [tree/update](tree/update/package-info.java) | [HtmlUpdateFrame](tree/update/HtmlUpdateFrame.java)、[HtmlLayoutFrame](tree/update/HtmlLayoutFrame.java)、[HtmlLayoutPass](tree/update/HtmlLayoutPass.java)、[HtmlValueResolver](tree/update/HtmlValueResolver.java)、[ReloadForest](tree/update/ReloadForest.java)、[ReloadLevel](tree/update/ReloadLevel.java) |
| [layout](layout/package-info.java) | [LayoutEngine](layout/LayoutEngine.java)、[LayoutFrame](layout/LayoutFrame.java)、[LayoutPhase](layout/LayoutPhase.java)、[LayoutPlan](layout/LayoutPlan.java)、[LayoutStep](layout/LayoutStep.java)、[LayoutTarget](layout/LayoutTarget.java) |
| [tree/render](tree/render/package-info.java) | [CustomRender](tree/render/CustomRender.java)、[RenderCondition](tree/render/RenderCondition.java)、[RenderFrame](tree/render/RenderFrame.java)、[RenderMethod](tree/render/RenderMethod.java)、[RenderPass](tree/render/RenderPass.java)、[RenderSlot](tree/render/RenderSlot.java)、[RenderStack](tree/render/RenderStack.java)、[SlotDraft](tree/render/SlotDraft.java)、[TextMetrics](tree/render/TextMetrics.java)、[TreeRenderer](tree/render/TreeRenderer.java) |
| input | [GuiAction](input/GuiAction.java)、[GuiActionHandler](input/GuiActionHandler.java)、[GuiInputFrame](input/GuiInputFrame.java)、[SampleSource](input/SampleSource.java) |
| menu | [PopupComponent](menu/PopupComponent.java)、[PopupLayer](menu/PopupLayer.java) |
| selector | [ScreenSelectorWorld](selector/ScreenSelectorWorld.java) |
| [item](item/package-info.java) | [ItemSlot](item/ItemSlot.java)、[ItemSlotOverlayRegistry](item/ItemSlotOverlayRegistry.java)、[RegisterItemSlotOverlays](item/RegisterItemSlotOverlays.java) |
| item/cache | [ItemCache](item/cache/ItemCache.java)、[ItemIndex](item/cache/ItemIndex.java) |
| [tree/resource](tree/resource/package-info.java) | [Shutdownable](tree/resource/Shutdownable.java)、[ShutdownContext](tree/resource/ShutdownContext.java)、[ShutdownManager](tree/resource/ShutdownManager.java)、[ShutdownPath](tree/resource/ShutdownPath.java) |
| [error](error/package-info.java) | [ErrorContext](error/ErrorContext.java)、[ErrorHandler](error/ErrorHandler.java)、[RegisterErrorHandler](error/RegisterErrorHandler.java) |
