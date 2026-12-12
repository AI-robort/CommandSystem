package org.blackhuhu.commandsystem.subsystem.html.tree.render;

import net.minecraft.client.gui.GuiGraphics;
import org.blackhuhu.commandsystem.api.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.html.tree.data.ValueSource;
import org.blackhuhu.commandsystem.api.html.tree.render.RenderFrame;
import org.blackhuhu.commandsystem.api.html.tree.render.RenderMethod;
import org.blackhuhu.commandsystem.api.html.tree.render.RenderStack;

import java.util.Objects;

/** GUI 线程使用的同步绘制帧；读取口原样转交，隔离本次 pose 与 scissor 操作。 */
public final class SimpleRenderFrame implements RenderFrame {
    private final GuiGraphics graphics;
    private final int mouseX;
    private final int mouseY;
    private final float partialTick;
    private final SimpleRenderStack stack = new SimpleRenderStack();

    public SimpleRenderFrame(GuiGraphics graphics, int mouseX, int mouseY, float partialTick, RenderArea screen) {
        this.graphics = Objects.requireNonNull(graphics, "graphics");
        this.mouseX = mouseX;
        this.mouseY = mouseY;
        this.partialTick = partialTick;
        stack.reset(screen);
    }

    @Override public GuiGraphics graphics() { return graphics; }
    @Override public int mouseX() { return mouseX; }
    @Override public int mouseY() { return mouseY; }
    @Override public float partialTick() { return partialTick; }
    @Override public RenderStack stack() { return stack; }

    @Override public void draw(RenderMethod method, RenderArea area, ValueSource source) {
        Objects.requireNonNull(method, "method");
        Objects.requireNonNull(source, "source");
        RenderArea clip = RenderGeometry.intersection(area, stack.clip());
        if (!RenderGeometry.visible(clip)) return;
        graphics.pose().pushPose();
        try {
            graphics.enableScissor(clip.x(), clip.y(), clip.x() + clip.w(), clip.y() + clip.h());
            try {
                method.renderClipped(graphics, mouseX, mouseY, partialTick, area, clip, source);
            } finally {
                graphics.disableScissor();
            }
        } finally {
            graphics.pose().popPose();
        }
    }
}
