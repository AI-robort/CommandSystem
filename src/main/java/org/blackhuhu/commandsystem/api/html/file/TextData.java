package org.blackhuhu.commandsystem.api.html.file;

/** 混排内容中的文本片段，与显式的 {@code <text/>} 元素分别表示。 */
@FunctionalInterface
public non-sealed interface TextData extends ContentNode {
    /** 文本原值，保留相邻元素之间的有效空白。 */
    String text();
}
