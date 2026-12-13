package org.blackhuhu.commandsystem.api.sub_system.html.file;

import java.util.Objects;

/** 五个独立输入模块的内容特征；参数名单的顺序与排版不影响身份，template 包含全部内层内容。 */
public record FileFeatures(ContentFeature imports, ContentFeature css, ContentFeature lua, ContentFeature template,
                           ContentFeature parameters) {
    public FileFeatures {
        Objects.requireNonNull(imports, "imports");
        Objects.requireNonNull(css, "css");
        Objects.requireNonNull(lua, "lua");
        Objects.requireNonNull(template, "template");
        Objects.requireNonNull(parameters, "parameters");
    }

    /** 兼容未声明参数的旧装配调用；空特征须与缺省或空的 parameters 模块等价。 */
    public FileFeatures(ContentFeature imports, ContentFeature css, ContentFeature lua, ContentFeature template) {
        this(imports, css, lua, template, ContentFeature.of(""));
    }
}
