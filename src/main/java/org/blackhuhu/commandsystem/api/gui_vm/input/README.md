# GuiVM 按键绑定

通过 [GuiRegistry.create](../GuiRegistry.java) 创建界面时，把按键表写入 `DataObject` 的 [GuiVM.KEYBINDINGS](../GuiVM.java) 字段。下方用 JSON 表示表内数据。

## 用键盘触发按钮

```json
{
  "example:open": [
    { "key": "G", "state": "press" }
  ]
}
```

按 G 时，GuiVM 将物理按键 `key.keyboard.g` 匹配为 `example:open`。目标须提供这个行为的处理方法。

## 组合键和共享按键

```json
{
  "example:open": [
    { "key": "MouseLeft", "state": "short" }
  ],
  "command_system:selector.box_select": [
    { "key": "MouseLeft", "state": "drag" }
  ],
  "command_system:selector.add_box_selection": [
    { "key": "Shift", "state": "down" },
    { "key": "MouseLeft", "state": "drag" }
  ]
}
```

目标通过 [GuiKeyTarget.action](GuiKeyTarget.java) 提供行为处理方法，也可以用 [@GuiAction](GuiAction.java) 声明方法。按键表本身只描述行为键和按键条件。

- 顶层行为键采用完整的 `namespace:path`。每组恰有一个触发项，其余项只能为 `down` 或 `up`。数组内顺序不影响组合含义。
- 物理键接受 Minecraft 键名、扫描码、字母和 `MouseLeft`、`MouseRight`、`MouseMiddle`。`Shift`、`Ctrl`、`Alt`、`Super` 匹配左右任一侧，兼容 `Control`、`Win` 和 `Meta`。
- 未知状态、非法物理键、重复行为键、同一组中重复的规范键、缺失或多余的触发项都使本次配置无效。应报告文件键、行为键和出错字段。允许多个行为使用同一组合。
- GuiVM 按文件声明顺序收集候选。每次鼠标按下只沿当前命中节点及其父链查找，点击空白处不会触发上次聚焦的按钮。键盘输入先沿悬停节点及父链尝试，再走焦点节点及父链，共同祖先只访问一次。
- 同一节点、同一手势先试条件多的行为，再按声明顺序。第一个返回 true 的处理者消费输入。

| 手势 | 触发与结束 |
|---|---|
| `press` | 按下即开始，正常松开结束 |
| `release` | 松开时生效，短按或双击已经消费时跳过 |
| `short` | 松开时确认。存在同目标双击候选时等待双击窗口结束 |
| `long` | 按住达到 500 毫秒开始 |
| `double` | 350 毫秒内同一目标满足同一组合的两次点击，只确认一次 |
| `drag` | 指针移动达到节点的 `drag-threshold` 后开始，默认 4 个 GUI 逻辑像素 |

`press`、`long` 和 `drag` 使用 `BEGIN → UPDATE → END/CANCEL`，每次接手只有一个终态。其他手势只交付一次 `END`。组合条件提前失效时取消，补按修饰键不能在原操作中追加候选。跨节点移交持续手势时取消旧处理者，新处理者沿用操作编号，首次位移为零，避免重复激活。短按和双击保留按下时采集的目标，使用 [SampleSource](SampleSource.java) 比较目标身份。

## 装载和分发

1. GuiVM 按 [DataObject](../../DataObject.java) 的原始字段名和声明顺序解析按键表。省略或传入空对象时使用默认输入。
2. 宿主用 `gui.create(layers, data.with(GuiVM.KEYBINDINGS, table))` 为每个实例指定绑定。无效绑定在构造阶段被拒绝。
3. 无论是否有绑定表，只有 GuiVM 接收 Minecraft 的原始键鼠回调。每个实例持有自己的按下集合、手势状态和操作编号，统一封装成 [GuiInputFrame](GuiInputFrame.java)。键盘、鼠标、字符和滚轮都进入最上方激活层的 [RenderLayer.onInput](../RenderLayer.java)。
4. 层在同一份视图中通过 [GuiInputRouter.dispatch](GuiInputRouter.java) 提交指针命中链、焦点链以及默认事件处理方法。每个 [GuiKeyTarget](GuiKeyTarget.java) 提供稳定身份、可接收的行为、拖动阈值和可选采样器。GuiVM 按目标支持的行为确认手势，交付的帧带有行为键和阶段。若按钮只实现单击，同一按键在其他组件上的双击声明不会让按钮等待。
5. 默认帧的手势为 `DEFAULT`，行为键为空。匹配行为已被接手或正在等待时不再触发默认处理。显式改绑的行为即使未命中当前按键也会屏蔽原触发方式。层不得再次识别手势或向下层转交。
6. 前台渲染周期即使没有移动也会推进长按和延迟短按。发布新树时，层在旧目标释放前用 `Control.remap` 交接同一身份的接收者。目标消失或禁用时取消相关手势。窗口失焦、切换层、界面被覆盖或关闭时取消原层的操作。旧按键的松开不会交给新层。

## 新层接入

只接收默认输入的层可在 `onInput` 中使用 `router.dispatch(List.of(), List.of(), this::onDefault)`。支持绑定行为时，把命中目标按从近到远的顺序放入第一组列表，焦点目标放入第二组。目标通过 `action(key)` 返回接收 [GuiInputFrame](GuiInputFrame.java) 的方法，未实现的键返回 `null`。简单界面可以让层自身同时实现 [GuiKeyTarget](GuiKeyTarget.java)。

下面的单目标层仅在指针命中时提供自身，键盘还可以使用它的焦点。

```java
@Override
public boolean onInput(GuiInputFrame frame, GuiInputRouter router) {
    return router.dispatch(isMouseOver(frame.x(), frame.y()) ? List.of(this) : List.of(),
            focused ? List.of(this) : List.of(), this::onDefault);
}

@Override
public GuiActionHandler action(String key) {
    return "example:open".equals(key) ? this::open : null;
}

private boolean open(GuiInputFrame frame) {
    if (frame.isActivation()) openPanel();
    return true;
}
```

## 游戏内自检

执行 `gradle --offline --no-configuration-cache -I src/test/gradle/gui-client-check.gradle runGuiClientCheck`。报告位于 `build/gui-client-check/<本轮编号>/result.txt`。
