package org.blackhuhu.commandsystem.api.gui_vm.input;

/** 渲染层命中链上的一个目标。普通层可以直接以自身为唯一目标，复杂层可返回组件和父级。 */
public interface GuiKeyTarget {
    /** 层内唯一且稳定的身份对象，使用引用相等判断。重排和写时复制保留同一身份。 */
    Object identity();

    /** 已装配好的行为处理方法。未实现该行为时返回 null，不参与该手势的竞争。 */
    GuiActionHandler action(String actionKey);

    /** 目标允许开始拖动的最小距离，单位为 GUI 逻辑像素，必须为有限非负数。 */
    double dragThreshold();

    /** 需要区分目标内部的格子或实体时提供采样器，否则返回 null。 */
    SampleSource sampleSource();
}
