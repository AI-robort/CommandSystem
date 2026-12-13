package org.blackhuhu.commandsystem.api.sub_system.lua.lua_value;

import org.squiddev.cobalt.Constants;
import org.squiddev.cobalt.LuaError;
import org.squiddev.cobalt.LuaValue;

/**
 * ValueContainer —— Java 侧与 Lua 侧之间的值载体（数据桥）。
 *
 * <p><b>定位：</b>Java 侧流通的统一值类型。Java 侧交出 / 取回的数据一律是本
 * 容器，进出 Lua 时由它完成包装与解包——不必在 Object / LuaValue / LuaTable /
 * Map 之间来回挑选。
 *
 * <p>原始 Lua 值跟随独占执行的帧或其所属库。恢复同一协程可以更换工作线程。
 * 向其他帧、主线程或外部调用者传递数据时只取 Java 快照，不传活表。
 *
 * <p><b>两个来源、两个出口：</b>
 * <pre>
 * ofLua(LuaValue)  ← 在 Lua 线程包装：顺手转出 Java 快照并随容器一起保存
 *      toLua()  → 直返原值（同 VM 内零转换）
 *      toJava() → 已就绪的快照（任意线程可读）
 *
 * ofJava(Object)   ← 任意线程包装：只保存 Java 值
 *      toJava() → 直返原值（任意线程可读）
 *      toLua()  → 在目标 VM 的 Lua 线程重建
 * </pre>
 *
 * <p><b>线程纪律（硬约束）：</b>{@link LuaValue} 属于某个 VM，只能在它的 Lua
 * 线程上使用。据此：
 * <ul>
 *   <li>{@link #ofLua} <b>必须</b>在所属 VM 的 Lua 线程调用（要碰 Lua 对象做转换）；</li>
 *   <li>{@link #toLua} <b>必须</b>在目标 VM 的 Lua 线程调用（要在该 VM 上建表）；</li>
 *   <li>{@link #toJava} 任意线程可调（{@code ofLua} 已转好、{@code ofJava} 本就是
 *       Java 值）。</li>
 * </ul>
 * 由此"Java 侧流通容器"是安全的：Java 侧手上的容器一定已经带好了 Java 快照，
 * 不必担心它在 MC 主线程 / 网络线程被读取时会踩到 Lua 对象。
 *
 * <p><b>转换规则：</b>统一走 {@link LuaValues}（标量 / UTF-8 字符串 / 连续数组
 * 表 ↔ List / 其余表 ↔ LinkedHashMap，带嵌套深度与环引用护栏）。{@link #ofLua}
 * 的转换即深拷贝，因此容器天然是<b>值快照</b>语义——与黑板的消息语义同源。
 * 函数 / 线程 / userdata 不可转换，{@link #ofLua} 会抛 {@link LuaError}：这类值
 * 不能装进容器（需要传递时请直接使用 {@code LuaValue}）。
 *
 * <p>容器字段固定，但 {@code ofJava} 保留传入对象。跨线程传递前应复制可变集合，
 * 或保证发布后不再修改。含 Lua 值的容器仅允许外部线程取 Java 快照。
 */
public final class ValueContainer {

    /** Lua 形态：来自 Lua 时非 null（属于某个 VM，只能在它的 Lua 线程碰）。 */
    private final LuaValue lua;

    /** Java 快照：{@code ofLua} 时立即产出 / {@code ofJava} 时即为原值；nil 为 null。 */
    private final Object javaValue;

    /** 构造（两个静态工厂与 nil 共用；外部的形态约定见类说明）。 */
    private ValueContainer(LuaValue lua, Object javaValue) {
        this.lua = lua;
        this.javaValue = javaValue;
    }

    /**
     * 从 Lua 值包装（仅所属 VM 的 Lua 线程）：顺手转出 Java 快照。
     *
     * @param value Lua 值（不为 null；无值请传 {@code Constants.NIL}）
     * @return 已带 Java 快照的容器
     * @throws IllegalArgumentException value 为 null
     * @throws LuaError 值不可转换（函数 / 线程 / userdata，或超深 / 成环的表）
     */
    public static ValueContainer ofLua(LuaValue value) throws LuaError {
        if (value == null) {
            throw new IllegalArgumentException("Lua 值不能为 null；无值请传 Constants.NIL");
        }
        return new ValueContainer(value, LuaValues.toObject(value));
    }

    /**
     * 从 Java 值包装（任意线程）：只保存 Java 值，Lua 形态留到 {@link #toLua} 时重建。
     *
     * @param value Java 值（null = nil；支持标量 / String / List / Map，规则见 LuaValues）
     * @return Java 侧可直接读取的容器
     */
    public static ValueContainer ofJava(Object value) {
        return new ValueContainer(null, value);
    }

    /** 空值（Java 侧读作 null、Lua 侧读作 nil）。 */
    public static ValueContainer nil() {
        return new ValueContainer(Constants.NIL, null);
    }

    /**
     * 取 Lua 形态。来自 Lua 的值须在有权访问原始对象的执行片段或库安全边界内取回。
     *
     * <p>来自 Lua 的容器直返原值（同 VM 内零转换）；来自 Java 的容器在此刻经
     * {@link LuaValues#toValue} 重建。
     *
     * @return Lua 值（nil 得到 {@code Constants.NIL}，不为 null）
     * @throws IllegalArgumentException 来自 Java 的值不可转换（不支持的类型）
     */
    public LuaValue toLua() {
        if (lua != null) {
            return lua;
        }
        return LuaValues.toValue(javaValue);
    }

    /**
     * 取 Java 快照（任意线程）。
     *
     * <p>来自 Lua 的容器已在包装时转好（深拷贝快照，改动它不影响 Lua 侧原表）；
     * 来自 Java 的容器直返原值。
     *
     * @return Java 值（nil 得到 null）
     */
    public Object toJava() { return javaValue; }

    /** 是否为空值（Java 侧 null / Lua 侧 nil）。 */
    public boolean isNil() {
        return lua != null ? lua.isNil() : javaValue == null;
    }

    /** 是否由 Lua 值包装而来（诊断用；不代表当前线程可以安全取 Lua 形态）。 */
    public boolean isFromLua() {
        return lua != null;
    }

    @Override
    public String toString() {
        return "ValueContainer[" + (lua != null ? "lua=" + lua.typeName() : "java=" + javaValue) + "]";
    }
}
