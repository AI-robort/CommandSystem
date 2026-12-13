package org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree.render;

import java.util.Locale;
import java.util.Map;

/** CSS 颜色转 Minecraft ARGB。CSS 八位十六进制的透明度在末尾，0x 写法的透明度在开头。 */
public final class BasicColors {
    private static final Map<String, Integer> NAMED = Map.ofEntries(
            Map.entry("white", 0xffffffff), Map.entry("black", 0xff000000), Map.entry("red", 0xffff0000),
            Map.entry("green", 0xff008000), Map.entry("blue", 0xff0000ff), Map.entry("yellow", 0xffffff00),
            Map.entry("gray", 0xff808080), Map.entry("grey", 0xff808080), Map.entry("cyan", 0xff00ffff),
            Map.entry("magenta", 0xffff00ff), Map.entry("orange", 0xffffa500), Map.entry("transparent", 0),
            Map.entry("darkgray", 0xffa9a9a9), Map.entry("darkgrey", 0xffa9a9a9), Map.entry("aqua", 0xff00ffff));

    private BasicColors() {}

    public static int parse(String value, int fallback) {
        if (value == null || value.isBlank()) return fallback;
        String color = value.trim().toLowerCase(Locale.ROOT);
        Integer named = NAMED.get(color);
        if (named != null) return named;
        try {
            if (color.startsWith("0x") && color.length() == 10) return Integer.parseUnsignedInt(color.substring(2), 16);
            if (color.startsWith("#")) {
                String digits = color.substring(1);
                if (digits.length() == 3 || digits.length() == 4) {
                    StringBuilder expanded = new StringBuilder();
                    for (char digit : digits.toCharArray()) expanded.append(digit).append(digit);
                    digits = expanded.toString();
                }
                if (digits.length() == 6) return 0xff000000 | Integer.parseUnsignedInt(digits, 16);
                if (digits.length() == 8) return Integer.rotateRight(Integer.parseUnsignedInt(digits, 16), 8);
            }
            if ((color.startsWith("rgb(") || color.startsWith("rgba(")) && color.endsWith(")")) {
                String[] components = color.substring(color.indexOf('(') + 1, color.length() - 1).split(",", -1);
                if (components.length != (color.startsWith("rgba(") ? 4 : 3)) throw new NumberFormatException();
                int rgb = 0;
                for (int i = 0; i < 3; i++) {
                    int channel = Integer.parseInt(components[i].trim());
                    if (channel < 0 || channel > 255) throw new NumberFormatException();
                    rgb = rgb << 8 | channel;
                }
                double alpha = components.length == 4 ? Double.parseDouble(components[3].trim()) : 1;
                if (!Double.isFinite(alpha) || alpha < 0 || alpha > 1) throw new NumberFormatException();
                return (int) Math.round(255 * alpha) << 24 | rgb;
            }
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException("无效颜色 " + value, failure);
        }
        throw new IllegalArgumentException("不支持的颜色 " + value);
    }
}
