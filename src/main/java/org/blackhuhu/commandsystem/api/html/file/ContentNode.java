package org.blackhuhu.commandsystem.api.html.file;

/** 模板文档中的一个元素或文本片段。两者在 {@link ElementData#children()} 中按原文交错排列。 */
public sealed interface ContentNode permits ElementData, TextData {}
