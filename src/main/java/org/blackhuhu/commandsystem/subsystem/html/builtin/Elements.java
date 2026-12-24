package org.blackhuhu.commandsystem.subsystem.html.builtin;

import org.blackhuhu.commandsystem.api.gui_vm.OperationFrame;
import org.blackhuhu.commandsystem.api.subsystem.html.file.FileNode;
import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterComponent;
import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderFunction;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.HtmlComponent;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;

import java.util.List;

/** 组件只声明默认流向和固有内容。CSS 和标签可以覆盖流向，文字只绘制一次。 */
public final class Elements {
    private Elements() {}

    private record Content(List<RenderFunction> render) implements HtmlComponent.Instance {
        @Override public boolean operate(OperationFrame frame, HtmlComponent.OperationNode node) { return false; }
    }

    private static HtmlComponent.Instance container(HtmlComponent.Bindings bindings, String direction) {
        bindings.style("display", direction == null ? "block" : "flex");
        if (direction != null) bindings.style("direction", direction);
        return new Content(List.of());
    }

    @Version("1.0") @RegisterComponent("div")
    public static final class Div implements HtmlComponent {
        @Override public Instance create(FileNode node, Bindings bindings) { return container(bindings, null); }
    }

    @Version("1.0") @RegisterComponent("row")
    public static final class Row implements HtmlComponent {
        @Override public Instance create(FileNode node, Bindings bindings) { return container(bindings, "row"); }
    }

    @Version("1.0") @RegisterComponent("col")
    public static final class Col implements HtmlComponent {
        @Override public Instance create(FileNode node, Bindings bindings) { return container(bindings, "column"); }
    }

    @Version("1.0") @RegisterComponent("text")
    public static final class Text implements HtmlComponent {
        @Override public Instance create(FileNode node, Bindings bindings) {
            bindings.style("display", "block");
            return new Content(List.of(new TextPaint()));
        }
    }
}
