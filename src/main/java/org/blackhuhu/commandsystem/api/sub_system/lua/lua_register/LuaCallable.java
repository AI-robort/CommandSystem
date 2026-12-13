package org.blackhuhu.commandsystem.api.sub_system.lua.lua_register;

import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.sub_system.lua.LuaModule;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaRef;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标记宿主提供的一个脚本函数。优先读取胜出宿主具体方法上的声明。
 * 具体方法未标注时，可采用其实现接口中同签名方法的唯一声明。
 * 多个接口声明不一致时要求实现方法显式消除歧义。跳过桥接及合成方法，
 * 拒绝静态方法、无法访问的实现和无法区分的同名重载。
 *
 * <p>普通方法可将 {@link LuaFunctionRegistry.Context} 声明为首个形参，
 * 由宿主提供公用参数和指令入口。保留旧版 {@link LuaRef} 注入方式，
 * 两种注入参数都不占脚本实参位，不能由脚本伪造或跨端直接传递。
 *
 * <p>业务参数和返回值经统一值转换，保留 nil 位置并检查数值范围。
 * 单次调用返回 CompletionStage 时挂起当前帧，完成后由执行器恢复原协程，
 * 不在回调线程执行 Lua。同步或异步失败均转为可由 pcall 捕获的脚本错误。
 *
 * <p>末参为 {@link DirtyMarkTransfer} 的方法支持监听。脚本末参传回调函数，
 * 注册桥在值转换前将它留在原 Ref，向 Java 方法注入本次监听的独立标记。
 * 首次读取即建立监听，向脚本返回幂等退订函数。置脏回调只安排刷新。
 * 同一监听的读取串行执行，复用原参数快照与标记。每次实际回执各排入一个新回调帧，
 * 按顺序在原 Ref 的具体值节点执行，不挂起发起帧，不在置脏线程执行 Lua。
 *
 * <p>同一路径的单次与监听方法须来自同一宿主，仅相差末尾标记，执行端和线程一致。
 * 合成一个函数容器，按实参数量和末尾函数选择唯一方法。其余冲突在注册时拒绝。
 * 退订、来源失效、Ref 关闭或目标版本失效时释放标记和回调，忽略迟到回执。
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface LuaCallable {

    /** 留空时继承宿主前缀。两处都未声明、已禁用或占用保留名时拒绝登记。 */
    String prefix() default "";

    /** 脚本函数名，留空时采用 Java 方法名。 */
    String name() default "";

    /**
     * 标记函数容器工厂，签名为 {@code LuaFunctionContainer method(LuaModule module)}。
     * 扫描期间只校验声明。核心装配时传入本端 {@link LuaModule}，为胜出的入口创建容器。
     * 工厂不需要账号运行时，不能捕获本次调用的 Ref 或界面。
     * 返回容器须非 null，执行端和线程与声明一致，工厂失败时保留原始原因。
     */
    boolean factory() default false;

    /**
     * 运行端：CLIENT 只在客户端装载；SERVER 在服务端本地执行，客户端仅可装载
     * 已配置网络适配器的转发桩；BOTH 两端本地执行。声明执行端不授予远程调用权限。
     */
    RunSide runSide() default RunSide.BOTH;

    /**
     * 执行线程：MINECRAFT = Lua 帧挂起，把已转换的 Java 参数投递到所属逻辑端的
     * Minecraft 主线程，仅执行 Java 方法，结果回到 Lua 线程后再转换并恢复帧。
     * 不把 LuaState、LuaTable 或整个 Lua 调用栈迁到 Minecraft 主线程。
     * LUA = Lua 线程就地执行（默认，仅适合不阻塞且不访问主线程状态的方法；
     * 游戏世界的读取也未必可在 Lua 线程进行）。
     *
     * <p>适配器尚未支持 MINECRAFT 时必须在注册/装配期拒绝该方法，不能忽略声明。
     * 普通 MINECRAFT 方法包装拒绝 LuaValue/Varargs 形参及返回类型，嵌套返回数据也不能包含 Lua 对象。
     * 顶层同步初始化及原子区间不能同步等待主线程结果，调用时明确报错。
     * factory=true 时，此声明约束返回容器的 runThread，线程调度由该容器实现。
     */
    RunThread runThread() default RunThread.LUA;
}
