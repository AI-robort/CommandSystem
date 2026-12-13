package org.blackhuhu.commandsystem.api.sub_system.lua.lua_share;

import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaRef;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaFunctionContainer;
import org.squiddev.cobalt.LuaTable;

import java.util.List;

/**
 * 旧版可选的消息黑板。当前调度不装配邮箱，Command 回包通过调用 ID 和独立等待键关联。
 * 以下规则仅供旧版扩展兼容。
 *
 * <p>一个共享数据黑板：实例们把数据记上去（{@link #post}），容器
 * （{@link LuaMailboxEntry}）记录写入者——<b>只有对应实例才有资格删改
 * 自己记下的条目，其他实例只有查功能</b>。
 *
 * <p><b>键的独占</b>：按键存取，键的协议（命名 / 语义）由用户自己确定，
 * 系统不解释——但一个键同一时刻只属于一个写入者：别的实例已占用的键
 * {@link #post} 报失败，释放的唯一方式是占用者自己 {@link #remove 删除}。
 * 释放后其他实例才可占用该键。
 *
 * <p><b>消息语义（不是共享内存）：</b>黑板传递的是<b>消息快照</b>——
 * post / edit 保存数据的深拷贝，read 返回脱离内部存储的快照。读者对返回表的
 * 修改既不改变黑板，也不可能绕过写入者鉴权。载体是 {@code LuaTable}（投递方与
 * 接收方都是 Lua 代码，省掉 Java 值往返），因此快照的拷贝在 Lua 层完成，
 * 并须受嵌套深度与环引用护栏约束。
 *
 * <p><b>作用域：每 VM 一份，仅本 VM 内有效。</b>载体 LuaTable 绑定所属 VM，
 * 不能跨 VM / 跨端共享；单机同 JVM 下客户端与服务端是两个逻辑端，各有一份
 * 黑板，客户端不会自动取得服务端数据。跨端传播由网络层与值序列化另行承担。
 *
 * <p><b>Lua API 面</b>：黑板持有自己的操作函数（查 / 记 / 删改），打包成
 * {@link LuaFunctionContainer 统一函数容器}（{@link #functions()}）——
 * 在核心构建时装载进 env，脚本由此调用黑板。<b>脚本侧的"查"只拿到数据快照</b>
 * （不含 {@link LuaMailboxEntry} 与 {@link LuaMailboxEntry#author()}）：
 * 写入者身份属于 Java 宿主面，脚本不需要也不应据此反向操作其他实例。
 *
 * <p><b>数据范围：</b>nil、布尔、数值、UTF-8 字符串及无环数据表；限制深度与
 * 大小，拒绝函数、线程和 userdata。鉴权与键占用必须原子完成，作者必须是
 * 仍存活的实例。
 *
 * <p>销毁实例时须清理它写入的条目。邮箱是可选通信能力，源码装载及基本函数执行
 * 不依赖邮箱。迁移时须验证快照隔离、键占用原子性和作者条目清理。
 */
public interface LuaMailbox {

    /**
     * 查条目（所有实例可用：黑板是共享只读面）。
     *
     * <p>返回的容器与数据是快照：读出的表可自由修改，不影响黑板内容。
     * 本方法属 Java 宿主面；脚本侧经 {@link #functions()} 只能拿到数据快照。
     *
     * @param key 条目键
     * @return 条目容器（数据已是快照）；不存在返回 null
     */
    LuaMailboxEntry read(String key);

    /**
     * 黑板的 Lua 操作函数集（查 / 记 / 删改），统一打包成函数容器——
     * 核心构建时装载进 env。脚本侧的"查"只返回数据快照，不暴露写入者身份。
     *
     * @return 函数容器集（不为 null）
     */
    List<LuaFunctionContainer> functions();

    /**
     * 记条目：把数据记上黑板（保存深拷贝），容器记录写入者（author）。
     *
     * <p><b>键独占规则</b>：键空闲（不存在，或已被占用者删除）时记上成功；
     * 键已被<b>其他</b>实例占用时报失败——除非占用者自己删除该键，别的实例
     * 才能占用。占用者本人重复 post 自己的键视为更新（等同 {@link #edit}）。
     *
     * @param key    条目键
     * @param value  数据（表形态；存入的是深拷贝，post 后修改原表不影响黑板）
     * @param author 写入者引用（此后仅它有资格删改本条目）
     *               Lua 包装必须从当前帧取得，不能信任脚本传入的 id 或地址
     * @throws IllegalStateException 键已被其他实例占用
     */
    void post(String key, LuaTable value, LuaRef author);

    /**
     * 改条目（鉴权：仅 {@link LuaMailboxEntry#author() 写入者}本人）。
     *
     * @param key    条目键
     * @param value  新数据（表形态；同样保存深拷贝）
     * @param editor 发起改动的引用
     * @throws IllegalStateException editor 非写入者（无资格删改）
     */
    void edit(String key, LuaTable value, LuaRef editor);

    /**
     * 删条目（鉴权：仅 {@link LuaMailboxEntry#author() 写入者}本人）。
     *
     * @param key     条目键
     * @param remover 发起删除的引用
     * @throws IllegalStateException remover 非写入者（无资格删改）
     */
    void remove(String key, LuaRef remover);
}
