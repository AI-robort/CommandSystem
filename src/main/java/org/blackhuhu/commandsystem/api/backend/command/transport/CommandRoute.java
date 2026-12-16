package org.blackhuhu.commandsystem.api.backend.command.transport;

import org.blackhuhu.commandsystem.api.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.backend.Command;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.util.Side;

/**
 * 一条可跨端调用的公开指令声明。由本端注册桥从胜出类的注解和方法签名提取。
 * 只解析对端类的声明，禁止为转发加载或构造对端业务模块。
 *
 * <p>调用端和执行端必须分别为 CLIENT、SERVER 中不同的两端。
 * {@link Side#COMMON} 模块按发起端本地执行，同端指令也不在跨端清单中发布。
 * 两端核对完整声明，任何字段不一致都不能建立转发入口。远端声明不能覆盖本地指令。
 * 同一模板被注销后重新登记时，即使声明相同，执行端也必须分配新的入口标识。
 *
 * @param moduleKey 执行端的 {@link BackendMethod#key()}
 * @param template 完整的 {@link Command#template()}，统一词间空白及列表、对象简写，保留参数名和类型
 * @param caller 允许发起调用的 {@link Command#side()}
 * @param executor 实际执行的 {@link BackendMethod#side()}
 * @param watchable 执行方法是否声明 {@link DirtyMarkTransfer} 末参
 */
public record CommandRoute(String moduleKey, String template, Side caller, Side executor, boolean watchable) {}
