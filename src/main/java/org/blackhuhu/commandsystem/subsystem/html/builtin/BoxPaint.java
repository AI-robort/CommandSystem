package org.blackhuhu.commandsystem.subsystem.html.builtin;

import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderArea;
import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderFunction;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderFrame;

import java.util.Locale;
import java.util.Map;

/** 背景、边框占整个节点。颜色由 CSS 转换一次，多帧共享同一份绘制项。 */
public record BoxPaint(int color, boolean border) implements RenderFunction {
    private static final Map<String, Integer> NAMES = Map.ofEntries(
            Map.entry("transparent", 0), Map.entry("white", -1), Map.entry("black", 0xff000000),
            Map.entry("red", 0xffff0000), Map.entry("green", 0xff008000), Map.entry("blue", 0xff0000ff),
            Map.entry("gray", 0xff808080), Map.entry("grey", 0xff808080), Map.entry("yellow", 0xffffff00),
            Map.entry("aqua", 0xff00ffff), Map.entry("cyan", 0xff00ffff), Map.entry("magenta", 0xffff00ff),
            Map.entry("orange", 0xffffa500), Map.entry("darkgray", 0xffa9a9a9), Map.entry("darkgrey", 0xffa9a9a9));

    /** CSS 的透明度在最后一对，Minecraft 的 0xAARRGGBB 则放在开头。 */
    static int parse(String value) {
        String s = value.strip().toLowerCase(Locale.ROOT);
        Integer named = NAMES.get(s);
        if (named != null) return named;
        if (s.matches("0x[0-9a-f]{8}")) return Integer.parseUnsignedInt(s.substring(2), 16);
        if (s.matches("#[0-9a-f]{3,4}|#[0-9a-f]{6}|#[0-9a-f]{8}")) {
            String digits = s.substring(1);
            if (digits.length() <= 4) digits = digits.replaceAll("(.)", "$1$1");
            int rgb = Integer.parseUnsignedInt(digits, 16);
            return digits.length() == 8 ? Integer.rotateRight(rgb, 8) : rgb | 0xff000000;
        }
        boolean alpha = s.startsWith("rgba(");
        if ((alpha || s.startsWith("rgb(")) && s.endsWith(")")) {
            String[] channels = s.substring(s.indexOf('(') + 1, s.length() - 1).split(",", -1);
            if (channels.length != (alpha ? 4 : 3)) throw new IllegalArgumentException("无效颜色 " + value);
            double a = alpha ? Double.parseDouble(channels[3].strip()) : 1;
            if (!(a >= 0 && a <= 1)) throw new IllegalArgumentException("透明度超出范围 " + value);
            int result = (int) Math.round(a * 255);
            for (int i = 0; i < 3; i++) {
                int channel = Integer.parseInt(channels[i].strip());
                if (channel < 0 || channel > 255) throw new IllegalArgumentException("颜色分量超出范围 " + value);
                result = (result << 8) | channel;
            }
            return result;
        }
        throw new IllegalArgumentException("无效颜色 " + value);
    }

    public static int order(RenderFunction item) {
        return item instanceof BoxPaint paint ? (paint.border ? 1 : -1) : 0;
    }

    @Override public int minHeight(DataObject data, int width) { return 0; }

    @Override public void render(RenderFrame frame, DataObject data, RenderArea area) {
        if (color >>> 24 == 0 || area.w() == 0 || area.h() == 0) return;
        var graphics = frame.getGuiGraphics();
        int x = area.x(), y = area.y(), right = x + area.w(), bottom = y + area.h();
        int width = border ? data.get("border-width").map(v -> v.toJava(Integer.class)).orElse(1) : 0;
        if (border && width == 0) return;
        if (!border || 2L * width >= Math.min(area.w(), area.h())) {
            graphics.fill(x, y, right, bottom, color);
        } else if (width == 1) {
            graphics.renderOutline(x, y, area.w(), area.h(), color);
        } else {
            // 四个矩形不重叠，半透明边框的角只混合一次。
            graphics.fill(x, y, right, y + width, color);
            graphics.fill(x, bottom - width, right, bottom, color);
            graphics.fill(x, y + width, x + width, bottom - width, color);
            graphics.fill(right - width, y + width, right, bottom - width, color);
        }
    }
}
