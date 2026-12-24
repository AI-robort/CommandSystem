package org.blackhuhu.commandsystem.api.subsystem.html.render;

/**
 * Minecraft 缩放后的 GUI 矩形。左上边界可命中，右下边界不包含在内。
 * 任一尺寸为零时不可命中，坐标原点由提供该区域的接口说明。
 *
 * @param x 左边缘横坐标
 * @param y 上边缘纵坐标
 * @param w 非负宽度
 * @param h 非负高度
 */
public record RenderArea(int x, int y, int w, int h) {}
