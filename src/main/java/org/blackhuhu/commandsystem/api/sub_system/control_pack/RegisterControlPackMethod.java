package org.blackhuhu.commandsystem.api.sub_system.control_pack;

import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.FileModule;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 将带 {@link Version} 的下属类登记到 {@link ControlPack}，遵循 {@link FileModule} 的约定。
 * 例如类上标注 {@code @RegisterControlPackMethod(key = "ui", folder = "pages", side = Side.CLIENT)}，
 * 方法上标注 {@code @DataGetter(key = "<name>.html", side = Side.CLIENT)}。
 * 选择自定义目录包 {@code custom:demo} 后读取 {@code controlPack:pages/main.html} 时，
 * 服务端从 {@code config/command_system/custom/demo/client/pages/main.html} 提供原文，
 * 客户端处理方法在本机执行。服务端本地方法的同一模板只匹配包内 {@code server/pages/main.html}。
 * 选包由当前账号的绑定决定，未选包时不回退到配置根。处理方法不能改变文件的公开范围。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RegisterControlPackMethod {
    /** 控制包根下的子模块键，用于选版、查找和声明上级。 */
    String key();

    /**
     * 同一控制包注册树中的直属上级注册键，留空表示直接注册到 {@link ControlPack}。
     * 上级缺失、跨根或形成循环时拒绝装配。此处不能指定实际包键。
     */
    String parent() default "";

    /**
     * 在上级目录下的单段文件夹名，留空继承上级目录。命名约束见
     * {@link org.blackhuhu.commandsystem.api.database.RegisterDatabase#folder()}。
     * 文件模板相对本层目录，实际根仍由选包和逻辑端确定。只解析包内相对键，
     * 不在玩家包、ZIP、展示副本或模组资源中建目录，也不获取预览或私有文件权限。
     */
    String folder() default "";

    /** 子模块的装配端。{@link Side#COMMON} 在两端分别装配。 */
    Side side();
}
