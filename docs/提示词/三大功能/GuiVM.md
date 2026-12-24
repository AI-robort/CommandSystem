# GuiVM

## 帧入口

GuiVM 从外部接收两种帧。邮箱帧由每个界面在内部管理。

- **渲染帧**用于驱动界面绘制。
- **操作帧**将输入和键封装在一起。GuiVM 将整个操作帧交给当前界面的最上层渲染层。

GuiVM 不单独提供传键入口，也不负责识别手势。具体手势由[数据库方法](数据库.md#手势与界面输入)定义和解析。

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
        new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("html", options)));
var ref = HtmlRegistryImpl.getInstance().getRef(gui).orElseThrow();
```

每个 `GuiVM.getKey()` 在调用工厂前分配一个 UUID。HTML 层沿用这个 ID，回滚或关闭界面时自动从[当前账号的运行态记录](../../../src/main/java/org/blackhuhu/commandsystem/database/html/HtmlStorage.java)中撤销。直接用[数据库句柄](数据库.md#html-页面句柄)取得的独立页面由调用方关闭。

### 更新与发布

首次传入有效尺寸的渲染帧时开始准备页面。`getView()` 在首次发布前返回空。每个页面最多有一个后台[更新帧](../../../src/main/java/org/blackhuhu/commandsystem/subsystem/html/tree/UpdateFrame.java)。外部数据、操作写入、悬停、屏幕尺寸以及文件句柄的脏标记都能触发更新。

1. 按文件声明展开导入、插槽和已注册的作用域。展开项按稳定键复用，同级重复键和循环导入导致本次更新失败。
2. 每个虚拟节点持有[编译结果](../../../src/main/java/org/blackhuhu/commandsystem/subsystem/html/tree/CompiledNode.java)，保留该版文件节点、参数、组件、渲染函数和排布依赖。未变化的结果可复用。当前支持标签、ID、类、状态、后代、直属子级和逗号分组选择器。属性优先级依次为组件默认值、匹配样式、标签内样式、直接属性和实例写入。
3. 父节点分配宽度，子节点通过 `minHeight` 报告所需高度。同一节点各绘制项取最大值。默认按文档顺序纵向排列，排布扩展可在子节点前后调整候选几何。仅改色且测量高度与排布依赖未变时复用几何。
4. 在渲染线程的帧间同时发布节点树、裁剪范围和命中结果。编译失败可用 `getLastError()` 查看原因。旧画面继续工作，过期候选及其独占资源被丢弃。操作使用数据里的 GUI 坐标 `x`、`y`，缺失时沿用最近一次鼠标位置，未消费的操作只沿父链传递。

外部参数和局部字段可用 `{{title}}`、`{{player.name}}` 插入属性。已登记 CSS 的简单字段绑定也可读取同名外部路径。普通节点只执行已注册扩展交付的函数，内置文本、背景等绘制方法留待单独注册。验证入口见[隔离客户端场景](../../../src/guiClientCheck/java/org/blackhuhu/commandsystem/gui_vm/HtmlPageScenario.java)。

### 虚拟节点的 Lua 嵌入和触发

文件解析时，[嵌入工厂](../../../src/main/java/org/blackhuhu/commandsystem/subsystem/html/file/EmbeddingFactory.java)为每处 `:=` 声明保存函数编号。模板重复展开时复用声明，虚拟节点分别绑定 [所属文件实例的 Ref](../../../src/main/java/org/blackhuhu/commandsystem/subsystem/html/tree/PageScript.java)。普通子节点沿用当前实例，导入页按每次展开独立申请，插槽内容沿用声明方。没有活跃嵌入的模板无需单独申请脚本。

操作通过 [LuaEmbedding.call(DataObject)](../../../src/main/java/org/blackhuhu/commandsystem/api/subsystem/html/lua/LuaEmbedding.java) 异步提交，操作数据按快照作为单个 Lua 表参数 `data` 传入。返回值保留顺序和显式 nil。GuiVM 挂载的页面给本层各 Ref 登记私有的 `mail.send`。移除节点、替换绑定和关闭页面都会使旧入口失效。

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
