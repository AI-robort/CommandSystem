# 无人机指挥视角

在 H 键页面选中带有主页面的控制包，在世界内按 V 调用后端指令 `drone toggle`。V 是默认快捷键，可在游戏设置中更改。

- 后端模块初始化时为当前世界创建一架本地无人机。只查询模块不会切换相机。
- 再按 V 返回玩家视角。无人机在当前位置待机，释放远处的临时区块票和页面。玩家走动后再按 V，会恢复同一架无人机的位置、朝向和缩放。
- 打开背包等界面临时遮住画面时，原屏幕、GuiVM 和主页面引用继续保留。Esc 彻底退出，下次重新从玩家附近开始。

[DroneState](../../database/drone/DroneState.java) 保存客户端视角快照，切号、换包、死亡、换世界、断连和模块释放都会清空。

## 控制包入口

[DroneView.GUI](DroneView.java) 为入口键 `drone`。宿主使用已选包的 GuiVM 视图，从 [build.json](../../database/command_system/build_config/README.md) 的 `client_build.gui.drone` 取得实际配置。玩家选包还需要服务端入口 `server_build.lua.main`。具体文件名由包作者决定，目录包、ZIP 和资源控制包沿用[同一规则](../../sub_system/control_pack/selection/README.md)。

无人机按[GuiVM 配置协议](../../gui_vm/config/README.md)传入 `pack` 和初始坐标 `x`、`y`、`z`。等首版配置与观察区块都就绪后再切相机。换包或切号必须结束旧会话。入口重定向后保留主界面引用和 GuiVM ID，不强制使用 HTML。初次装配失败保持玩家视角，热更新失败保留上次成功的配置。

[DroneScreen](../../../dashboard/drone/DroneScreen.java) 和内置包已使用该入口，按键表在 GUI 配置内声明。客户端的 `builtin/` 展示副本不参与加载。现有 HTML 示例可参考[边境前哨](../../../../../../../resources/data/commandsystem/control_pack/packs/frontier/drone_selector/pages/main.html)。

两个示例包的按钮栏居中贴在屏幕底边。自定义页面也可设置全高容器，使用 `display: flex`、`direction: column` 和 `justify-content: flex-end`。容器内的内容超高时沿用原有的滚动规则。

[按键绑定](../../gui_vm/input/README.md) 由当前 GUI 入口的可选 `keybindings` 字段声明。省略时使用默认输入。V 的实际绑定和 Esc 优先由宿主处理。

## 从 HTML 组件控制相机

通过本页的 `command.exec` 调用[无人机指令](../../../auto_register/drone/DroneCommands.java)。后端自动核对发起指令的界面。回执中的 `data.accepted` 表示是否受理。移动到未加载位置还需要等待区块。

| 调用示例 | 效果 |
|---|---|
| `drone move 8 0 0 500` | 沿世界 X 正方向平滑移动 8 格，时长 500 毫秒。连续输入累计到目标坐标 |
| `drone teleport 128 96 -32` | 在当前维度将相机眼部切到绝对坐标，保留朝向 |
| `drone zoom 1` | 拉近一档。负数拉远。滚轮优先交给页面组件，未消费的滚动用于缩放 |

```html
<template>
    <button text="向东" onclick="if button == 0 then command.exec('drone move 8 0 0 500') end"/>
</template>
```

## 地形与实体

服务端保留玩家本体及原版玩家区块票。无人机单独申请临时区块票，发块中心和实体跟踪原点随相机移动。服务端视距和模拟距离分别生效。移动不会传送玩家。退出后归还临时票据，原版恢复以玩家为中心发块。

[TerrainView](../../database/terrain/TerrainView.java) 是服务端账号库的内存模块。观察只保留已发送区块的弱引用，查询当前位置及相邻八个区块的地表高度。查询不会产生加载或写入磁盘。

## 游戏内自检

使用 JDK 21 和 Gradle 8.8，在项目根执行以下任务。测试使用独立游戏目录和临时超平坦世界。每次运行的报告位于 `build/database-client-check/<本轮编号>/result.txt`。

```powershell
gradle --offline --no-configuration-cache -I src/test/gradle/database-client-check.gradle -PdroneCheck=true runDatabaseClientCheck
```

独立服联机自检在本机启动两个进程，使用单独的测试目录。离线开发服只监听 `127.0.0.1` 的临时端口，测试结束后自动关闭。客户端经 TCP 连接并选择两个示例包。检查内容包括 V 键往返、远处区块、方块变更、同一实体的渲染与移动、底栏位置及点击。两端报告保存在 `build/drone-network-check/<本轮编号>/` 下的 `server.txt` 和 `client.txt`。

```powershell
gradle --offline --no-configuration-cache -I src/test/gradle/drone-network-check.gradle runDroneNetworkCheck
```
