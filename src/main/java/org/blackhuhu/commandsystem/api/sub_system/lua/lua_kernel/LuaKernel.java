package org.blackhuhu.commandsystem.api.sub_system.lua.lua_kernel;

import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaFunctionContainer;
import org.squiddev.cobalt.LuaTable;
import org.squiddev.cobalt.Prototype;
import org.squiddev.cobalt.function.LuaClosure;

import java.io.InputStream;

/**
 * LuaKernel —— 本 Runtime 的编译入口、闭包工厂和宿主方法安装入口。
 *
 * <p>源码编译产生只读的 {@link Prototype}。代码页从它创建顶层闭包，
 * 绑定本次共享 Instance.Version 的唯一 env，并在模板装载阶段同步执行一次。
 * 得到的页函数及其 env 随模板版本发布，供多个 Ref 共同使用。
 * Runtime.instantiate 只创建 Ref 和私有值分区，不重复创建页闭包。
 *
 * <p>编译、创建闭包和执行顶层代码是三个步骤。编译结果的内部数组和
 * 嵌套原型发布后均不得改写；globals、LuaTable 和闭包只在所属 Lua 线程访问。
 */
public interface LuaKernel {

    /** 本 Runtime 的全局表；供可信装配代码建立元表回退链，非 null。 */
    LuaTable globals();

    /**
     * 将 UTF-8 语义的源码编译为顶层 Prototype，不执行源码、不绑定 env。
     *
     * @param source 非 null 源码；空字符串是合法的空 chunk
     * @param sourceName 非空诊断名称，例如 {@code @main.lua}，不表示读取磁盘
     * @return 新的编译结果，非 null
     * @throws IllegalArgumentException 参数无效或源码超过装载限制
     * @throws RuntimeException 编译失败，保留源码名称和原始原因
     */
    Prototype compile(String source, String sourceName);

    /**
     * 编译 UTF-8 源码流，不执行源码、不绑定 env。
     * 流由调用方拥有并关闭；文件读取和路径解析由外部装载方负责。
     *
     * @param in 非 null 源码流
     * @param sourceName 非空诊断名称
     * @return 新的编译结果，非 null
     * @throws RuntimeException 读取或编译失败
     */
    Prototype compile(InputStream in, String sourceName);

    /**
     * 从 Prototype 创建新顶层闭包并绑定给定 env，本方法不执行闭包。
     *
     * <p>每次调用返回不同闭包。代码页首次装载或构建新模板版本时调用，
     * 每个 Ref 实例化时不调用；已发布函数捕获的 env 不因 Ref 切换而更换。
     *
     * @param prototype 非 null、发布后只读的编译结果
     * @param env 本 Runtime 内候选共享 Version 的唯一环境代理，非 null
     * @return 尚未执行的新闭包，非 null
     */
    LuaClosure createClosure(Prototype prototype, LuaTable env);

    /**
     * 将宿主函数安装到 {@code globals[prefix][function.name()]}。
     * 逻辑端筛选与线程适配由装配器负责，安装在 Runtime 装配期完成。
     *
     * @param prefix 非空且不占用标准库保留名的前缀
     * @param function 非 null 宿主函数容器
     */
    void install(String prefix, LuaFunctionContainer function);
}
