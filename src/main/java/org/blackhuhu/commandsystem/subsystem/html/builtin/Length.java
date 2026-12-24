package org.blackhuhu.commandsystem.subsystem.html.builtin;

import java.util.Locale;
import java.util.regex.Pattern;

/** 样式转换只验证并保留单位，百分比在父内容范围确定后求值。 */
public record Length(double value, Unit unit) {
    public enum Unit { PX, PERCENT, AUTO }
    public static final Length AUTO = new Length(0, Unit.AUTO);
    public static final Length ZERO = new Length(0, Unit.PX);
    private static final Pattern SIZE = Pattern.compile("(?:\\d+\\.?\\d*|\\.\\d+)(?:px|%)?");

    static Length parse(String raw, boolean automatic) {
        String s = raw.strip().toLowerCase(Locale.ROOT);
        if (automatic && s.equals("auto")) return AUTO;
        if (!SIZE.matcher(s).matches()) throw new IllegalArgumentException("无效尺寸 " + raw);
        boolean relative = s.endsWith("%");
        String number = relative ? s.substring(0, s.length() - 1) : s.endsWith("px") ? s.substring(0, s.length() - 2) : s;
        double value = Double.parseDouble(number);
        if (!Double.isFinite(value) || value > Integer.MAX_VALUE)
            throw new IllegalArgumentException("尺寸超出范围 " + raw);
        return new Length(value, relative ? Unit.PERCENT : Unit.PX);
    }

    public int pixels(int reference, int fallback) {
        if (unit == Unit.AUTO || unit == Unit.PERCENT && reference < 0) return fallback;
        return Math.toIntExact(Math.round(unit == Unit.PERCENT ? reference * value / 100.0 : value));
    }

    static int fixed(String text, boolean positive) {
        Length length = parse(text, false);
        int px = length.pixels(0, 0);
        if (length.unit != Unit.PX || positive && (px == 0 || px > 512))
            throw new IllegalArgumentException("无效像素尺寸 " + text);
        return px;
    }

    public record Edges(Length top, Length right, Length bottom, Length left) {
        public static final Edges EMPTY = new Edges(ZERO, ZERO, ZERO, ZERO);

        static Edges parse(String value) {
            String[] parts = value.strip().split("\\s+");
            if (parts.length > 4) throw new IllegalArgumentException("边距最多指定四个值 " + value);
            var top = Length.parse(parts[0], false);
            var right = parts.length > 1 ? Length.parse(parts[1], false) : top;
            var bottom = parts.length > 2 ? Length.parse(parts[2], false) : top;
            var left = parts.length > 3 ? Length.parse(parts[3], false) : right;
            return new Edges(top, right, bottom, left);
        }
    }
}
