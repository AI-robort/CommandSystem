package org.blackhuhu.commandsystem.api.html.layout;

/** 解析声明、测量、排列、定位和发布几何的固定次序。 */
public enum LayoutPhase {
    RESOLVE, MEASURE, ARRANGE, POSITION, FINALIZE;

    public int order() { return ordinal(); }
}
