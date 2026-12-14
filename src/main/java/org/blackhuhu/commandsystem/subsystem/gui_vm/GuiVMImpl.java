package org.blackhuhu.commandsystem.subsystem.gui_vm;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.gui.GuiGraphics;
import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.gui_vm.RenderLayer;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiKeyInput.Type;
import org.blackhuhu.commandsystem.subsystem.gui_vm.input.GuiKeys;
import org.blackhuhu.commandsystem.subsystem.gui_vm.input.KeyBindings;

import java.util.List;

/** 一次创建对应一个实例。层列表由注册表按绘制顺序移交，正常运行期间不再修改。 */
final class GuiVMImpl implements GuiVM {
    private final GuiRegistryImpl owner;
    private final RenderContextImpl context;
    private final List<RenderLayer> layers;
    private final GuiKeys keys;
    private boolean focused;

    GuiVMImpl(GuiRegistryImpl owner, RenderContextImpl context, List<RenderLayer> layers, KeyBindings bindings) {
        this.owner = owner;
        this.context = context;
        this.layers = layers;
        keys = bindings == null ? null : new GuiKeys(bindings);
    }

    @Override public int id() { return context.guiVmId(); }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        RenderSystem.assertOnRenderThread();
        if (keys != null && keys.select(inputTarget())) keys.tick(mouseX, mouseY);
        // 某层可在回调中关闭整个界面，后续层不应再绘制。
        for (int i = 0; i < layers.size() && context.isOpen(); i++) {
            layers.get(i).render(graphics, mouseX, mouseY, partialTick);
        }
    }

    /** 每个事件只选一次目标。即使该层未消费事件，也不继续向下查找。 */
    private RenderLayer inputTarget() {
        RenderSystem.assertOnRenderThread();
        if (!context.isOpen()) return null;
        for (int i = layers.size() - 1; i >= 0; i--) {
            RenderLayer layer = layers.get(i);
            if (layer.isActive()) return layer;
        }
        return null;
    }

    @Override
    public void mouseMoved(double x, double y) {
        RenderLayer target = inputTarget();
        if (keys != null && keys.select(target)) keys.move(x, y);
        else if (target != null) target.mouseMoved(x, y);
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        RenderLayer target = inputTarget();
        if (keys != null) return keys.mouse(target, Type.PRESS, x, y, button, 0, 0);
        return target != null && target.mouseClicked(x, y, button);
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        RenderLayer target = inputTarget();
        if (keys != null) return keys.mouse(target, Type.RELEASE, x, y, button, 0, 0);
        return target != null && target.mouseReleased(x, y, button);
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        RenderLayer target = inputTarget();
        if (keys != null) return keys.mouse(target, Type.DRAG, x, y, button, dx, dy);
        return target != null && target.mouseDragged(x, y, button, dx, dy);
    }

    @Override
    public boolean mouseScrolled(double x, double y, double scrollX, double scrollY) {
        RenderLayer target = inputTarget();
        if (keys != null) keys.select(target);
        return target != null && target.mouseScrolled(x, y, scrollX, scrollY);
    }

    @Override
    public boolean isMouseOver(double x, double y) {
        RenderLayer target = inputTarget();
        return target != null && target.isMouseOver(x, y);
    }

    @Override
    public boolean keyPressed(int key, int scanCode, int modifiers) {
        RenderLayer target = inputTarget();
        if (keys != null) return keys.keyboard(target, Type.PRESS, key, scanCode, modifiers);
        return target != null && target.keyPressed(key, scanCode, modifiers);
    }

    @Override
    public boolean keyReleased(int key, int scanCode, int modifiers) {
        RenderLayer target = inputTarget();
        if (keys != null) return keys.keyboard(target, Type.RELEASE, key, scanCode, modifiers);
        return target != null && target.keyReleased(key, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(char character, int modifiers) {
        RenderLayer target = inputTarget();
        if (keys != null) keys.select(target);
        return target != null && target.charTyped(character, modifiers);
    }

    // 外层 Screen 的焦点与各层的控件焦点、输入激活状态独立。
    @Override public void setFocused(boolean focused) {
        this.focused = focused && context.isOpen();
        if (!this.focused && keys != null) keys.cancel();
    }
    @Override public boolean isFocused() { return focused; }

    @Override
    public void close() {
        RenderSystem.assertOnRenderThread();
        if (!context.isOpen()) return;
        context.invalidate();
        focused = false;
        try {
            try { if (keys != null) keys.cancel(); }
            finally { owner.closeLayers(layers, null); }
        } finally {
            owner.removed(this);
        }
    }
}
