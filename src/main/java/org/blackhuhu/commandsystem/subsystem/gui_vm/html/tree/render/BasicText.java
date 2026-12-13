package org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree.render;

import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.Style;
import net.minecraft.util.StringDecomposer;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.data.ValueSource;
import org.blackhuhu.commandsystem.auto_register.html.BasicRenders;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** 客户端使用原生字体宽度和折行；共享测量策略不保存节点与画笔。 */
public final class BasicText {
    private static final int MAX_FONT_SIZE = 512;
    private static final Set<String> OVERFLOWS = Set.of("ellipsis", "scroll", "clip");
    private static final Set<String> WHITESPACE = Set.of("normal", "pre", "pre-wrap", "nowrap");
    private static final Set<String> ALIGN = Set.of("left", "center", "right");
    private static volatile Metrics override;

    private BasicText() {}

    public interface Metrics extends org.blackhuhu.commandsystem.api.sub_system.html.tree.render.TextMetrics {
        int width(String text);
        int lineHeight();

        default int width(FormattedText text) { return width(text.getString()); }

        /** 自定义无头测量器的纯文本回退；客户端覆盖为 Font 的原生分行器。 */
        default List<FormattedText> split(String text, int width) { return wrap(text, width, this); }

        default FormattedText headByWidth(FormattedText text, int width) { return head(text, width, this); }
    }

    /** 无客户端字体的实验环境须显式提供测量器；传 null 恢复客户端资源字体。 */
    public static void configureMetrics(Metrics metrics) {
        if (metrics != null && metrics.lineHeight() <= 0) throw new IllegalArgumentException("字体行高必须为正数");
        override = metrics;
    }

    public static Metrics metrics() {
        Metrics selected = override;
        if (selected != null) return selected;
        return Client.METRICS;
    }

    public static float size(ValueSource source, Metrics metrics) {
        String value = source.property("font-size");
        float result = value == null ? metrics.lineHeight()
                : Float.parseFloat(BasicRenders.pixels(value));
        if (!Float.isFinite(result) || result <= 0 || result > MAX_FONT_SIZE) throw new IllegalArgumentException("font-size 必须在 (0, " + MAX_FONT_SIZE + "] 内: " + value);
        return result;
    }

    public static List<String> lines(String text, int width, ValueSource source, Metrics metrics) {
        return formattedLines(text, width, source, metrics).stream().map(FormattedText::getString).toList();
    }

    public static int minWidth(ValueSource source) {
        String text = source.value();
        if (text == null || text.isEmpty()) return 0;
        String overflow = overflow(source);
        // 可折行的文本由父盒给出宽度，随后按内容宽度计算行高。整段宽度只约束不折行的 clip。
        if (wraps(source.property("white-space"), overflow) || !"clip".equals(overflow)) return 0;
        if (override == null) {
            var minecraft = net.minecraft.client.Minecraft.getInstance();
            if (!minecraft.isSameThread()) return minecraft.submit(() -> minWidth(source)).join();
        }
        Metrics metrics = metrics();
        int width = 0;
        List<FormattedText> lines = formattedLines(text, Integer.MAX_VALUE, source, metrics);
        for (FormattedText line : lines) {
            width = Math.max(width, metrics.width(line));
        }
        return (int) Math.ceil(width * size(source, metrics) / metrics.lineHeight());
    }

    public static int minHeight(int width, ValueSource source) {
        if (override == null) {
            var minecraft = net.minecraft.client.Minecraft.getInstance();
            if (!minecraft.isSameThread()) return minecraft.submit(() -> minHeight(width, source)).join();
        }
        String text = source.value();
        if (text == null || text.isEmpty()) return 0;
        Metrics metrics = metrics();
        return (int) Math.ceil(formattedLines(text, width, source, metrics).size() * size(source, metrics));
    }

    public static int scrollOffset(int overflow, long millis) {
        if (overflow <= 0) return 0;
        double period = Math.max(overflow * 0.5, 3.0);
        double phase = Math.sin((Math.PI / 2) * Math.cos(Math.PI * 2 * (millis / 1000.0) / period)) / 2 + 0.5;
        return (int) (phase * overflow);
    }

    private static String overflow(ValueSource source) {
        String value = source.property("text-overflow");
        if (value == null) return "ellipsis";
        if (!OVERFLOWS.contains(value)) {
            throw new IllegalArgumentException("无效 text-overflow: " + value);
        }
        return value;
    }

    private static boolean wraps(String whitespace, String overflow) {
        return !"nowrap".equals(whitespace) && !"pre".equals(whitespace) && !"scroll".equals(overflow);
    }

    private static List<FormattedText> formattedLines(String text, int width, ValueSource source, Metrics metrics) {
        if (text == null || text.isEmpty()) return List.of();
        String whitespace = source.property("white-space");
        if (whitespace != null && !WHITESPACE.contains(whitespace)) {
            throw new IllegalArgumentException("无效 white-space: " + whitespace);
        }
        text = normalizeWhitespace(text, "pre".equals(whitespace) || "pre-wrap".equals(whitespace));
        if (text.isEmpty()) return List.of();
        boolean wrap = wraps(whitespace, overflow(source));
        float scale = size(source, metrics) / metrics.lineHeight();
        int available = wrap ? Math.max(1, (int) Math.floor(width / scale)) : Integer.MAX_VALUE;
        return List.copyOf(metrics.split(text, available));
    }

    private static String normalizeWhitespace(String text, boolean preserve) {
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        if (preserve) return normalized;
        StringBuilder result = new StringBuilder(normalized.length());
        boolean pendingSpace = false;
        for (int index = 0; index < normalized.length(); index++) {
            char character = normalized.charAt(index);
            if (character == ' ' || character == '\t' || character == '\n' || character == '\f') {
                pendingSpace = !result.isEmpty();
            } else {
                if (pendingSpace) result.append(' ');
                result.append(character);
                pendingSpace = false;
            }
        }
        return result.toString();
    }

