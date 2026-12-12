package org.blackhuhu.commandsystem.api.html.layout;

import org.blackhuhu.commandsystem.api.html.tree.box.RenderBox;

import java.util.Iterator;

/** 排布栈的一帧，保留当前计划和待访问的直接子盒。 */
public interface LayoutFrame {
    LayoutPlan plan();
    Iterator<? extends RenderBox> children();
}
