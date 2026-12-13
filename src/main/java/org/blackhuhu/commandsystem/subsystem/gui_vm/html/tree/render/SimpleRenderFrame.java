package org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree.render;

import net.minecraft.client.gui.GuiGraphics;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.NodeState;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderTreeBuffer;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.data.ValueSource;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.render.RenderFrame;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.render.RenderMethod;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.render.RenderSlot;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.render.RenderStack;

import java.util.Objects;

/** GUI 线程使用的同步绘制帧；读取口原样转交，隔离本次 pose 与 scissor 操作。 */
public final class SimpleRenderFrame implements RenderFrame {
    private final GuiGraphics graphics;
    private final RenderTreeBuffer.View view;
    private final int mouseX;
    private final int mouseY;
    private final float partialTick;
    private final SimpleRenderStack stack = new SimpleRenderStack();

    public SimpleRenderFrame(GuiGraphics graphics, int mouseX, int mouseY, float partialTick, RenderArea screen, RenderTreeBuffer.View view) {
        this.view = Objects.requireNonNull(view);
        this.graphics = Objects.requireNonNull(graphics, "graphics");
        this.mouseX = mouseX;
        this.mouseY = mouseY;
        this.partialTick = partialTick;
        stack.reset(screen);
    }

    @Override public RenderTreeBuffer.View view() { return view; }
    @Override public void drawLoading() {
        var progress = view.progress();
        int x = graphics.guiWidth() / 2 - 60;
        int y = graphics.guiHeight() / 2;
        graphics.fill(x, y, x + 120, y + 4, 0xaa222222);
        if (view.lastError().isPresent()) {
            graphics.fill(x, y, x + 120, y + 4, 0xffe25645);
        } else if (progress.total().orElse(0) > 0) {
            int width = (int) (120.0 * progress.completed() / progress.total().getAsLong());
            graphics.fill(x, y, x + width, y + 4, 0xff58c3aa);
        } else {
            int offset = (int) (System.nanoTime() / 10000000L % 97);
            graphics.fill(x + offset, y, x + offset + 24, y + 4, 0xff58c3aa);
        }
    }
    @Override public void draw(RenderSlot slot, java.util.Set<NodeState> states, RenderArea area) {
        if (slot.condition().matches(states)) draw(slot.method(), area, slot.source());
    }
    @Override public GuiGraphics graphics() { return graphics; }
    @Override public int mouseX() { return mouseX; }
    @Override public int mouseY() { return mouseY; }
    @Override public float partialTick() { return partialTick; }
    @Override public RenderStack stack() { return stack; }

    @Override public void draw(RenderMethod method, RenderArea area, ValueSource.Snapshot source) {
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
