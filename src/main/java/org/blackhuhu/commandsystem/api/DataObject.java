package org.blackhuhu.commandsystem.api;

import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.data.LocalValue;
import org.blackhuhu.commandsystem.api.data.Value;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

/**
 * 跨模块传递的只读数据快照。字段名区分大小写，非空且唯一。
 * 字段顺序、类别及 {@link DataValue} 内容在构建后固定。{@link LocalValue} 只固定本端引用的身份。
 * 构建和解包时关联本端类型索引，索引本身不参与传输。
 * 枚举字段无需解码。路径读取只展开途经的子对象，取得末级 Value 无需解码其内容。
 * 调用来源、会话权限和运行时对象由宿主上下文提供。
 *
 * <p>单字段读写和删除方法的 key 均为点分路径。例如 {@code position.x} 指向
 * position 子对象中的 x。路径中用 {@code \.} 表示字段名中的点，用 {@code \\}
 * 表示反斜杠。Java 字符串 {@code "position\\.x"} 表示单个名为 position.x 的字段。
 * 空段、未知转义、末尾孤立反斜杠和超限路径均抛出 IllegalArgumentException。
 * 只穿过结构化子对象。中途遇到本地引用、标量、显式空值或列表时抛出 IllegalArgumentException，
 * 不自动替换已有值。数字段按字段名处理。Map 原始键、增量字段和协议字段不解析路径。
 *
 * <p>构建器、with、without、merge 和 apply 只生成快照，不修改已有数据或写回存储。
 * 没有变化时可返回原快照。嵌套对象及列表不得成环，未改变的字段可在不同快照之间共享。
 * 显式空值、字段缺失和增量删除互相独立。比较新旧快照可直接调用 {@link #diff(DataObject)}。
 *
 * <p>更新数据库中的业务数据须通过已授权的数据句柄调用写桥。由桥校验请求并暂存新快照，
 * 事务提交成功后才发布并置脏。已交付的快照保持原值，调用方重新读取才能得到新快照。
 * 本地引用指向的 Java 对象由所属模块管理，不提供其内部状态的历史副本。
 */
public interface DataObject {
    /** 本端快照的固定戳。读取、转换、生成差量或发布其他快照均不改变它。 */
    Stamp stamp();

    /** 可传输字段的修订标识。仅替换本地字段时沿用原标识。网络往返保留该 UUID，用于匹配基线。 */
    UUID revision();

    /** 只保留修订标识、可传输字段的顺序及版本，供无需持有原快照时计算差量。 */
    Baseline baseline();

    /** 本端差量基线。不持有业务对象，也不复制或编码字段内容。 */
    interface Baseline {
        /** 采集时的对象修订标识。 */
        UUID revision();

        /**
         * 与同端目标快照比较，按 {@link DataObject#diff(DataObject)} 的协议生成差量。
         * 新增或版本不同的可传输字段进入 set。
         */
        DataObject diff(DataObject target);
    }

    /** 返回当前层的只读字段表，包含两类字段，保留原始字段名与插入顺序。 */
    Map<String, Value> values();

    /** 路径任一段缺失时返回 empty。末级显式空值由专用类型的 DataValue 表示。 */
    Optional<Value> get(String key);

    /**
     * 取得可传输字段本身，允许显式空值。可读取其类型、字节与快照戳。
     * @throws NoSuchElementException 路径缺失
     * @throws IllegalArgumentException 路径非法或目标为本地引用
     */
    DataValue getDataValue(String key);

    /**
     * LocalValue 校验类型后直接返回原始实例，包括显式作为本地引用写入的数组或集合。
     * DataValue 按协议类型转换为 Java 值，修改取出的可变副本不会暗中改变快照。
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

    /** 数据列表保持下标，元素均为 DataValue。元素中的子对象可包含本地字段。 */
    List<DataValue> getList(String key);

    /** 创建缺失的中间对象，替换或追加末级字段。仅重建沿途对象，保留兄弟字段。 */
    DataObject with(String key, Object value);

    /** 创建或替换一个本地引用字段，沿用 {@link Builder#putLocal} 的引用语义。 */
    DataObject withLocal(String key, Object reference);

    /** 按指定协议类型和版本写入普通数据。 */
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
     * 两侧先递归排除本地字段，set、remove 和 order 仅描述可传输数据。原数据字段改为本地
     * 引用时删除接收端的旧值，反向切换时写入新值。仅本地存在的键名不进入差量。
     * 以当前快照为基线，计算到目标快照的变化。两个输入快照都保持原值。
     */
    DataObject diff(DataObject target);

    /**
     * 根据增量生成带目标修订标识的快照，原快照保持不变。未提及的字段保持原值，set 中的空值不是删除。
     * 本地字段不参与协议排序。增量不得注入本地引用，或直接覆盖、删除接收方的本地字段。
     * @throws IllegalStateException 基线不匹配，调用方需重新同步
     * @throws IllegalArgumentException 增量结构错误、键冲突、含本地引用、重复删除、删除不存在的键或顺序非法
     */
    DataObject apply(DataObject delta);

    /** 按原顺序创建独立构建器。后续构建操作不会改变原快照。 */
    Builder toBuilder();

    /**
     * 仅供构建线程使用。单字段方法遵循 DataObject 的路径规则。写入自动创建缺失的
     * 中间对象，共用前缀的路径写入同一子对象。put 拒绝重复末级键、非法键和 Java null。
     * 普通写入按数据处理，保留原始 Java 引用须显式使用 putLocal 或 setLocal。
     * 需要显式空值时调用 putNull。
     */
    interface Builder {
        /** 复用本端已有字段，保留 DataValue 或 LocalValue 的原类别。 */
        Builder put(String key, Value value);

        /**
         * 已有 Value 保持原类别。其他 Java 输入作为 DataValue 写入。DataObject 可直接嵌套。
         * 复制字节数组、List 和字符串键 Map 的结构，容器内部的 null 转为显式空值。
         * 数据列表不接受直接的 LocalValue 元素，避免过滤时改变下标。可把整个列表作为本地引用写入。
         * 拒绝循环和超限。无法转换的普通数据必须报错，不自动降级为本地引用。
         */
        Builder put(String key, Object value);

        /**
         * 保留非空 Java 对象的原始引用，包括已有编解码器的类型。不复制、不推断协议类型。
         * @throws IllegalArgumentException 路径非法、重复写入或 reference 为 null
         */
        Builder putLocal(String key, Object reference);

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

        /** 按指定类型和版本写入普通数据，写入时核对 Java 类型。 */
        Builder put(String key, DataType type, Object value);

        Builder putNull(String key);

        /** 替换已有字段或追加新字段，推断规则与 put 相同。 */
        Builder set(String key, Object value);

        /** 按 {@link #putLocal} 规则替换已有字段或追加新的本地引用。 */
        Builder setLocal(String key, Object reference);

        /** 移除末级字段，不存在时无操作，不创建或清除父对象。 */
        Builder remove(String key);

        /** 生成只读快照。后续构建操作不改变已返回的快照。 */
        DataObject build();
    }
}
