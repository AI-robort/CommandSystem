/**
 * 单个物品展示格与 HTML 物品栏的 API 契约。
 *
 * <h2>范围与分层</h2>
 * <p>基础单元为可独立复用的 {@link org.blackhuhu.commandsystem.api.sub_system.html.item.ItemSlot}。
 * 多个物品格可组合为 {@code item_grid}。单格按同一版
 * {@link org.blackhuhu.commandsystem.api.sub_system.html.item.cache.ItemIndex} 的双向索引读取物品。
 *
 * <h2>HTML 物品栏的布局与数据绑定</h2>
 * <p>物品栏分别配置列数、单格宽度、Lua 目录来源与目录内的缓存键：
 * <pre>{@code
 * <item_grid class="materials" columns="4" view="group"
 *            data:="__command_system.item" cache-key:="materialsId" />
 *
 * .materials {
 *     slot-width: 24px;
 *     gap: 2px;
 *     slot-selected-border-color: #FFD45A;
 *     slot-selected-border-width: 1px;
 * }
 * }</pre>
 * <ul>
 *   <li>{@code columns}：每行列数 C，必填正整数；不根据可用宽度偷偷改变列数。</li>
 *   <li>CSS {@code slot-width}：卡宽 S，默认 18px，至少为 1 个 GUI 像素。卡高 H 为卡宽的 1.5 倍。它与整个物品栏的 CSS width 分开，不接受百分比。</li>
 *   <li>CSS {@code gap}：行、列之间的间距 G，默认 0px，须为非负像素尺寸。
 *       padding、背景等继续由组件外框的既有 CSS 负责。</li>
 *   <li>已提交选中量大于 0 时，HTML 物品栏在对应卡牌内沿绘制选中框。
 *       {@code slot-selected-border-color} 默认 #FFD45A，{@code slot-selected-border-width} 默认 1px，0px 隐藏。
 *       每个物品栏可独立设置样式；边框不参与布局。</li>
 *   <li>{@code data:}：动态绑定 Lua 系统目录，首批使用 {@code __command_system.item}，
 *       数据仍为 {@code {[cacheId] = {slotCount = N}}}，不传入完整物品数据。</li>
 *   <li>{@code cache-key:}：动态绑定保存缓存 UUID 字符串的 Lua 字段，例如 materialsId；
 *       {@code cache-key="固定 UUID"} 为静态写法。读取的是 data[cacheKey]，不是名为
 *       materialsId 的字面目录项，也不使用 HTML id 作为缓存身份。</li>
 *   <li>{@code view}：提供 group（默认）与 slots 两种展示方式，沿用单格已有的两种
 *       标记；它与单格的 CLICK / INPUT 交互模式是不同参数。</li>
 * </ul>
 *
 * <p>设本次展示需要 N 个数据格，行数 R = ceil(N / C)，实际展示格数 M = R × C。
 * 因而 M 始终大于等于 N；最后一行不足的部分补空白格。补位格没有物品绑定，不能选中，
 * 不伪造来源槽号，也不写回缓存。按从左到右、从上到下的顺序排布。
 * 例如 N=10、C=4 时生成 3 行、12 格，其中末尾 2 格补空。
 *
 * <p>网格内容宽度为 C × S + (C - 1) × G；内容高度为 R × H + max(R - 1, 0) × G，
 * 外框再按既有盒模型加入 padding。组件默认自动高度，数据格数变化时在更新阶段重新测量，
 * 不在绘制过程中增删布局。空数据使用 N=0、R=0，外框 padding 仍然有效。
 * 若外部限制可见区域大小，由既有裁剪或滚动机制呈现完整内容，不因此截断数据格数或缩小单格。
 * 内容小于外框可见区域时沿用既有画布居中规则；滚动可使用 {@code overflow-y: auto}。
 * 非法列数、像素尺寸或超出 GUI 整数坐标范围的尺寸明确报错，不静默减少数据格数。
 *
 * <p>两种模式的 N 含义不同：group 使用缓存的汇总种类数，与 Lua 目录中的 slotCount
 * 一致；按 Snapshot.slots 的顺序生成格子，实际绑定使用稳定的 Item 类型键。slots 使用
 * 缓存中可读来源的原始容量总和，包括其中空槽；按规范 sourceId 排序，再按各来源从 0
 * 开始的槽号排布，实际绑定仍为 (sourceId, sourceSlot)。slots 的容量和来源取 Java 缓存
 * 元数据，不将 Lua 目录现有 slotCount 改成另一种含义。原始空槽有地址，末行补位格无地址。
 *
 * <p>cacheKey 选择一整份缓存，该缓存可以已经链接多个容器；容器来源键仍由既有 inventory
 * add/remove 指令管理。组件只读取所属 LuaRef 已有且获准访问的缓存，不自动创建缓存、链接
 * 来源或扫描世界。更换 cacheKey 时解除旧格绑定，清除旧选择与输入草稿；移除组件只释放自身
 * 读取关系，不关闭其他组件可能仍在使用的共享缓存。
 * {@code cache-key:="materialsId"} 持续读取变量；Lua 函数或外部受控写入口改变 materialsId
 * 后，下一次更新使用新缓存、重算行数和高度。Node 与稳定绘制入口保留；旧缓存的选中数量、
 * 草稿和输入模式全部清除，切回旧缓存也不恢复旧选择。nil、非法或不可读的键显示空内容。
 * {@code columns:="columnCount"} 与 {@code view:="displayMode"} 也可使用现有动态字段绑定。
 *
 * <p>HTML 对系统目录的直接声明在 Ref 建立前纳入既有扫描器的按需订阅需求；只在模板中
 * 声明 data: 即可，不要求 Lua 函数正文额外引用，也不会让所有 Ref 默认订阅 item。
 * 普通动态属性仍输出字符串，物品栏的 data: 由专用读取口在所属 Lua 线程结构化读取目录，
 * 然后只将通道标识、绑定键、槽位区间与几何等不可变值交付绘制；
 * 不解析 LuaTable.toString，不把 LuaTable、LuaRef 或完整物品数据放入跨线程绘制负载。
 *
 * <p>目录变化用于发现缓存与汇总格数变化；缓存 token 用于核对类型键、原始槽容量及来源
 * 状态，即使格数相同也不能漏掉类型替换。布局与绑定在更新阶段以对应缓存快照核对，实际
 * 图标和数量继续由单格在绘制时读取缓存。数量或附加数据变化不改变格子尺寸；仅在行数、
 * 列数、单格宽度或间距等几何输入变化时调整网格几何。键未就绪、不属于当前 Ref 或缓存已
 * 关闭时清除旧内容，等待有效绑定，不借用其他物品栏的数据。
 * 原始槽模式保留容量区间，仅为非空内容实例化单格；有效空槽和末行补位格复用空白绘制，
 * 绘制只遍历与窗口相交的行列，不为大容器所有空槽创建节点或单格对象。
 *
 * <h2>底层与上层</h2>
 * <ul>
 *   <li>卡底分为上栏、中央图案及下栏。中央按比例画物品或卡面图，下栏右侧显示总量，包含数量 1。
 *       宿主可接入 {@link org.blackhuhu.commandsystem.api.sub_system.html.item.ItemSlotOverlayRegistry}，
 *       在上栏右侧显示数值条，并在下栏左侧显示有序的图标数值单元与溢出数量。
 *       每个 {@code item_grid} 可用 {@code render-template="namespace:path"} 选择四角渲染模板。
 *       单元的文字说明及详情由 HTML 宿主在悬停时逐行绘制，详情支持滚轮浏览。
 *       汇总模式取反向组的 long 合计，原始槽模式取正向条目的单槽数量。</li>
 *   <li>普通物品保留原版图标、耐久和 NeoForge 装饰。自定义卡面使用完整物品堆的
 *       {@code minecraft:custom_data}，例如
 *       {@code {command_system:{card_face:{pack:"custom:demo",image:"cards/scout.png"}}}}。
 *       这张图来自客户端控制包 demo 的 {@code img/cards/scout.png}，直接作为纹理绘制。
 *       未指定卡面、加载中或图片不可读时显示物品图标。汇总格使用代表物品堆的卡面。</li>
 *   <li>随后按顺序调用 Overlay。上栏左侧显示已提交选中量，选中 0 时留空。
 *       编辑时在上栏显示数量草稿；指针进入上栏时显示左减、右加按钮。左键每次调整草稿 1，
 *       范围为 0 至当前可用数量，Enter 提交。隐藏的按钮不接受点击。
 *       HTML 组件在单格绘制完成后绘制选中框。</li>
 * </ul>
 *
 * <h2>缓存与帧读取</h2>
 * <p>绑定接收宿主通过既有 ItemCaches 权限边界取得的 ItemCache 句柄，公开标记分两种：
 * {@code GroupBinding(cacheId, itemId)} 读取反向汇总，
 * {@code SourceSlotBinding(cacheId, Address(sourceId, sourceSlot))} 读取正向原始槽。
 * 例如缓存内两个槽各有 64 个木头，木头汇总格显示 128；绑定某箱第一个槽的格子使用
 * sourceSlot=0，该位置换成 10 个苹果后显示苹果和 10，清空后仍保留原地址。
 * 汇总索引从 1 开始，只用于有序列表排布；不能将这个下标当成原始槽号或稳定物品身份。
 * 每次 render 都从缓存取得当前快照，通过双向索引定位，同次绘制的图标、数量、上层上下文使用同一快照。
 * 不需要每个格子额外订阅缓存 token；数量与附加数据更新只改变下一帧绘制内容。
 * 缓存为空、关闭、尚未就绪或标记对应内容不存在时画空格，不沿用上帧物品。
 * partial 快照中仍可用的格子正常展示；失败来源不会被伪装成旧物品。
 *
 * <p>单格保持固定布局；内部选择身份包含当前 Binding 和实际 Item 类型。
 * 固定原始槽内从木头换成苹果时，更新图标和数量并清空旧选择、输入草稿，绑定地址保持不变。
 * 汇总格按 Item 类型定位，不受汇总排序变化影响；类型暂时消失时画空格并清除选择。
 * 只有数量或附加数据变化且 Item 类型未变时保留选择；数量减少则将选择夹紧到新的可用数量。
 * 后续列表需在组键集合变化时重新核对各格绑定，即使汇总格子数相同，也不能遗漏新类型；
 * 同数量位数或同 NBT 格式不是物品身份不变的保证。核对绑定不要求重建几何布局。
 *
 * <p>原始槽地址采用当前缓存公开的规范化 sourceId 和默认物品视图槽号；双箱是合并后的
 * 容器视图，不额外推断某一半箱的本地槽位。来源结构变动导致标识变化时由宿主重新绑定，
 * 单格不查询世界来猜测新地址。未链接来源、失效来源和越界地址均不自动读取或切换到其他槽。
 *
 * <h2>输入与生命周期</h2>
 * <p>CLICK 为默认模式，左键加一、右键减一；INPUT 编辑选中总量而非增量。
 * Enter 确认。宿主通过 setMode 切换模式，切回 CLICK 时取消未确认草稿。
 * 同一模式反复设置不重置输入，数量更新也不覆盖正在编辑的草稿；确认时再按最新库存夹紧。
 * 此格只管理展示选择，不消耗物品，不执行卡牌，不移动真实库存。
 * HTML 物品栏获得焦点后，按下 Ctrl 进入数量编辑模式。在编辑模式下单独点按 Ctrl，
 * 松开时退出。按键自动重复只算一次，Ctrl+A 保留编辑状态。点击某格选择编辑目标，
 * 首次数字输入替换当前草稿，后续数字追加。Backspace/Delete 删除，Ctrl+A
 * 选择整段草稿，Enter 提交总量；Escape 或失焦取消未确认草稿并退出编辑模式。
 * 缓存键或 view 切换时重置本栏交互状态，不影响其他物品栏，即使它们读取同一缓存。
 *
 * <p>宿主在客户端 GUI 线程依次更新、处理输入和绘制；update 不改几何，render 不回写状态。
 * 销毁单格只解除它自身的引用；共享缓存的创建和关闭继续由 LuaRef 及 ItemCaches 管理。
 * 外部扩展资源由扩展提供者管理。所有读取均为本地缓存读取，不在绘制中运行 Lua 或查询世界。
 * GuiVM 在 Lua 更新与输入前后于客户端泵送 ItemGridChannel；Lua 侧只提交带绑定代际及 Item
 * 身份的输入意图，迟到输入不能改到新缓存或新物品上。单格的更新、输入、绘制和释放均在
 * 客户端线程完成；组件关闭释放通道和自己的缓存 token，不关闭共享缓存。
 *
 * <h2>本机依赖依据</h2>
 * <p>已核对 Minecraft 1.21.1 / NeoForge 21.1.219 合并源码
 * {@code build/moddev/artifacts/neoforge-21.1.219-sources.jar} 中的
 * {@code GuiGraphics.renderItem/renderItemDecorations}、
 * {@code AbstractContainerScreen.renderSlot}、{@code IItemDecorator} 和原版 {@code Slot}。
 * 原版 Slot 是关联真实 Container 的数据槽，不是独立的可复用渲染控件；本格复用其底层绘制入口。
 * NeoForge IItemDecorator 按 Item 类型注册全局装饰，不包含当前格子的选择状态，
 * 因此保留其原版调用链，并另外提供本格自己的 Overlay 扩展。
 *
 * <p>亦参考 Tom's Simple Storage 的 27e352b95def40c14ced630a0ef20449e07809f5 版本：
 * StoredItemStack 单独保存 long 数量，StorageTerminalBlockEntity 按键归并条目，
 * InventorySlot 用 IItemHandler 与原始槽号读取固定位置。该项目的归并键包含组件数据；
 * 本项目继续只按 Item 类型归并，完整附加数据留在正向来源条目中。
 * <a href="https://github.com/tom5454/Toms-Storage/blob/27e352b95def40c14ced630a0ef20449e07809f5/NeoForge/src/platform-shared/java/com/tom/storagemod/block/entity/StorageTerminalBlockEntity.java">汇总来源</a>，
 * <a href="https://github.com/tom5454/Toms-Storage/blob/27e352b95def40c14ced630a0ef20449e07809f5/NeoForge/src/main/java/com/tom/storagemod/inventory/InventorySlot.java">固定槽位来源</a>。
 */
package org.blackhuhu.commandsystem.api.sub_system.html.item;
