package org.blackhuhu.commandsystem.api.html.tree.box;

/** 单位为 GUI 像素的矩形。宽高非负，坐标原点由 frame、window 或 canvas 决定。 */
public record RenderArea(int x, int y, int w, int h) {}
