package org.blackhuhu.commandsystem.subsystem.gui_vm.html.css;

import org.blackhuhu.commandsystem.api.sub_system.html.css.CssExecutor;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** 不可变的声明块，可由多个规则或节点共享；不解析属性值，也不执行绘制。 */
public record SimpleCssExecutor(Map<String, String> declarations) implements CssExecutor {

    public SimpleCssExecutor {
        Objects.requireNonNull(declarations, "declarations");
        Map<String, String> snapshot = new LinkedHashMap<>();
        declarations.forEach((key, value) -> snapshot.put(
                Objects.requireNonNull(key, "declaration key"),
                Objects.requireNonNull(value, "declaration value")));
        declarations = Collections.unmodifiableMap(snapshot);
    }
}
