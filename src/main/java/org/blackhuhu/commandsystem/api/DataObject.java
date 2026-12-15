package org.blackhuhu.commandsystem.api;

import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

/**
 * 跨模块传递的有序字段表。字段名区分大小写，非空且唯一。
 * 字段表结构只读，字段内部允许持有本地 Java 引用。数据提供者负责协调可变引用的读写，
 * 确认内容改变后显式提交。构建和解包时关联本端类型索引，索引本身不参与传输。
 * 枚举字段无需解码。路径读取只展开途经的子对象，取得末级 DataValue 无需解码其内容。
 * 调用来源、会话权限和运行时对象由宿主上下文提供。
 *
 * <p>单字段读写和删除方法的 key 均为点分路径。例如 {@code position.x} 指向
 * position 子对象中的 x。路径中用 {@code \.} 表示字段名中的点，用 {@code \\}
 * 表示反斜杠。Java 字符串 {@code "position\\.x"} 表示单个名为 position.x 的字段。
 * 空段、未知转义、末尾孤立反斜杠和超限路径均抛出 IllegalArgumentException。
 * 只穿过子对象。中途遇到标量、显式空值或列表时抛出 IllegalArgumentException，
 * 不自动替换已有值。数字段按字段名处理。Map 原始键、增量字段和协议字段不解析路径。
 *
 * <p>结构修改沿路径复制，未改变的字段复用原 DataValue。共享字段在提交后通知仍持有它的
 * 所有父对象。新结构不再持有已移除字段。嵌套对象和列表不得成环。外部修改原始引用时
 * 不自动涨戳。显式空值、字段缺失和增量删除互相独立。
 * 需要历史数据的持有者应保存独立值。只需要计算差量时使用 {@link #baseline()}。
 */
public interface DataObject {
    /** 整体生产戳的只读快照，只在本端运行期使用。读取、转换或生成差量均不改变它。 */
    Stamp stamp();

    /** 每批已提交的内容或顺序变更产生新 UUID。网络往返保留该标识，只用于匹配基线。 */
    UUID revision();

    /**
     * 批量提交已由调用方确认的 Java 引用内部变化。路径按 {@link #get(String)} 解析。
     * 先校验整批，再按字段身份去重。只提交持有最新 Java 表示的字段，不转换旧容器。
     * 相关字段同步更新生产戳和 Java 消费戳，再沿嵌套关系通知父级。同一批中每个受影响的
     * 对象只更新一次整体戳和修订标识，未变的兄弟字段继续复用。空批次无操作。
     *
     * @throws NoSuchElementException 任一路径缺失
     * @throws IllegalArgumentException 路径非法或指向显式空值
     * @throws IllegalStateException 目标没有当前版本的 Java 表示
     * @throws UnsupportedOperationException 目标包含只读字段，整批保持原状
     */
    void markChanged(String... paths);

    /**
     * 留存当前修订标识、字段顺序及各字段版本，供后续原地修改后计算差量。
     * 不持有业务对象，不加载转换器，不复制或编码字段内容。
     */
    Baseline baseline();

    /** 本端差量基线。只保留比较依据，不提供旧值回读。 */
    interface Baseline {
        /** 采集时的对象修订标识。 */
        UUID revision();

        /**
         * 与目标当前版本比较。新增或已提交变更的字段进入 set，删除和顺序遵循
         * {@link DataObject#diff(DataObject)} 协议。同一引用在采集后涨戳也能识别。
         * 目标须使用同一端的版本体系。生成的差量须在目标下一次提交前交付或编码。
         */
        DataObject diff(DataObject target);
    }

    /** 返回当前层的只读字段表，保留原始字段名与插入顺序。 */
    Map<String, DataValue> values();

    /** 路径任一段缺失时返回 empty。末级显式空值由专用类型的 DataValue 表示。 */
    Optional<DataValue> get(String key);

    /**
     * 读取指定 Java 类型的值。已有本地引用直接返回，无需注册转换器。
     * 字节数组和只读发布数据中的可变值按副本交付。原地修改本地引用后由提供者调用 {@link #markChanged}。
     * @throws NoSuchElementException 字段缺失
     * @throws IllegalArgumentException 显式空值、缺少转换器、类型不符或内容损坏
     */
    <J> J get(String key, Class<J> expectedType);

    /** 以下快捷读取方法沿用带类型 get 的错误规则。 */
    String getString(String key);

