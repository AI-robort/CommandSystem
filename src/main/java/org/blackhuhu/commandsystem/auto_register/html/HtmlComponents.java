package org.blackhuhu.commandsystem.auto_register.html;

import org.blackhuhu.commandsystem.api.sub_system.html.file.component.*;
import org.blackhuhu.commandsystem.api.sub_system.html.register.RegisterComponent;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderNode;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.event.EventMethod;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.render.SlotDraft;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree.render.SimpleSlotDraft;

import java.util.Map;

/** 结构组件只描述绘制职责，值和状态由运行期实例持有。 */
public final class HtmlComponents {
    private HtmlComponents() {}

    public abstract static class Container implements Component {
        @Override public Instance instantiate() { return new Instance() {}; }
        @Override public SlotDraft renderFactory(Map<String, String> data) {
            return data.containsKey("text") ? new SimpleSlotDraft("text", "text") : null;
        }
        @Override public Map<String, EventMethod> defaultEvents(Map<String, String> data) { return Map.of(); }
        @Override public void tick(RenderNode node, float partialTick) {}
    }

    @Version("1.0.0") @RegisterComponent(name = "div", since = "1.0.0")
    public static final class Div extends Container {}

    @Version("1.0.0") @RegisterComponent(name = "box", since = "1.0.0")
    public static final class Box extends Container {}

    @Version("1.0.0") @RegisterComponent(name = "panel", since = "1.0.0")
    public static final class Panel extends Container {}

    @Version("1.0.0") @RegisterComponent(name = "span", since = "1.0.0")
    public static final class Span extends Container {}

    @Version("1.0.0") @RegisterComponent(name = "body", since = "1.0.0")
    public static final class Body extends Container {}

    @Version("1.0.0") @RegisterComponent(name = "button", since = "1.0.0")
    public static final class Button extends Container {
        @Override public SlotDraft renderFactory(Map<String, String> data) {
            return new SimpleSlotDraft(data.containsKey("text") ? "text" : "value", "text");
        }
    }

    @Version("1.0.0") @RegisterComponent(name = "input", since = "1.0.0")
    public static final class Input extends Container {
        @Override public SlotDraft renderFactory(Map<String, String> data) {
            return new SimpleSlotDraft(data.containsKey("text") ? "text" : "value", "text");
        }
    }

    @Version("1.0.0") @RegisterComponent(name = "row", since = "1.0.0")
    public static final class Row extends Container {}

    @Version("1.0.0") @RegisterComponent(name = "col", since = "1.0.0")
    public static final class Col extends Container {}

    @Version("1.0.0") @RegisterComponent(name = "slot", since = "1.0.0")
    public static final class Slot extends Container implements ScopeComponent {}

    @Version("1.0.0") @RegisterComponent(name = "import", since = "1.0.0")
    public static final class Import extends Container implements ScopeComponent {}

    @Version("1.0.0") @RegisterComponent(name = "text", since = "1.0.0")
    public static final class Text extends Container {
        @Override public SlotDraft renderFactory(Map<String, String> data) {
            return new SimpleSlotDraft(data.containsKey("text") ? "text" : "value", "text");
        }
    }
}
