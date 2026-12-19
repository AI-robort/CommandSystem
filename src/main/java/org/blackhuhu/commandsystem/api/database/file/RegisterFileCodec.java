package org.blackhuhu.commandsystem.api.database.file;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 直接标注在 {@code public static} 读写方法上，每个方法独立声明文件后缀。
 * 例如只支持读取 PNG 时，在读取方法上标注 {@code @RegisterFileCodec("png")} 即可。
 *
 * <p>按方法签名区分 {@link DataFileReader.Reader} 和 {@link DataFileReader.Writer}，
 * 方法名不限。同一后缀的读取和写入分别按所属类声明的
 * {@link org.blackhuhu.commandsystem.api.util.version.Version} 选版。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface RegisterFileCodec {
    /** 必填的文件后缀，不带前导点。 */
    String value();
}
