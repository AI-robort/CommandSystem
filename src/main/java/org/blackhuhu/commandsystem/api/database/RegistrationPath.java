package org.blackhuhu.commandsystem.api.database;

import java.util.List;
import java.util.Objects;

/**
 * 一项注册的目录声明。注册表在选版后建立父子关系，不构造业务实例。
 * 普通类只需在注册注解上填写本层 folder。需要定制根的类可声明一个直接继承本类的
 * public static 内部类，提供公开的 (RegistrationPath parent, String folder) 构造器。
 * 注册桥只加载胜出项的目录声明。目录声明在本轮注册期间必须保持稳定。
 *
 * <p>目录声明用于定位本层和下属目录。对外读取前缀由所属系统的 {@link RegisterDatabase#key()}
 * 决定。顶层从空相对路径开始，目录不含来源前缀。动态包根在访问时解析，
 * 目录声明不保存账号、包名或物理路径。
 */
public class RegistrationPath {
    private final RegistrationPath parent;
    private final String folder;

    public RegistrationPath(RegistrationPath parent, String folder) {
        this.parent = parent;
        this.folder = Objects.requireNonNull(folder);
        if (folder.contains("/") || folder.contains("\\") || folder.contains(":"))
            throw new IllegalArgumentException("注册文件夹必须是单段名称 " + folder);
    }

    /** 本层的起点。子项继承上级完整目录，顶层默认使用公共配置根。特殊来源可重写。 */
    public String rootPath() {
        return parent == null ? "" : parent.directory();
    }

    /** 本层完整目录。空目录名不增加路径层级。读取文件时使用所属系统的注册键和根内相对路径。 */
    public final String directory() {
        String root = Objects.requireNonNull(rootPath(), "缺少注册目录起点");
        if (!root.isEmpty() && !root.endsWith("/")) throw new IllegalArgumentException("目录起点须以 / 结束 " + root);
        return folder.isEmpty() ? root : root + folder + "/";
    }

    /** 不单独承载业务的固定子目录。注册类的子系统由注册桥自动收集，无需重复列出。 */
    public List<RegistrationPath> directories() {
        return List.of();
    }
}
