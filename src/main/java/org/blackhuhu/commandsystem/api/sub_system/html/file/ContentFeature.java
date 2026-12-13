package org.blackhuhu.commandsystem.api.sub_system.html.file;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

/** 全段内容的字符长度与 SHA-256 特征；命中后仍按实际内容确认复用，不以哈希替代相等判断。 */
public record ContentFeature(int length, String digest) {
    public ContentFeature {
        if (length < 0) throw new IllegalArgumentException("内容长度不能为负");
        Objects.requireNonNull(digest, "digest");
    }

    public static ContentFeature of(String content) {
        Objects.requireNonNull(content, "content");
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8));
            return new ContentFeature(content.length(), HexFormat.of().formatHex(digest));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("运行环境缺少 SHA-256", failure);
        }
    }
}
