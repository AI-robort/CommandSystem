package org.blackhuhu.commandsystem.subsystem.html.builtin;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;
import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderArea;
import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderFunction;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderFrame;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.regex.Pattern;

/** 每个文本实例缓存断行和可视字符序列。候选排布期间，前台仍可使用上一版。 */
final class TextPaint implements RenderFunction {
    private static final Pattern SPACES = Pattern.compile("[ \\n\\t\\f]+");
    private static final FormattedText ELLIPSIS = FormattedText.of("…");
    private record Key(Language language, String text, int width, int size, int line, String spaces, String overflow) {}
    private record Line(FormattedCharSequence text, int width, FormattedCharSequence truncated, int truncatedWidth) {}
    private record Layout(Key key, float scale, int height, List<Line> lines) {}
    private volatile Layout latest, previous;

    private static <T> T get(DataObject data, String key, Class<T> type, T fallback) {
        return data.get(key).filter(v -> !v.current().isNull()).map(v -> v.toJava(type)).orElse(fallback);
    }

    private static Key key(DataObject data, int width) {
        String text = get(data, "text", String.class, null);
        if (text == null) text = get(data, "value", Object.class, "").toString();
        int size = get(data, "font-size", Integer.class, 9);
        int line = get(data, "line-height", Integer.class, 0);
        return new Key(Language.getInstance(), text, width, size, line == 0 ? size : line,
                get(data, "white-space", String.class, "normal"), get(data, "text-overflow", String.class, "clip"));
    }

    private Layout cached(Key key) {
        var a = latest;
        if (a != null && a.key.equals(key)) return a;
        var b = previous;
        return b != null && b.key.equals(key) ? b : null;
    }

    /** FontSet 的字形缓存由游戏线程维护。只提交不可变文本参数，不持有页面锁或画笔。 */
    private Layout prepare(Key key) {
        var existing = cached(key);
        if (existing != null) return existing;
        var font = Minecraft.getInstance().font;
        String text = key.text.replace("\r\n", "\n").replace('\r', '\n');
        if (!key.spaces.startsWith("pre")) text = SPACES.matcher(text).replaceAll(" ").strip();
        float scale = (float) key.size / font.lineHeight;
        int available = Math.max(1, (int) Math.floor(key.width / (double) scale));
        boolean wrap = !key.spaces.equals("nowrap") && !key.spaces.equals("pre") && !key.overflow.equals("scroll");
        var lines = new ArrayList<Line>();
        if (!text.isEmpty() && key.width > 0) {
            String[] paragraphs = text.split("\n", -1);
            for (int i = 0; i < paragraphs.length; i++) {
                var paragraph = FormattedText.of(paragraphs[i]);
                var parts = wrap && !paragraphs[i].isEmpty()
                        ? font.getSplitter().splitLines(paragraph, available, Style.EMPTY) : List.of(paragraph);
                for (int j = 0; j < parts.size(); j++) {
                    var part = parts.get(j);
                    boolean more = j + 1 < parts.size() || i + 1 < paragraphs.length;
                    lines.add(line(font, key, part, available, more));
                }
            }
        }
        var result = new Layout(key, scale, Math.multiplyExact(lines.size(), key.line), List.copyOf(lines));
        previous = latest;
        latest = result;
        return result;
    }

    private static Line line(Font font, Key key, FormattedText raw, int width, boolean more) {
        boolean ellipsis = key.overflow.equals("ellipsis");
        var normal = key.language.getVisualOrder(ellipsis ? font.ellipsize(raw, width) : raw);
        var last = normal;
        if (ellipsis && more) {
            int space = Math.max(0, width - font.width(ELLIPSIS));
            last = key.language.getVisualOrder(FormattedText.composite(font.substrByWidth(raw, space), ELLIPSIS));
        }
        int lineWidth = font.width(normal);
        return new Line(normal, lineWidth, last, last == normal ? lineWidth : font.width(last));
    }

    @Override public int minHeight(DataObject data, int width) {
        if (width == 0) return 0;
        var key = key(data, width);
        var layout = cached(key);
        if (layout != null) return layout.height;
        try {
            return Minecraft.getInstance().submit(() -> prepare(key)).get().height;
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
            throw new CancellationException("文字测量已过期");
        } catch (ExecutionException failure) {
            throw new IllegalArgumentException("文字测量失败", failure.getCause());
        }
    }

    @Override public void render(RenderFrame frame, DataObject data, RenderArea area) {
        int color = get(data, "color", Integer.class, 0xffffffff);
        if (color >>> 24 == 0 || area.w() == 0 || area.h() == 0) return;
        var key = key(data, area.w());
        var layout = prepare(key);
        if (layout.lines.isEmpty()) return;
        var graphics = frame.getGuiGraphics();
        var font = Minecraft.getInstance().font;
        boolean shadow = get(data, "text-shadow", Boolean.class, false);
        String align = get(data, "text-align", String.class, "left");
        int count = Math.min(layout.lines.size(), Math.max(1, key.overflow.equals("ellipsis")
                ? area.h() / key.line : Math.ceilDiv(area.h(), key.line)));
        float top = Math.max(0, (area.h() - layout.height) / 2f) + (key.line - key.size) / 2f;
        float available = area.w() / layout.scale;
        var pose = graphics.pose();
        pose.pushPose();
        try {
            pose.translate(area.x(), area.y() + top, 0);
            pose.scale(layout.scale, layout.scale, 1);
            for (int i = 0; i < count; i++) {
                var line = layout.lines.get(i);
                boolean last = i == count - 1 && count < layout.lines.size();
                float free = available - (last ? line.truncatedWidth : line.width);
                float x = switch (align) {
                    case "center" -> free / 2f;
                    case "right" -> free;
                    default -> 0;
                };
                if (free < 0 && key.overflow.equals("scroll")) {
                    double phase = 2 * Math.PI * Util.getMillis() / Math.max(3000, -free * 160);
                    x = (float) (free * (1 - Math.cos(phase)) / 2);
                }
                graphics.drawString(font, last ? line.truncated : line.text, x, i * key.line / layout.scale, color, shadow);
            }
        } finally {
            pose.popPose();
        }
    }
}
