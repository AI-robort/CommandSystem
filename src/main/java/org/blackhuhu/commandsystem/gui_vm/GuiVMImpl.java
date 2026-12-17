package org.blackhuhu.commandsystem.gui_vm;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.gui.GuiGraphics;
import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.gui_vm.RenderLayer;

import java.util.List;

/** 一次创建对应一个实例。层列表由注册表按绘制顺序移交，正常运行期间不再修改。 */
final class GuiVMImpl implements GuiVM {
    private final GuiRegistryImpl owner;
    private final RenderContextImpl context;
    private final List<RenderLayer> layers;

    GuiVMImpl(GuiRegistryImpl owner, RenderContextImpl context, List<RenderLayer> layers) {
        this.owner = owner;
        this.context = context;
        this.layers = layers;
    }

    @Override public int id() { return context.guiVmId(); }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        RenderSystem.assertOnRenderThread();
        // 某层可在回调中关闭整个界面，后续层不应再绘制。
        for (int i = 0; i < layers.size() && context.isOpen(); i++) {
            layers.get(i).render(graphics, mouseX, mouseY, partialTick);
        }
    }

    // 键鼠事件沿用 GuiEventListener 的默认空处理。
    @Override public void setFocused(boolean focused) {}
    @Override public boolean isFocused() { return false; }

    @Override
    public void close() {
        RenderSystem.assertOnRenderThread();
        if (!context.isOpen()) return;
        context.invalidate();
        try {
            owner.closeLayers(layers, null);
        } finally {
            owner.removed(this);
        }
    }
}
