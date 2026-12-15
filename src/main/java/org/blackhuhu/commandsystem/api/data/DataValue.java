package org.blackhuhu.commandsystem.api.data;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.squiddev.cobalt.LuaValue;

import java.util.Optional;

/**
 * 一个字段的三种表示共享一个生产戳。每种表示独立保存结果和实际采用的消费戳。
 * 首次写入只填充来源容器。任一来源提交变更后，只同步该容器的消费戳，
 * 另外两种保留旧戳。消费戳与生产戳相同才可复用。
 *
 * <p>只在请求的表示缺失或过期时转换。优先使用最新的 Java 值，
 * Lua 和二进制之间经 Java 中转，每步成功后复用中间结果。
 * 转换、查询戳和读取均不推进生产戳，也不通知父对象。失败的步骤不发布结果。
 * 并发转换不能覆盖更新的提交，过期结果不得作为当前版本返回。
 *
 * <p>一次业务提交同步更新所有仍持有该字段的 {@link DataObject}，包括嵌套对象的祖先。
 * 调用者负责判定是否真正变更，并协调原地写入与读取。不能依靠引用相等检测原地修改。
 * 共享字段时，所有持有方都能看到该提交。只修改某个父对象时使用
 * {@link DataObject#with(String, Object)} 替换那个字段。拒绝通过嵌套对象或列表形成环。
 * 宿主明确发布为只读的字段拒绝所有提交，抛出 {@link UnsupportedOperationException}。
 * 此类字段的可变内容由发布方隔离，不能通过取出的 Java 引用反向修改已发布数据。
 */
public interface DataValue {
    /** 同一字段的三个容器。 */
    enum Form { JAVA, LUA, BINARY }

    /** 取得本次读取的生产戳。已返回的戳不会随下一次修改而改变。 */
    Stamp stamp();

    /** 指定容器上一次成功采用的戳。尚未填充时为空，不触发转换。 */
    Optional<Stamp> snapshotStamp(Form form);

    /**
     * 显式查询协议类型。优先使用已声明的类型，否则按本端元数据推断，不实例化转换器。
     * 仅本地使用的对象可以没有协议类型，读写 Java 引用不调用此方法。
     * @throws IllegalArgumentException 无唯一协议类型
     */
    DataType type();

    /** 显式空值与字段缺失不同。无需查询转换器。 */
    boolean isNull();

    /**
     * 提交 Java 值，允许原地修改后提交同一引用。保留显式类型约束。
     * 本地引用不要求转换器。批量提交已有字段见 {@link DataObject#markChanged(String...)}。
     * @throws IllegalArgumentException 值为 null、结构非法或引入环
     */
    void commitJava(Object value);

    /**
     * 提交带确切协议类型的 Lua 数据。只在所属 Ref 的执行片段或安全边界调用。
     * 复制普通表，不保留脚本可改写的表、闭包、线程或运行时引用。
     * @throws IllegalArgumentException 类型冲突或值无法作为独立 Lua 数据保存
     */
    void commitLua(DataType type, LuaValue value);

    /**
     * 提交已校验来源的二进制内容，不含类型头。复制数组，保留未知类型原文。
     * 结构类型仍受对象协议的深度、元素和长度限制。
     * @throws IllegalArgumentException 类型冲突、内容超限或结构非法
     */
    void commitBytes(DataType type, byte[] bytes);

    /**
     * 按需取得当前版本的二进制内容，返回独立副本，不含类型头。
     * Java 与 Lua 的读取分别见 {@link DataCodecRegistry#toJava} 和 {@link DataCodecRegistry#toLua}。
     * @throws IllegalArgumentException 无转换路径、编码失败或内容超限
     */
    byte[] bytes();
}
