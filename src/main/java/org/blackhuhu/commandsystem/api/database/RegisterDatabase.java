package org.blackhuhu.commandsystem.api.database;

import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 注册一个实现 {@link Module} 的数据存储类。类自行定义存储结构和业务接口，
 * 可以持有任意 Java 对象。模块内部通过 {@link Module#get} 传入注册键和业务接口类型，
 * 取得已初始化的存储实例，直接调用该接口的方法。参数与返回值由业务接口自行定义。
 *
 * <p>例如代码页库可以提供接收文件名、直接返回代码页对象的 load 方法。
 * 对外提供快照的下属方法标注 {@link DataGetter}，可按需接收 {@link DirtyMarkTransfer}。
 * 文件数据库实现 {@link FileModule}，与其他存储平级登记。下属类使用 {@link RegisterFileMethod}。
 * 仅提供自定义读取能力的存储仍可单独实现 {@link FileSource}。新实例就绪后按 {@link Bake}
 * 声明启动独立预热和匹配文件的预热。未声明任何数据获取方法的存储类也可按接口取用。
 *
 * <p>自动注册按逻辑端及模块键选择 {@link org.blackhuhu.commandsystem.api.util.version.Version}
 * 胜出类。注册桥只向本端 {@link DatabaseRegistry} 主表登记一次。
 * {@link ModuleHandle} 的归属和创建时机如下。
 * <ul>
 *     <li>客户端按需创建，每个注册键一份，供本客户端的界面和本地方法共用。</li>
 *     <li>服务端在获准的账号范围内按需创建。同一账号复用，不同账号独立。</li>
 * </ul>
 * 单人游戏的客户端和内置服务端也相互独立。需要隔离的状态应保存在实例字段中。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RegisterDatabase {
    /**
     * 非空白且不含冒号的数据库注册键，区分大小写。文件来源与其全部下属项共用此读取前缀。
     */
    String key();

    /**
     * 本存储在 Database 项目根下的单段目录名。普通磁盘文件数据库必须指定独立目录。
     * 例如 {@code key = "CustomGuiSetting", folder = "custom_gui_setting"} 时，
     * {@code CustomGuiSetting:main.html} 只读取 {@code config/command_system/custom_gui_setting/main.html}。
     * 根目录名不进入文件模板。该目录内的文件和任意深度的子目录都沿用本模块的前缀。
     * 空串不产生目录，也不会将整个项目目录开放为文件来源。
     * 非文件存储声明目录不会自动获得文件读取能力。
     *
     * <p>目录名禁止分隔符、点段、来源前缀、参数、通配符、文件系统别名及目录链接。
     * 各模块的目录归属不能冲突。这些约束只用于注册和创建目录。
     */
    String folder() default "";

    /**
     * 本层额外准备的直属目录，每项为一个合法单段名。留空的 {@link #folder()} 以项目根为起点。
     * 只创建目录，不添加读取前缀、处理方法或权限。控制包在这里声明 custom 和 builtin，
     * 下属的文件模板仍以实际选包为根。仅采用本端胜出声明，不构造存储实例。
     */
    String[] folders() default {};

    /**
     * {@link Side#CLIENT} 只装配客户端，{@link Side#SERVER} 只装配服务端。
     * {@link Side#COMMON} 将同一个存储类分别装配在两端，双方独立持有数据，不自动同步。
     * 具体读取方法的可见范围由 {@link DataGetter#side()} 决定。
     */
    Side side();
}
