package org.blackhuhu.commandsystem.api.database;

import org.blackhuhu.commandsystem.api.database.command_system.FileRegistration;

import java.util.List;
import java.util.Objects;

/**
 * {@link FileRegistration} 返回的目录树节点。构造参数依次为已解析的上级与本层单段名称。
 * 空名称继承上级目录。注册桥按胜出声明逐层解析，目录只用于定位文件和派生相对模板。
 * 直属文件来源的 {@link RegisterFileMethod#key()} 决定读取前缀。
 * 顶层从空相对路径开始，动态来源在访问时绑定。目录声明不保存账号、包名或物理路径。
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
