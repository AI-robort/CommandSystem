/**
 * 无人机指挥视角的客户端实现包。按键、相机会话和控制包页面遵循
 * {@link org.blackhuhu.commandsystem.api.dashboard.drone.DroneView} 的生命周期。
 * 进入视角自动打开无人机 Screen。每个 Screen 在会话期间固定持有已选控制包的
 * {@link org.blackhuhu.commandsystem.api.dashboard.drone.DroneView.MainPage} 和对应 GuiVM。
 * 客户端根据本地世界判断画面是否就绪，地形观察数据由服务端 Database 管理。
 */
package org.blackhuhu.commandsystem.dashboard.drone;
