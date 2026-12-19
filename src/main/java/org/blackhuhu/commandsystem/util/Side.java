package org.blackhuhu.commandsystem.util;

import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.fml.util.thread.SidedThreadGroup;

import java.util.Locale;

/** 项目共用的逻辑端声明。物理运行环境仍由 NeoForge 的 Dist 表示。 */
public enum Side {
    /** 逻辑客户端。 */
    CLIENT,
    /** 逻辑服务端，包括单人游戏中的内置服务端。 */
    SERVER,
    /** 两端均参与，具体的执行或转发规则由使用该值的注册注解约定。 */
    COMMON;

    /**
     * 识别 NeoForge 标记的逻辑端线程和客户端主线程。单人游戏的内置服务端属于 SERVER。
     * @throws IllegalStateException 线程归属不明时抛出。此类异步任务应在提交前取得逻辑端。
     */
    public static Side current() {
        if (Thread.currentThread().getThreadGroup() instanceof SidedThreadGroup group)
            return group.getSide().isServer() ? SERVER : CLIENT;
        if (FMLEnvironment.dist == Dist.CLIENT) {
            var client = Minecraft.getInstance();
            if (client != null && client.isSameThread()) return CLIENT;
        }
        throw new IllegalStateException("无法确定当前线程的逻辑端：" + Thread.currentThread().getName());
    }

    /** 返回当前逻辑端的目录名。线程归属不明时同 {@link #current()}。 */
    public static String currentDirectory() {
        return current().directory();
    }

    /** 返回不含路径分隔符的目录名 client、server 或 common。 */
    public String directory() {
        return name().toLowerCase(Locale.ROOT);
    }
}
