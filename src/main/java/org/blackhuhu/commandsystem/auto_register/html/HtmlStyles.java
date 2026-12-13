package org.blackhuhu.commandsystem.auto_register.html;

import net.minecraft.client.gui.GuiGraphics;
import org.blackhuhu.commandsystem.api.sub_system.html.css.CssProperty;
import org.blackhuhu.commandsystem.api.sub_system.html.register.*;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.data.ValueSource;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.render.*;
import org.blackhuhu.commandsystem.api.util.version.Version;

public final class HtmlStyles {
    private HtmlStyles() {}

    /** 字段可由同名共享绘制方法消费，也可仅参与其他绘制方法的样式计算。 */
    @Version("1.0.0")
    @RegisterRenderPass(value = {"background", "background-color", "border-color", "border-width",
            "color", "font-size", "text-align", "text-overflow", "white-space", "text-shadow", "line-height",
            "pointer-events", "row-height", "w", "h"}, since = "1.0.0")
    public static final class Style implements CssProperty {
        @Override public RenderPass renderFactory(String value) { return null; }
    }

    /** 旧 CSS 工厂返回的绑定绘制对象放入节点快照，所有同类绘制槽共用此入口。 */
    @Version("1.0.0")
    @RegisterRender(value = "css-pass", since = "1.0.0")
    public static final class Pass implements RenderMethod {
        @Override public int minWidth(int height, ValueSource.Snapshot source) {
            return ((RenderPass) source.payload()).minWidth(height);
        }
        @Override public int minHeight(int width, ValueSource.Snapshot source) {
            return ((RenderPass) source.payload()).minHeight(width);
        }
        @Override public void render(GuiGraphics graphics, int x, int y, float tick, RenderArea area, ValueSource.Snapshot source) {
            ((RenderPass) source.payload()).render().render(graphics, x, y, tick, area);
        }
    }
}
