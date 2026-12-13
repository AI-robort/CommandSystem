package org.blackhuhu.commandsystem.api.sub_system.html.item;

import net.minecraft.resources.ResourceLocation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标记卡槽四角的自动注册方法。声明类须公开，方法签名为
 * {@code public static void register(ItemSlotOverlayRegistry registry, ResourceLocation templateId)}，方法名自定。
 * 第二个参数是从 {@link #value()} 解析出的 {@link ResourceLocation} 模板 ID，登记渲染器时使用该 ID。
 *
 * <p>发现方法后，在物理客户端初始化时由客户端主线程调用一次。注册方法可依次登记卡种、
 * 各角读取器和各角渲染器。读取与绘制回调随卡槽绘制执行。
 *
 * <p>可以拆成多个方法登记。较小的 {@link #order()} 先执行，同序号按声明类全名和方法名排序。
 * 同一卡种分开登记时，先登记卡种，再登记其读取器和渲染器。左下角按实际登记读取器的顺序排列。
 *
 * @see ItemSlotOverlayRegistry
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface RegisterItemSlotOverlays {

    /** 渲染模板的完整命名空间 ID，例如 {@code example:compact}。多个入口可共同定义同一模板。 */
    String value();

    /** 自动注册方法的调用顺序，数值小的先执行。 */
    int order() default 0;
}