    private static List<FormattedText> wrap(String text, int width, Metrics metrics) {
        List<FormattedText> result = new ArrayList<>();
        for (String paragraph : text.split("\n", -1)) {
            if (paragraph.isEmpty()) { result.add(FormattedText.EMPTY); continue; }
            int start = 0;
            while (start < paragraph.length()) {
                int end = start;
                int space = -1;
                int nextStart = paragraph.length();
                while (end < paragraph.length()) {
                    int next = paragraph.offsetByCodePoints(end, 1);
                    if (paragraph.charAt(end) == ' ') space = end;
                    if (end > start && metrics.width(paragraph.substring(start, next)) > width) {
                        if (space >= start) {
                            end = space;
                            nextStart = space + 1;
                        } else nextStart = end;
                        break;
                    }
                    end = next;
                }
                result.add(FormattedText.of(paragraph.substring(start, end)));
                start = nextStart;
            }
        }
        return List.copyOf(result);
    }

    private static FormattedText head(FormattedText text, int width, Metrics metrics) {
        List<FormattedText> result = new ArrayList<>();
        text.visit((style, part) -> {
            boolean complete = StringDecomposer.iterateFormatted(part, style, (index, glyphStyle, point) -> {
                result.add(FormattedText.of(new String(Character.toChars(point)), glyphStyle));
                if (metrics.width(FormattedText.composite(result)) <= width) return true;
                result.removeLast();
                return false;
            });
            return complete ? Optional.empty() : Optional.of(Boolean.TRUE);
        }, Style.EMPTY);
        return FormattedText.composite(result);
    }

    private static FormattedText ellipsize(FormattedText text, int width, Metrics metrics) {
        FormattedText suffix = metrics.headByWidth(FormattedText.of("……"), width);
        FormattedText prefix = metrics.headByWidth(text, Math.max(0, width - metrics.width(suffix)));
        return FormattedText.composite(prefix, suffix);
    }

    public static void draw(GuiGraphics graphics, RenderArea area, RenderArea clip, ValueSource source) {
        if (!RenderGeometry.visible(area) || !RenderGeometry.visible(clip)) return;
        Metrics metrics = metrics();
        List<FormattedText> lines = formattedLines(source.value(), area.w(), source, metrics);
        if (lines.isEmpty()) return;
        float lineHeight = size(source, metrics);
        float scale = lineHeight / metrics.lineHeight();
        String overflow = overflow(source);
        boolean clipped = "clip".equals(overflow);
        // 祖先滚动时只裁剪，不让可见高度改变已排好的行数和对齐位置。
        int availableHeight = area.h();
        int availableWidth = (int) Math.floor(area.w() / scale);
        int count = clipped ? lines.size() : Math.min(lines.size(), Math.max(1, (int) Math.floor(availableHeight / lineHeight)));
        int color = BasicRenders.color(source, true);
        if ((color >>> 24) == 0) return;
        String align = source.property("text-align");
        if (align != null && !ALIGN.contains(align)) throw new IllegalArgumentException("无效 text-align: " + align);
        boolean shadow = "true".equals(source.property("text-shadow"));
        int height = (int) Math.ceil(count * lineHeight);
        int top = Math.max(0, (availableHeight - height) / 2);
        long millis = "scroll".equals(overflow) ? Util.getMillis() : 0;
        graphics.pose().pushPose();
        try {
            graphics.pose().translate(area.x(), area.y() + top, 0);
            graphics.pose().scale(scale, scale, 1);
            for (int index = 0; index < count; index++) {
                float y = area.y() + top + index * lineHeight;
                if (y + lineHeight <= clip.y()) continue;
                if (y >= clip.y() + clip.h()) break;
                FormattedText line = lines.get(index);
                if ("ellipsis".equals(overflow) && (metrics.width(line) > availableWidth
                        || index == count - 1 && count < lines.size())) {
                    line = ellipsize(line, availableWidth, metrics);
                }
                int space = availableWidth - metrics.width(line);
                int left = "center".equals(align) ? Math.round(space / 2.0F) : "right".equals(align) ? space : 0;
                if ("scroll".equals(overflow) && space < 0) left = -scrollOffset(-space, millis);
                Client.draw(graphics, line, left, index * metrics.lineHeight(), color, shadow);
            }
        } finally { graphics.pose().popPose(); }
    }

    private static final class Client {
        private static final Metrics METRICS = new Metrics() {
            @Override public int width(String text) { return net.minecraft.client.Minecraft.getInstance().font.width(text); }
            @Override public int width(FormattedText text) { return net.minecraft.client.Minecraft.getInstance().font.width(text); }
            @Override public int lineHeight() { return net.minecraft.client.Minecraft.getInstance().font.lineHeight; }
            @Override public List<FormattedText> split(String text, int width) {
                return net.minecraft.client.Minecraft.getInstance().font.getSplitter().splitLines(FormattedText.of(text), width, Style.EMPTY);
            }
            @Override public FormattedText headByWidth(FormattedText text, int width) {
                return net.minecraft.client.Minecraft.getInstance().font.getSplitter().headByWidth(text, Math.max(0, width), Style.EMPTY);
            }
        };

        private static void draw(GuiGraphics graphics, FormattedText text, int left, int top, int color, boolean shadow) {
            graphics.drawString(net.minecraft.client.Minecraft.getInstance().font,
                    Language.getInstance().getVisualOrder(text), left, top, color, shadow);
        }
    }
}
