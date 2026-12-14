# GuiVM 按键绑定

无人机打开时从当前账号选中的控制包读取 `controlPack:drone_selector/keybindings.json`。文件放在包内 `client/drone_selector/keybindings.json`，与 `pages/` 目录同级。控制包解析规则见[选包说明](../../sub_system/control_pack/selection/README.md)。

## 用键盘触发按钮

```json
{
  "command_system:html.onclick": [
    { "key": "G", "state": "press" }
  ]
}
```

```html
<template>
    <button text="向东" onclick="command.exec('drone move 8 0 0 500')"/>
</template>
```

将鼠标移到按钮上按 G。GuiVM 将 `key.keyboard.g` 匹配为 `command_system:html.onclick`。HTML 找到目标按钮的 `onclick`，通过该节点已有的 Lua 入口执行一次。持续按住 G 和键盘自动重复都不会重复点击。键盘模拟点击使用起点坐标和 `button = 0`。显式改绑会替换该界面上 `onclick` 原有的默认触发方式。省略整份文件即可保留原来的鼠标操作。

## 组合键和共享按键

```json
{
  "command_system:html.onclick": [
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

这个例子沿用了旧包的选择器行为名。组件须实现对应的 [@GuiAction](../../sub_system/html/input/GuiAction.java) 方法才能接手。文件只声明行为键和按键条件，不执行脚本或指令。`command_system:` 在这里是行为键的命名空间，文件读取仍走 `controlPack:`。

- 顶层行为键采用完整的 `namespace:path`。每组恰有一个触发项，其余项只能为 `down` 或 `up`。数组内顺序不影响组合含义。
- 物理键接受 Minecraft 键名、扫描码、字母和 `MouseLeft`、`MouseRight`、`MouseMiddle`。`Shift`、`Ctrl`、`Alt`、`Super` 匹配左右任一侧，兼容 `Control`、`Win` 和 `Meta`。
- 未知状态、非法物理键、重复行为键、同一组中重复的规范键、缺失或多余的触发项都使本次配置无效。应报告文件键、行为键和出错字段。允许多个行为使用同一组合。
- GuiVM 按文件声明顺序收集候选。HTML 先沿悬停节点及父链尝试，再走焦点节点及父链，共同祖先只访问一次。同一节点、同一手势先试条件多的行为，再按声明顺序。第一个返回 true 的处理者消费输入。

| 手势 | 触发与结束 |
|---|---|
| `press` | 按下即开始，正常松开结束 |
| `release` | 松开时生效，短按或双击已经消费时跳过 |
| `short` | 松开时确认。存在同目标双击候选时等待双击窗口结束 |
| `long` | 按住达到 500 毫秒开始 |
| `double` | 350 毫秒内同一目标满足同一组合的两次点击，只确认一次 |
| `drag` | 指针移动达到节点的 `drag-threshold` 后开始，默认 4 个 GUI 逻辑像素 |

`press`、`long` 和 `drag` 使用 `BEGIN → UPDATE → END/CANCEL`，每次接手只有一个终态。其他手势只交付一次 `END`。组合条件提前失效时取消，补按修饰键不能在原操作中追加候选。跨节点移交持续手势时取消旧处理者，新处理者沿用操作编号，首次位移为零，避免重复激活。短按和双击保留按下时采集的目标，使用 [SampleSource](../../sub_system/html/input/SampleSource.java) 比较目标身份。

## 装载和分发

1. 打开界面的宿主通过 [DatabaseRegistry](../../database/DatabaseRegistry.java) 异步读取按键表。无人机将 [DroneView.KEYBINDINGS](../../dashboard/drone/DroneView.java) 交给控制包客户端下属文件处理方法。取得的 [DataObject](../../DataObject.java) 保留原始字段名和声明顺序。文件缺失时使用空表，配置无效时不接管相机。
2. 宿主用 `gui.create(layers, data.with(GuiVM.KEYBINDINGS, table))` 把表交给当前 [GuiVM](../GuiVM.java)。只在打开时取表，修改后重新打开生效。窗口缩放或背包暂时覆盖后复用原表。H 键选包页不继承当前包的快捷键。
3. GuiVM 只向最上方的激活层投递。支持 [GuiKeyTarget](GuiKeyTarget.java) 的层收到 [GuiKeyInput](GuiKeyInput.java)，由接收层选择行为并识别目标相关手势。每个实例独立维护按下、捕获和延迟确认状态。处理物理输入时不再查文件或请求服务端。
4. HTML 将行为适配为 [GuiInputFrame](../../sub_system/html/input/GuiInputFrame.java)，交给组件或节点已装配的 HTML 事件。`onclick` 只处理激活帧，`ondrag` 可接收全程。Lua 原有形参顺序不变，绑定输入的首个变参提供 `input` 快照。脚本沿用原 GuiVM 上下文和现有 Lua 调度器。
5. 每个前台输入周期交付 `TICK`，没有鼠标移动也能确认长按和延迟短按。窗口失焦、切换激活层、界面被覆盖或关闭时取消旧捕获和待确认操作。节点被移除时只取消相关操作。V 的实际切换键和 Esc 优先保留给宿主，未消费输入交还宿主，任何情况下都不继续传给下层。

## 游戏内自检

通过 `-PkeyBindingsCheck=true` 运行隔离的 Minecraft 开发客户端。测试把旧试玩包的 13 条声明原样放入 `keybindings.json`。测试组件记录选择器和物品格的行为键、操作编号与阶段。页面按钮走实际的 Lua 事件和无人机移动指令。校验还覆盖文件名、冷启动时的解析错误和重新打开后的改绑。

```powershell
gradle --offline --no-configuration-cache -I src/test/gradle/database-client-check.gradle -PkeyBindingsCheck=true runDatabaseClientCheck
```

本轮报告位于 `build/database-client-check/<本轮编号>/result.txt`，成功时以 `PASS` 结束。
