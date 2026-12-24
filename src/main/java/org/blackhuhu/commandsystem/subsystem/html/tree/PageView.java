package org.blackhuhu.commandsystem.subsystem.html.tree;

import net.minecraft.locale.Language;
import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderArea;
import org.blackhuhu.commandsystem.api.subsystem.html.render.VirtualNode;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.HtmlRef;
import org.blackhuhu.commandsystem.subsystem.html.builtin.BoxPaint;

import java.util.AbstractList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReferenceArray;

/** 节点按绘制顺序存放。局部更新复用结构和 ID 索引，只复制有修改的块，已发布的块不再写入。 */
final class PageView implements HtmlRef.View {
    private static final int BLOCK = 64;
    final Language language;
    final RenderArea viewport;
    final Map<Long, Integer> byId;
    final int[] roots;
    final Object geometry;
    /** 本次发布实际进入编译与排布的节点数，不计普通的屏幕绘制。 */
    final int compiledNodes, arrangedNodes;
    private final Item[][] blocks;
    private final AtomicReferenceArray<AtomicReferenceArray<PageNode>> nodes;
    private final List<VirtualNode> rootNodes;

    /** natural 是容器排列子项前的区域。局部重排从这里出发，避免重复叠加父级对齐偏移。 */
    record Placement(RenderArea area, RenderArea window, RenderArea natural, int measured,
                     BoxLayout plan, int allocated, RenderArea available, int heightReference, int origin) {
        Placement offset(int y) {
            int dy = Math.subtractExact(y, origin);
            return new Placement(move(area, dy), window, move(natural, dy), measured, plan, allocated, available, heightReference, y);
        }

        private static RenderArea move(RenderArea a, int dy) {
            return new RenderArea(a.x(), Math.addExact(a.y(), dy), a.w(), a.h());
        }
    }

    record Item(CompiledNode compiled, int parent, int[] children, Map<String, BitSet> blocked, Placement box,
                RenderArea screen, RenderArea visible, RenderArea content, RenderArea clip) {
        Item replace(CompiledNode value) {
            return new Item(value, parent, children, blocked, box, screen, visible, content, clip);
        }

        Item resize(Placement next) {
            return new Item(compiled, parent, children, blocked, next, screen, visible, content, clip);
        }

        Item inherit(Map<String, BitSet> next) {
            return new Item(compiled, parent, children, next, box, screen, visible, content, clip);
        }

        static Item placed(CompiledNode compiled, int parent, int[] children, Map<String, BitSet> blocked, Placement box,
                           Item owner, RenderArea viewport) {
            var screen = owner == null ? box.area : translate(box.area, owner.content);
            var visible = intersect(screen, owner == null ? viewport : owner.clip);
            var content = translate(box.window, screen);
            return new Item(compiled, parent, children, blocked, box, screen, visible, content, intersect(content, visible));
        }

        private static RenderArea translate(RenderArea local, RenderArea origin) {
            int x = Math.addExact(origin.x(), local.x()), y = Math.addExact(origin.y(), local.y());
            Math.addExact(x, local.w());
            Math.addExact(y, local.h());
            return new RenderArea(x, y, local.w(), local.h());
        }

        private static RenderArea intersect(RenderArea area, RenderArea clip) {
            int x = Math.max(area.x(), clip.x()), y = Math.max(area.y(), clip.y());
            long right = Math.min((long) area.x() + area.w(), (long) clip.x() + clip.w());
            long bottom = Math.min((long) area.y() + area.h(), (long) clip.y() + clip.h());
            return new RenderArea(x, y, (int) Math.max(0, right - x), (int) Math.max(0, bottom - y));
        }
    }

    PageView(LayoutFrame layout, PageView previous, int visits) {
        language = Language.getInstance();
        viewport = layout.viewport;
        geometry = new Object();
        var top = layout.arrange(previous);
        compiledNodes = visits;
        arrangedNodes = layout.placements;
        roots = positions(top);
        blocks = new Item[Math.ceilDiv(layout.size(), BLOCK)][];
        nodes = new AtomicReferenceArray<>(blocks.length);
        var index = new HashMap<Long, Integer>();
        for (var box : top) append(box, -1, null, index);
        byId = Map.copyOf(index);
        rootNodes = children(roots);
    }

    private static int[] positions(List<LayoutFrame.Box> boxes) {
        return boxes.stream().mapToInt(box -> box.index).toArray();
    }

    private void append(LayoutFrame.Box box, int parent, Item owner, Map<Long, Integer> index) {
        int i = box.index;
        var blocked = new HashMap<String, BitSet>();
        for (int offset = 0; offset < box.children.size(); offset++) {
            var child = box.children.get(offset);
            for (var key : child.compiled.overrides())
                blocked.computeIfAbsent(key, ignored -> new BitSet()).set(offset);
        }
        var item = Item.placed(box.compiled, parent, positions(box.children), Map.copyOf(blocked),
                box.placement(), owner, viewport);
        if (i % BLOCK == 0) blocks[i / BLOCK] = new Item[BLOCK];
        blocks[i / BLOCK][i % BLOCK] = item;
        index.put(box.compiled.id(), i);
        for (var child : box.children) append(child, i, item, index);
    }

