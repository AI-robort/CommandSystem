package org.blackhuhu.commandsystem.api.database.file;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标注在实现 {@link DataFileReader.Reader} 或 {@link DataFileReader.Writer} 的类上。
 * 每个类只实现其中一个接口，提供无参构造器并直接声明
 * {@link Version}。
 *
 * <p>同一后缀的读取和写入分别选版。各端首次调用时才创建胜出的实例，
 * 后续调用复用该实例。并发读写所需的临时状态应由每次调用独立持有。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RegisterFileCodec {
    /** 必填的文件后缀，不带前导点。 */
    String value();
}
