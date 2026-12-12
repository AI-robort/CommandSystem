package org.blackhuhu.commandsystem.api.html.file;

/**
 * 用于筛选可能复用的内容，命中后仍须核对实际内容。
 *
 * @param length 参与比较的字符串长度，按 Java UTF-16 代码单元计
 * @param digest 该字符串按 UTF-8 编码后的 SHA-256 小写十六进制摘要
 */
public record ContentFeature(int length, String digest) {}