    private PageView(Patch patch, int visits, int placements) {
        compiledNodes = visits;
        arrangedNodes = placements;
        var original = patch.original;
        viewport = original.viewport;
        language = original.language;
        geometry = patch.moved ? new Object() : original.geometry;
        roots = original.roots;
        byId = original.byId;
        blocks = patch.blocks;
        nodes = new AtomicReferenceArray<>(blocks.length);
        rootNodes = children(roots);
    }

    /** 页内任意多个通知合并为一个写入批次。新视图不保留对历史视图的引用。 */
    static final class Patch {
        final PageView original;
        private final BitSet copied = new BitSet();
        private final Item[][] blocks;
        private boolean moved;

        Patch(PageView original) {
            this.original = original;
            blocks = original.blocks.clone();
        }

        Item item(int i) { return blocks[i / BLOCK][i % BLOCK]; }

        /** 某项显式样式出现或撤销时，仅修改直属父节点的对应继承位。 */
        void replace(int i, CompiledNode next) {
            var before = item(i);
            put(i, before.replace(next));
            var old = before.compiled.overrides();
            if (before.parent < 0 || old.equals(next.overrides())) return;
            var parent = item(before.parent);
            int offset = Arrays.binarySearch(parent.children, i);
            var masks = new HashMap<>(parent.blocked);
            var keys = new HashSet<>(old);
            keys.addAll(next.overrides());
            for (String key : keys) {
                boolean defined = next.overrides().contains(key);
                if (defined == old.contains(key)) continue;
                var prior = masks.get(key);
                var bits = prior == null ? new BitSet() : (BitSet) prior.clone();
                bits.set(offset, defined);
                if (bits.isEmpty()) masks.remove(key);
                else masks.put(key, bits);
            }
            put(before.parent, parent.inherit(Map.copyOf(masks)));
        }

        void put(int i, Item next) {
            var old = item(i);
            if (old == next) return;
            moved |= !old.visible.equals(next.visible);
            int block = i / BLOCK;
            if (!copied.get(block)) {
                blocks[block] = blocks[block].clone();
                copied.set(block);
            }
            blocks[block][i % BLOCK] = next;
        }

        PageView publish(int visits, int placements) {
            return copied.isEmpty() ? original : new PageView(this, visits, placements);
        }
    }

    Item item(int i) { return blocks[i / BLOCK][i % BLOCK]; }

    PageNode node(int index) {
        if (index < 0) return null;
        int block = index / BLOCK, offset = index % BLOCK;
        var cache = nodes.get(block);
        if (cache == null) {
            nodes.compareAndSet(block, null, new AtomicReferenceArray<>(BLOCK));
            cache = nodes.get(block);
        }
        var node = cache.get(offset);
        if (node == null) {
            cache.compareAndSet(offset, null, new PageNode(this, item(index)));
            node = cache.get(offset);
        }
        return node;
    }

    /** 每版按需提供节点视图。父、子和命中结果都按同一版的下标解析。 */
    List<VirtualNode> children(int[] indices) {
        if (indices.length == 0) return List.of();
        return Collections.unmodifiableList(new AbstractList<>() {
            @Override public VirtualNode get(int index) { return node(indices[index]); }
            @Override public int size() { return indices.length; }
        });
    }

    @Override public List<VirtualNode> getRoots() { return rootNodes; }

    @Override public Optional<VirtualNode> hitTest(int x, int y) { return Optional.ofNullable(hit(x, y)); }

    PageNode hit(int x, int y) {
        for (int i = byId.size() - 1; i >= 0; i--) {
            var visible = item(i).visible;
            if (x >= visible.x() && y >= visible.y()
                    && x < visible.x() + visible.w() && y < visible.y() + visible.h()) return node(i);
        }
        return null;
    }

    Set<Long> hover(int x, int y) {
        var result = new HashSet<Long>();
        for (var node = hit(x, y); node != null; node = node.parent()) result.add(node.getInstanceId());
        return Set.copyOf(result);
    }

    void draw(RenderFrame frame) {
        var graphics = frame.getGuiGraphics();
        for (int i = 0; i < byId.size(); i++) {
            var item = item(i);
            var clip = item.visible;
            if (clip.w() == 0 || clip.h() == 0 || item.compiled.renders().isEmpty()) continue;
            var node = node(i);
            RenderArea active = null;
            try {
                for (var function : item.compiled.renders()) {
                    boolean box = function instanceof BoxPaint;
                    var bounds = box ? clip : item.clip;
                    if (bounds.w() == 0 || bounds.h() == 0) continue;
                    if (!bounds.equals(active)) {
                        if (active != null) graphics.disableScissor();
                        active = null;
                        graphics.enableScissor(bounds.x(), bounds.y(), bounds.x() + bounds.w(), bounds.y() + bounds.h());
                        active = bounds;
                    }
                    function.render(frame, node, box ? item.screen : item.content);
                }
            } finally {
                if (active != null) graphics.disableScissor();
            }
        }
    }
}
