package org.blackhuhu.commandsystem.api.sub_system.html.layout;

/**
 * LayoutPhase —— 排布流水线的固定阶段，执行顺序由枚举常量顺序决定。
 *
 * <p>阶段骨架写死，注册方法只决定自己属于哪个阶段、以及同阶段内的先后：
 * <ol>
 *   <li>{@link #RESOLVE}：字符串解析成数值/枚举，确立 display、盒模型与尺寸来源；</li>
 *   <li>{@link #MEASURE}：确定本节点可用空间与内容尺寸，标记 {@code auto}；</li>
 *   <li>{@link #ARRANGE}：排列子盒（横纵、换行），需要子尺寸；</li>
 *   <li>{@link #POSITION}：relative 偏移与 absolute / fixed 脱流定位；</li>
 *   <li>{@link #FINALIZE}：回填 {@code auto}、写 frame / window / canvas、公布溢出。</li>
 * </ol>
 */
public enum LayoutPhase {
    RESOLVE(0),
    MEASURE(1),
    ARRANGE(2),
    POSITION(3),
    FINALIZE(4);

    private final int order;

    LayoutPhase(int order) {
        this.order = order;
    }

    /** 固定阶段顺序，小的先执行。 */
    public int order() {
        return order;
    }
}
