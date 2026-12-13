package org.blackhuhu.commandsystem.api.sub_system.html.tree.render;

import net.minecraft.network.chat.FormattedText;

import java.util.List;

/** 文本测量与断行。宽度和行高使用 GUI 逻辑像素，测量器不持有节点或画笔。 */
public interface TextMetrics {
    int width(String text);

    /** 单行高度，必须为正数。 */
    int lineHeight();

    int width(FormattedText text);

    /** 在给定宽度内分行，保留行内格式。 */
    List<FormattedText> split(String text, int width);

    /** 取得给定宽度内可容纳的文本前缀。 */
    FormattedText headByWidth(FormattedText text, int width);
}
