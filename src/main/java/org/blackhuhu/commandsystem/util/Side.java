package org.blackhuhu.commandsystem.util;

/** 项目共用的逻辑端声明。物理运行环境仍由 NeoForge 的 Dist 表示。 */
public enum Side {
    /** 逻辑客户端。 */
    CLIENT,
    /** 逻辑服务端，包括单人游戏中的内置服务端。 */
    SERVER,
    /** 两端均参与，具体的执行或转发规则由使用该值的注册注解约定。 */
    COMMON
}