    /** 只接受整数，不截断浮点数。超出 int 范围时抛出 ArithmeticException。 */
    int getInt(String key);

    long getLong(String key);

    double getDouble(String key);

    boolean getBoolean(String key);

    DataObject getObject(String key);

    /** 保留元素顺序和各自类型，访问列表本身不要求解码所有元素。 */
    List<DataValue> getList(String key);

    /** 创建缺失的中间对象，替换或追加末级字段。仅重建沿途对象，保留兄弟字段。 */
    DataObject with(String key, Object value);

    /** 指定完整类型键与版本，首次转换时才校验转换器。 */
    DataObject with(String key, DataType type, Object value);

    /** 删除末级字段，保留清空后的父对象。路径不存在时保留原快照。 */
    DataObject without(String key);

    /**
     * 浅合并。后者同名字段整体覆盖原值，显式空值也覆盖。新增字段按后者的顺序追加。
     * 嵌套对象和列表也按整个字段替换，不隐式拼接或删除。
     */
    DataObject merge(DataObject overrides);

    /**
     * 返回可直接走普通对象传输的增量。baseRevision 和 targetRevision 是 UUID 字符串，
     * set 是新增或替换的字段对象，remove 是删除键列表。仅当上述操作无法还原
     * 目标顺序时，附上完整的 order 键列表。这些键只属于增量外层，业务键同名也不冲突。
     * 比较两个对象当前已提交的版本，不强制编码本地字段。共享同一字段时无法回溯旧状态，
     * 需要在原地修改前先用 {@link #baseline()} 保留基线。
     */
    DataObject diff(DataObject target);

    /**
     * 原子应用增量并保留目标修订标识。未提及的字段保持原值，set 中的空值不是删除。
     * @throws IllegalStateException 基线不匹配，调用方需重新同步
     * @throws IllegalArgumentException 增量结构错误、键冲突、重复删除、删除不存在的键或顺序非法
     */
    DataObject apply(DataObject delta);

    /** 复制字段引用到独立构建器，保留原顺序。共享字段的提交仍对双方可见。 */
    Builder toBuilder();

    /**
     * 仅供构建线程使用。单字段方法遵循 DataObject 的路径规则。写入自动创建缺失的
     * 中间对象，共用前缀的路径写入同一子对象。put 拒绝重复末级键、非法键和 Java null。
     * Map、List 的结构和字节数组在写入时复制。普通 Java 对象保留引用。
     * 需要显式空值时调用 putNull。
     */
    interface Builder {
        /** 复用本端已有字段，包括没有本地转换器的值。 */
        Builder put(String key, DataValue value);

        /**
         * 将 Java 数据包装成 DataValue。支持未注册的本地对象，不查询转换器。
         * DataObject 可直接嵌套。递归收集 List 和字符串键 Map，容器内部的 null 转为显式空值。
         * 拒绝循环和超限。类型缺失或歧义在需要转换时报告。
         */
        Builder put(String key, Object value);

        /**
         * 按 Map 的迭代顺序批量添加顶层字段。键原样保留，包括点与反斜杠。非空值按 put 规则处理，
         * null 值等同于 putNull。写入完成后修改源容器的结构不会改变字段表。
         * @throws IllegalArgumentException 键非法、与已有键重复或任一字段转换失败。
         *         整批拒绝，构建器保持调用前的状态。
         */
        Builder putAll(Map<String, ?> fields);

        /**
         * 将输入 Map 的顶层键按点分路径批量添加，值中嵌套 Map 的键仍按原名处理。
         * 允许 position.x 与 position.y 共用父对象。批内同一路径重复、一路径为
         * 另一路径的完整前缀（例如 a 和 a.b）或与已有数据冲突时，与遍历顺序无关，
         * 整批拒绝并保持原状态。空值处理与 putAll 相同。
         * @throws IllegalArgumentException 路径非法、发生冲突或任一字段转换失败
         */
        Builder putPaths(Map<String, ?> fields);

        /** 按指定类型和版本写入，实际转换时核对 Java 类型。 */
        Builder put(String key, DataType type, Object value);

        Builder putNull(String key);

        /** 替换已有字段或追加新字段，推断规则与 put 相同。 */
        Builder set(String key, Object value);

        /** 移除末级字段，不存在时无操作，不创建或清除父对象。 */
        Builder remove(String key);

        /** 生成独立字段表。后续构建操作不改变已返回的表结构。 */
        DataObject build();
    }
}
