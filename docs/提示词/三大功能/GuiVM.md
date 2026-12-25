# GuiVM

## 帧入口

GuiVM 从外部接收两种帧。邮箱帧由每个界面在内部管理。

- **渲染帧**用于驱动界面绘制。
- **操作帧**将输入和键封装在一起。GuiVM 将整个操作帧交给当前界面的最上层渲染层。

具体的键映射由[数据库手势解析桥](数据库.md#手势与界面输入)决定。创建界面时可以在初始化数据的 `gestures` 字段传入手势句柄的申请参数，例如 `{"build":"selector"}` 或 `{"path":"custom_gui_setting/operation.json"}`。省略该字段的界面仍可接收已经构造好的操作帧。

### 从输入到操作帧

1. [DashboardScreen](../../../src/main/java/org/blackhuhu/commandsystem/dashboard/DashboardScreen.java) 将前台窗口的按下、松开、拖动和滚轮事件交给本界面的 [GuiInput](../../../src/main/java/org/blackhuhu/commandsystem/gui_vm/GuiInput.java)。开关快捷键和 Esc 由窗口直接处理。
2. GuiVM 独立保存按键集合、目标编号、起点和时间。通过本端 `commandsystem:gestures` 句柄调用 `resolve`，按输入顺序交付异步结果。未匹配的操作不分发。只有最上层会收到操作帧，即使未消费也不会穿透到其他层。
3. 操作帧的 `getKey()` 取解析结果里的 `gesture`。其 `getData()` 带有本次结果、`trigger`、`keys`、`type`、`button`、`x/y`、`startX/startY`、`deltaX/deltaY`、`scrollX/scrollY`、毫秒 `duration`、`phase` 和本界面内的 `operationId`。
4. HTML 从悬停叶节点沿父链检查，顺序为标签的 Lua 操作、排布操作、组件。任一处理器消费后立即结束。命中按可见区域和实际绘制顺序计算。坐标或视图几何改变时重新命中，异步返回时用捕获的稳定编号校验目标。目标已移除或不可见时丢弃旧输入。

默认长按阈值为 500 毫秒，双击窗口为 350 毫秒，拖动阈值为 4 个 GUI 像素。短按、双击、松开和滚轮各发送一次 `END`。连续操作沿用同一个编号，从 `BEGIN` 开始，移动时发送 `UPDATE`，以 `END` 或 `CANCEL` 结束。HTML 命中链未声明双击时，不延迟单击。隐藏、覆盖、失焦或改绑时取消未完成的操作，旧的松开不能触发新绑定。

## HTML 注册表

客户端完成界面装配初始化后，通过 [HtmlRegistryImpl.getInstance()](../../../src/main/java/org/blackhuhu/commandsystem/subsystem/html/HtmlRegistryImpl.java) 取得本次运行共享的 [HtmlRegistry](../../../src/main/java/org/blackhuhu/commandsystem/api/subsystem/html/HtmlRegistry.java)。切换世界保留该表，客户端关闭后原表失效。独立服务端跳过 HTML 扩展。

每个实现类直接声明非空的 `@Version` 和相应的[注册注解](../../../src/main/java/org/blackhuhu/commandsystem/api/subsystem/html/register)，提供可访问的无参构造器。[注册处理器](../../../src/main/java/org/blackhuhu/commandsystem/register_list/HtmlMethodRegister.java) 按表和键分别选版，允许组件和 CSS 属性等不同能力使用同一个键。

| 登记注解 | 实现接口 | 查询入口 |
|---|---|---|
| `@RegisterComponent` | [HtmlComponent](../../../src/main/java/org/blackhuhu/commandsystem/api/zzz_read_only_interface/subsystem/html/HtmlComponent.java) | `components()` |
| `@RegisterCss` | [CssProperty](../../../src/main/java/org/blackhuhu/commandsystem/api/zzz_read_only_interface/subsystem/html/CssProperty.java) | `css()` |
| `@RegisterLayout` | [LayoutMethod](../../../src/main/java/org/blackhuhu/commandsystem/api/zzz_read_only_interface/subsystem/html/LayoutMethod.java) | `layouts()` |
| `@RegisterScope` | [ScopeMethod](../../../src/main/java/org/blackhuhu/commandsystem/api/zzz_read_only_interface/subsystem/html/ScopeMethod.java) | `scopes()` |

四张表的键都按 `Locale.ROOT` 转为小写。全部登记后统一检查 CSS 引用的排布键。排布表按子节点前后阶段、`order`、键名依次排序。组件和 CSS 直接提供 [RenderFunction](../../../src/main/java/org/blackhuhu/commandsystem/api/subsystem/html/render/RenderFunction.java) 列表，组件固有绘制项始终保留。

查询 `keys()` 或 `declaration(key)` 只读声明。`get(key)` 在首次命中时构造并缓存该键的共享方法或工厂。构造失败不写入缓存，下次查询可重试。注册表发布后不再接受登记。

`getRef(guiVM)` 只查该界面已创建且未关闭的 [HtmlRef](../../../src/main/java/org/blackhuhu/commandsystem/api/zzz_read_only_interface/subsystem/html/HtmlRef.java)。层键必须是 `html`，缺层或界面尚未完成创建时返回空。页面通过 GuiVM 的渲染层工厂单独创建，登记 HTML 扩展不会自动添加页面。

### HTML 文件层

从[HTML 文件根和嵌入](../下级方法/文件系统.md#html-文件根和嵌入)取得已连接的文档。文件节点的父子关系只描述本文件的声明，`getImport()` 单独指向引用的文件根。文件层保留静态样式与脚本输入，不进行样式表匹配、虚拟树展开、排布或绘制。

### 创建和释放 HTML 页面

[HTML 层工厂](../../../src/main/java/org/blackhuhu/commandsystem/subsystem/html/tree/HtmlLayerFactory.java) 以 `html`、顺序 300 注册。它也签发客户端本地的 `html_instance` 句柄。两条入口共用下列参数，GuiVM 把参数放在初始化数据的 `html` 对象中，直接申请句柄则传递这个对象本身。

| 参数 | 用途 |
|---|---|
| `path` | 传给 `file_web` 的文件入口，例如 `custom_gui_setting/packs.html` |
| `build` | 传给 `get_build` 的根清单键，例如 `selector`。与 `path` 二选一 |
| `page` | 可选，当前入口直接导入的页面别名。入口已经是 HTML 时可省略。GUI 清单未指定别名时读取 `layers` 中 HTML 层的 `data.page` |
| `data` | 可选，当前页面的外部参数初值。后续通过 `ref.submit(data)` 整份替换 |

```java
var options = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("build", "selector"));
var gui = GuiRegistryImpl.getInstance().create(List.of("html"),
        new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("html", options, "gestures", options)));
var ref = HtmlRegistryImpl.getInstance().getRef(gui).orElseThrow();
```

每个 `GuiVM.getKey()` 在调用工厂前分配一个 UUID。HTML 层沿用这个 ID，创建回滚或真正释放 GuiVM 时自动从[当前账号的运行态记录](../../../src/main/java/org/blackhuhu/commandsystem/database/html/HtmlStorage.java)中撤销。直接用[数据库句柄](数据库.md#html-页面句柄)取得的独立页面由调用方关闭。关掉用来显示常驻 GuiVM 的 Screen 不会释放页面。

### 更新与发布

首次传入有效尺寸的渲染帧时开始准备页面。`getView()` 在首次发布前返回空。每个页面最多有一个后台[更新帧](../../../src/main/java/org/blackhuhu/commandsystem/subsystem/html/tree/UpdateFrame.java)。普通绘制帧沿用已发布视图，Screen 无需按 tick 轮询账号或重新申请句柄。

1. 按文件声明展开导入、插槽和已注册的作用域。展开项按稳定键复用，同级重复键和循环导入导致本次更新失败。
2. 每个虚拟节点持有[编译结果](../../../src/main/java/org/blackhuhu/commandsystem/subsystem/html/tree/CompiledNode.java)，保留该版文件节点、参数、组件、渲染函数和排布依赖。未变化的结果可复用。当前支持标签、ID、类、状态、后代、直属子级和逗号分组选择器。属性优先级依次为组件默认值、匹配样式、标签内样式、直接属性和实例写入。
3. 父节点分配宽度，子节点通过 `minHeight` 报告所需高度。同一节点各绘制项取最大值。默认按文档顺序纵向排列，排布扩展可在子节点前后调整候选几何。仅改色且测量高度与排布依赖未变时复用几何。
4. 在渲染线程的帧间同时发布节点树、裁剪范围和命中结果。编译失败可用 `getLastError()` 查看原因。旧画面继续工作，过期候选及其独占资源被丢弃。操作使用数据里的 GUI 坐标 `x`、`y`，缺失时沿用最近一次鼠标位置，未消费的操作只沿父链传递。

外部参数和局部字段可用 `{{title}}`、`{{player.name}}` 插入属性。已登记 CSS 的简单字段绑定也可读取同名外部路径。验证入口见[隔离客户端场景](../../../src/guiClientCheck/java/org/blackhuhu/commandsystem/gui_vm/HtmlPageScenario.java)。

### 局部更新

[嵌入](../../../src/main/java/org/blackhuhu/commandsystem/subsystem/html/tree/PageScript.java)的脏标记从净变脏时立即回调。回调携带实例 ID、属性键和原绑定，由 [HtmlRef](../../../src/main/java/org/blackhuhu/commandsystem/subsystem/html/tree/HtmlPage.java) 校验来源，按节点合并待更新的键。回调只登记变化。下次收到渲染帧时，页面将待处理批次交给后台更新帧。暂停绘制期间的多次写入可以合并。仅在对应版本成功发布后清除待更新项，失败或被新通知打断时保留旧画面。

| 变化来源 | 处理范围 |
|---|---|
| Lua 嵌入、组件操作写入 | 用稳定 ID 直接定位节点。嵌入只重新求值脏属性，未变属性沿用原结果。同一节点多个键合并处理 |
| 继承样式 | 先处理父节点。只向实际继承该键的子节点传播，值不变或遇到显式覆盖时停止。与父值相同的显式声明也会阻断后续传播 |
| 尺寸、文字和排布输入 | 从受影响的节点开始测量，占位变化才继续调整容器与兄弟位置。沿用约束未变的子树测量结果，按新偏移和裁剪窗口更新受影响的屏幕坐标 |
| `ref.submit` 和悬停 | [输入索引](../../../src/main/java/org/blackhuhu/commandsystem/subsystem/html/tree/InputIndex.java)定位引用外部字段的插值和绑定。复杂表达式使用整张 `data` 时跟踪整表。悬停按变化的节点和依赖祖先状态的选择器定位 |
| 文件版本、作用域结构、选择器身份、窗口或语言变化 | 重新核对展开顺序和结构索引，按稳定键复用兼容的组件、作用域、代码页和编译结果。窗口与字体变化重新确定排布 |

[发布视图](../../../src/main/java/org/blackhuhu/commandsystem/subsystem/html/tree/PageView.java)按绘制顺序分块保存数据。局部更新共用原 ID 索引，只复制发生修改的块。父子关系与命中结果均从调用者持有的视图解析。验证见[千节点测试](../../../src/guiClientCheck/java/org/blackhuhu/commandsystem/subsystem/html/tree/IncrementalPageCheck.java)和[与新建页面的对照测试](../../../src/guiClientCheck/java/org/blackhuhu/commandsystem/subsystem/html/tree/ReflowCheck.java)。

### HTML 预览

进入世界后用 **H** 开关[控制包选择器](../../../src/main/java/org/blackhuhu/commandsystem/dashboard/ControlPackScreen.java)，用 **G** 开关[文字测试页](../../../src/main/java/org/blackhuhu/commandsystem/dashboard/GuiFileScreen.java)。**Esc** 隐藏当前屏幕。H 页沿用[操作表](../../../src/main/resources/assets/commandsystem/defaults/selector/operation.json)，点击列表项只预览详情，目录与长简介可以分别滚动。G 页仍只展示文字。

两个 Screen 首次打开时各自创建静态 GuiVM，重开沿用原实例。Screen 不保存 HtmlRef，也不按 tick 取账号或查询列表。前台由 Screen 提供绘制帧，隐藏期间由 [RenderFrameEvent.Pre 回调](../../../src/main/java/org/blackhuhu/commandsystem/dashboard/GuiFileKeys.java) 推进邮箱和待更新数据。[HTML 页面](../../../src/main/java/org/blackhuhu/commandsystem/subsystem/html/tree/HtmlPage.java)仍可完成后台编译和排布，隐藏期间没有绘图调用。旧授权失效后撤销相关界面，离开世界或退出游戏时释放常驻实例。

H 只创建已有的 `html` 层，传入 `html.build = selector`。HTML 通过 `get_build` 找到 `custom_gui_setting/gui.json`，读取 HTML 层的 `data.page`，沿 `main` 别名找到 [packs.html](../../../src/main/resources/assets/commandsystem/defaults/selector/packs.html)。页面自己用 Lua 读取[控制包公共查询句柄](../下级方法/控制包.md#控制包公共查询句柄)。Screen 无需知道页面查什么数据。

[循环作用域 each](../../../src/main/java/org/blackhuhu/commandsystem/subsystem/html/builtin/EachScope.java) 使用普通属性 `each="packs"` 读取列表或对象。每行有 `item`、`key` 和从 1 开始的 `index`。用 `{{item.name}}` 引用当前项。对象沿用字段名，列表优先用元素自身的 `key`，缺省用位置。需在增删、排序后保留实例的列表应提供稳定键。空值展开零行，重复键会使更新失败并保留上一版。

[组件工厂](../../../src/main/java/org/blackhuhu/commandsystem/subsystem/html/builtin/Elements.java)按标签分别选版。`div` 默认纵向排列，`row` 和 `col` 分别提供横向和纵向的默认样式。`text` 按父节点分配的内容宽度测量并绘制文字。模板内的非空文本也会生成文字节点。

```html
<template>
  <row padding="12px" gap="8px" background-color="#152633" color="#e6f5ff">
    <text width="64px" text="HTML"/>
    <col gap="4px">
      <text font-size="15px" text="组件预览"/>
      <text text="窗口变窄后，这一行会自动换行。"/>
    </col>
  </row>
</template>
```

| [内置 CSS 属性](../../../src/main/java/org/blackhuhu/commandsystem/subsystem/html/builtin/Styles.java) | 取值和用途 |
|---|---|
| `display`、`direction` | `block` 默认纵向，`flex` 默认横向。`row`、`column` 指定流向。`none` 隐藏整棵子树且不占间距 |
| `width`、`height`、`min-width`、`max-width`、`min-height`、`max-height` | 非负数字、`px`、百分比和 `auto`。尺寸包含内边距和边框。父高度未定时，百分比高度按自动高度处理 |
| `margin`、`padding`、`gap` | 前两项接受一至四个值，也可以分别写 `-top`、`-right`、`-bottom`、`-left`。`gap` 只放在可见子项之间 |
| `justify-content`、`align-items` | 主轴和交叉轴均支持 `start`、`center`、`end`。主轴另有 `space-between`、`space-around`、`space-evenly`。横排可用 `stretch` 拉齐自动高度的子项 |
| `background-color`、`background`、`border-color`、`border-width` | 两个背景键共用一个填充位置。颜色支持常用色名、CSS 十六进制、`rgb()`、`rgba()` 和 `0xAARRGGBB`。有边框颜色时默认宽度为 1 |
| `text`、`color`、`font-size`、`line-height`、`text-shadow` | 文字内容、继承的颜色与字号、行高和布尔阴影。字号和行高用 GUI 像素，默认行高随字号变化 |
| `text-align`、`white-space`、`text-overflow` | 左中右对齐。空白处理支持 `normal`、`nowrap`、`pre`、`pre-wrap`。文字溢出支持 `clip`、`ellipsis`、`scroll` |
| `overflow-y` | 纵向容器可设 `auto` 或 `scroll`，默认 `hidden`。在 `onScroll` 实际移动内容后消费，抵达边界时允许父节点处理 |

[排布](../../../src/main/java/org/blackhuhu/commandsystem/subsystem/html/tree/BoxLayout.java)先执行 `html.box`，计算可用内容区。横排扣除固定宽度、边距和间距，再按各项的最小和最大宽度分配剩余像素。原版字体的[断行结果](../../../src/main/java/org/blackhuhu/commandsystem/subsystem/html/builtin/TextPaint.java)供测量和绘制共用。子项完成后，`html.flow` 汇总高度并对齐。背景与边框覆盖完整外框，文字和子节点共用内容区的偏移和裁剪。

### 模板加载与查询

在 `<template onload:="return loadPacks(data)">` 上声明初始化函数。文件网只准备声明，页面的更新帧在展开模板之前调用。加载函数与本文件的其他嵌入共用 Lua Ref。参数 `data` 取自当前可见的外部输入和局部变量。返回一张表后，模板可以用插值、`each` 和样式表达式读取字段。返回字段只在当前展开范围覆盖同名输入，不会写回账号。重复导入的模板分别拥有自己的结果。

HTML 为每次加载记录 [db.read 和 db.remote](../下级方法/lua.md#从-lua-查询数据库) 实际读取的桥和本次读过的 Lua 私有字段。首次读取后复用结果，干净帧和普通悬停不会重跑加载函数。桥置脏、依赖的私有字段或外部输入改变时，由更新帧重新求值。新结果、依赖集合和视图同时发布。分支变化后旧依赖不再触发刷新，失败时保留旧画面。后台更新沿用同一流程。

同一连接[确认选包](../下级方法/控制包.md#玩家选包与世界数据)时，旧的远端镜像失效，页面自动用新授权重读。本地页面和脚本实例继续使用。只有确认按钮可以提交创建请求，列表预览和加载函数都不写入。接管其他账号或断线后旧授权失效，不能把查询结果交给新账号。

### 虚拟节点的 Lua 嵌入和触发

文件解析时，[嵌入工厂](../../../src/main/java/org/blackhuhu/commandsystem/subsystem/html/file/EmbeddingFactory.java)为每处 `:=` 声明保存函数编号。模板重复展开时复用声明，虚拟节点分别绑定 [所属文件实例的 Ref](../../../src/main/java/org/blackhuhu/commandsystem/subsystem/html/tree/PageScript.java)。普通子节点沿用当前实例，导入页按每次展开独立申请，插槽内容沿用声明方。没有活跃嵌入的模板无需单独申请脚本。

操作通过 [LuaEmbedding.call(DataObject)](../../../src/main/java/org/blackhuhu/commandsystem/api/subsystem/html/lua/LuaEmbedding.java) 异步提交，操作数据按快照作为单个 Lua 表参数 `data` 传入。返回值保留顺序和显式 nil。GuiVM 挂载的页面给本层各 Ref 登记私有的 `mail.send`。移除节点、替换绑定和关闭页面都会使旧入口失效。

循环里的事件在原操作数据外得到最近一层展开项的 `data.scope` 快照。例如 `each="packs"` 生成的行用 `onclick:="preview(data.scope.key)"` 传递稳定包键，也可读取 `data.scope.item` 与 `data.scope.index`。只复制当前行，原始帧和其他行保持不变。操作提交后即消费，异步执行失败不会再次触发父节点。

已注册的 CSS 键把右侧当作值表达式，取第一个返回值进行属性转换。表达式可使用 `data` 读取页面和循环项参数。简单变量路径读取 Lua 得到 nil 时，继续查找同名外部字段。样式函数宜只读数据，写操作放在事件里。

- 更新帧首次求值并缓存结果。每轮只订阅[本次读取的私有字段](../../../src/main/java/org/blackhuhu/commandsystem/database/lua/LuaReads.java)，包括依赖页的字段。普通表内部变化按所属字段通知，顶层 `local` 按同账号共享的闭包变量和表进行通知。改变条件分支后，旧分支不再触发刷新。
- 绘制只读已发布的参数。字段变更或表达式输入变化后，后台更新帧重新求值。等待期间再次变更会丢弃过期结果，更新任务被替换时只取消它发起的样式调用。
- 同一代码页可复用原 Ref。切换脚本版本时按原授权准备候选并继承兼容私有字段，发布前旧画面仍使用旧代码。失败时旧页面和操作继续工作。验证入口见 [HTML Lua 客户端场景](../../../src/guiClientCheck/java/org/blackhuhu/commandsystem/gui_vm/HtmlLuaScenario.java)。

[NodeTriggers](../../../src/main/java/org/blackhuhu/commandsystem/api/subsystem/html/trigger/NodeTriggers.java) 约定三种触发方式。操作触发已接入，定时和条件触发暂留接口。它们由虚拟节点持有，不占用注册表。

| 触发入口 | 绑定来源 | 触发规则 |
|---|---|---|
| `triggerOperation(frame)` | `getOperations()` | 传入原操作帧的数据。提交成功即消费，不等脚本结束 |
| `triggerTime(tick)` | `getTimers()` | 按逻辑客户端 tick 计时，首次延迟后执行，间隔为零表示一次性。重复通知同一 tick 不重复触发 |
| `triggerConditions()` | `getConditions()` | 判断与动作都是嵌入对象。首次有效结果建立基线，之后由假变真时用同一份节点数据快照触发动作 |

[VirtualNode.getOperations()](../../../src/main/java/org/blackhuhu/commandsystem/api/subsystem/html/render/VirtualNode.java) 约定每个虚拟节点持有自己的只读映射，键是操作名，值是对应的 Lua 嵌入对象。只有带 `:=` 且属性名未命中 CSS 表的绑定才属于事件。操作名保留原始大小写，与 `OperationFrame.getKey()` 精确匹配，无需登记，也无需以 `on` 开头。

例如，若已登记 `color` 属性，`color:="tint"` 生成返回 `tint` 的样式函数。`openPanel="open()"` 是普通属性。只有 `openPanel:="open(data)"` 对应操作键 `openPanel`，触发时将本次操作数据传给 `open`。

## 邮箱帧与 Lua

每层先收 [`MailFrame`](../../../src/main/java/org/blackhuhu/commandsystem/api/gui_vm/MailFrame.java)，再绘制。同步 `send` 发出的消息可由上层当帧接收，下层下一帧接收。同键消息先进先出，`peek` 查看副本，`take` 取走一条。再次轮到发送层之前，清除该层上轮未被消费的消息。

需要从 Lua 发信时，渲染层在自己的回调中调用 `mailFrame.getSender()` 一次，将结果登记到该界面 [Ref 的私有函数表](../下级方法/lua.md#ref-私有函数)。脚本可在导入的子页中调用同一入口。

```lua
function showDetail(name)
    mail.send("popup.open", { title = name })
end
```

`mail.send` 只接收消息键和数据表。成功入队返回零个值，不等待接收层。参数错误或来源失效时可用 `pcall` 处理。渲染线程再次处理发送层时，先清理上轮消息，再投递队列中的副本，最后调用该层的 `receiveMail` 和 `render`。投递后才开始计算一轮有效期。关闭界面时释放其运行实例，旧发送函数不能改投其他界面。
