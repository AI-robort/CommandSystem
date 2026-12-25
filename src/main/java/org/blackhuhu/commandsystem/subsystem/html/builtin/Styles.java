package org.blackhuhu.commandsystem.subsystem.html.builtin;

import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterCss;
import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderFunction;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.CssProperty;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;

import java.util.List;
import java.util.Locale;

/** 各键独立选版。外观按需生成绘制项，其余属性仅提供参数和排布依赖。 */
public final class Styles {
    private Styles() {}

    public static final String BOX = "html.box";
    public static final String FLOW = "html.flow";

    private static String choice(String value, String... allowed) {
        String key = value.strip().toLowerCase(Locale.ROOT);
        if (key.equals("flex-start")) key = "start";
        if (key.equals("flex-end")) key = "end";
        for (String item : allowed) if (item.equals(key)) return item;
        throw new IllegalArgumentException("无效样式值 " + value);
    }

    private abstract static class Parameter<T> implements CssProperty<T> {
        @Override public List<RenderFunction> render(T value) { return List.of(); }
    }

    @Version("1.0") @RegisterCss(value = "overflow-y", layouts = {BOX, FLOW})
    public static final class VerticalOverflow extends Parameter<String> {
        @Override public String compute(String value) { return choice(value, "hidden", "auto", "scroll"); }
    }

    @Version("1.0") @RegisterCss(value = "text", layouts = {BOX, FLOW})
    public static final class Text extends Parameter<String> {
        @Override public String compute(String value) { return value; }
    }

    @Version("1.0") @RegisterCss(value = "color", inherited = true)
    public static final class Color extends Parameter<Integer> {
        @Override public Integer compute(String value) { return BoxPaint.parse(value); }
    }

    @Version("1.0") @RegisterCss("background-color")
    public static final class BackgroundColor extends Parameter<Integer> {
        @Override public Integer compute(String value) { return BoxPaint.parse(value); }
        @Override public List<RenderFunction> render(Integer value) { return List.of(new BoxPaint(value, false)); }
    }

    @Version("1.0") @RegisterCss("background")
    public static final class Background extends Parameter<Integer> {
        @Override public Integer compute(String value) { return BoxPaint.parse(value); }
        @Override public List<RenderFunction> render(Integer value) { return List.of(new BoxPaint(value, false)); }
    }

    @Version("1.0") @RegisterCss(value = "border-color", layouts = {BOX, FLOW})
    public static final class BorderColor extends Parameter<Integer> {
        @Override public Integer compute(String value) { return BoxPaint.parse(value); }
        @Override public List<RenderFunction> render(Integer value) { return List.of(new BoxPaint(value, true)); }
    }

    @Version("1.0") @RegisterCss(value = "border-width", layouts = {BOX, FLOW})
    public static final class BorderWidth extends Parameter<Integer> {
        @Override public Integer compute(String value) { return Length.fixed(value, false); }
    }

    @Version("1.0") @RegisterCss(value = "font-size", inherited = true, layouts = {BOX, FLOW})
    public static final class FontSize extends Parameter<Integer> {
        @Override public Integer compute(String value) { return Length.fixed(value, true); }
    }

    @Version("1.0") @RegisterCss(value = "line-height", inherited = true, layouts = {BOX, FLOW})
    public static final class LineHeight extends Parameter<Integer> {
        @Override public Integer compute(String value) { return value.strip().equalsIgnoreCase("normal") ? 0 : Length.fixed(value, true); }
    }

    @Version("1.0") @RegisterCss(value = "text-shadow", inherited = true)
    public static final class TextShadow extends Parameter<Boolean> {
        @Override public Boolean compute(String value) { return Boolean.valueOf(choice(value, "true", "false")); }
    }

    @Version("1.0") @RegisterCss(value = "text-align", inherited = true)
    public static final class TextAlign extends Parameter<String> {
        @Override public String compute(String value) { return choice(value, "left", "center", "right"); }
    }

    @Version("1.0") @RegisterCss(value = "white-space", inherited = true, layouts = {BOX, FLOW})
    public static final class WhiteSpace extends Parameter<String> {
        @Override public String compute(String value) { return choice(value, "normal", "nowrap", "pre", "pre-wrap"); }
    }

    @Version("1.0") @RegisterCss(value = "text-overflow", inherited = true, layouts = {BOX, FLOW})
    public static final class TextOverflow extends Parameter<String> {
        @Override public String compute(String value) { return choice(value, "clip", "ellipsis", "scroll"); }
    }

    @Version("1.0") @RegisterCss(value = "display", layouts = {BOX, FLOW})
    public static final class Display extends Parameter<String> {
        @Override public String compute(String value) { return choice(value, "block", "none", "flex"); }
    }

    @Version("1.0") @RegisterCss(value = "direction", layouts = {BOX, FLOW})
    public static final class Direction extends Parameter<String> {
        @Override public String compute(String value) { return choice(value, "column", "row"); }
    }

    @Version("1.0") @RegisterCss(value = "justify-content", layouts = {BOX, FLOW})
    public static final class JustifyContent extends Parameter<String> {
        @Override public String compute(String value) { return choice(value, "start", "center", "end", "space-between", "space-around", "space-evenly"); }
    }

    @Version("1.0") @RegisterCss(value = "align-items", layouts = {BOX, FLOW})
    public static final class AlignItems extends Parameter<String> {
        @Override public String compute(String value) { return choice(value, "start", "center", "end", "stretch"); }
    }

    @Version("1.0") @RegisterCss(value = "gap", layouts = {BOX, FLOW})
    public static final class Gap extends Parameter<Length> {
        @Override public Length compute(String value) { return Length.parse(value, false); }
    }

    @Version("1.0") @RegisterCss(value = "width", layouts = {BOX, FLOW})
    public static final class Width extends Parameter<Length> {
        @Override public Length compute(String value) { return Length.parse(value, true); }
    }

    @Version("1.0") @RegisterCss(value = "height", layouts = {BOX, FLOW})
    public static final class Height extends Parameter<Length> {
        @Override public Length compute(String value) { return Length.parse(value, true); }
    }

    @Version("1.0") @RegisterCss(value = "min-width", layouts = {BOX, FLOW})
    public static final class MinWidth extends Parameter<Length> {
        @Override public Length compute(String value) { return Length.parse(value, true); }
    }

    @Version("1.0") @RegisterCss(value = "max-width", layouts = {BOX, FLOW})
    public static final class MaxWidth extends Parameter<Length> {
        @Override public Length compute(String value) { return Length.parse(value, true); }
    }

    @Version("1.0") @RegisterCss(value = "min-height", layouts = {BOX, FLOW})
    public static final class MinHeight extends Parameter<Length> {
        @Override public Length compute(String value) { return Length.parse(value, true); }
    }

    @Version("1.0") @RegisterCss(value = "max-height", layouts = {BOX, FLOW})
    public static final class MaxHeight extends Parameter<Length> {
        @Override public Length compute(String value) { return Length.parse(value, true); }
    }

    @Version("1.0") @RegisterCss(value = "padding", layouts = {BOX, FLOW})
    public static final class Padding extends Parameter<Length.Edges> {
        @Override public Length.Edges compute(String value) { return Length.Edges.parse(value); }
    }

    @Version("1.0") @RegisterCss(value = "padding-top", layouts = {BOX, FLOW})
    public static final class PaddingTop extends Parameter<Length> {
        @Override public Length compute(String value) { return Length.parse(value, false); }
    }

    @Version("1.0") @RegisterCss(value = "padding-right", layouts = {BOX, FLOW})
    public static final class PaddingRight extends Parameter<Length> {
        @Override public Length compute(String value) { return Length.parse(value, false); }
    }

    @Version("1.0") @RegisterCss(value = "padding-bottom", layouts = {BOX, FLOW})
    public static final class PaddingBottom extends Parameter<Length> {
        @Override public Length compute(String value) { return Length.parse(value, false); }
    }

    @Version("1.0") @RegisterCss(value = "padding-left", layouts = {BOX, FLOW})
    public static final class PaddingLeft extends Parameter<Length> {
        @Override public Length compute(String value) { return Length.parse(value, false); }
    }

    @Version("1.0") @RegisterCss(value = "margin", layouts = {BOX, FLOW})
    public static final class Margin extends Parameter<Length.Edges> {
        @Override public Length.Edges compute(String value) { return Length.Edges.parse(value); }
    }

    @Version("1.0") @RegisterCss(value = "margin-top", layouts = {BOX, FLOW})
    public static final class MarginTop extends Parameter<Length> {
        @Override public Length compute(String value) { return Length.parse(value, false); }
    }

    @Version("1.0") @RegisterCss(value = "margin-right", layouts = {BOX, FLOW})
    public static final class MarginRight extends Parameter<Length> {
        @Override public Length compute(String value) { return Length.parse(value, false); }
    }

    @Version("1.0") @RegisterCss(value = "margin-bottom", layouts = {BOX, FLOW})
    public static final class MarginBottom extends Parameter<Length> {
        @Override public Length compute(String value) { return Length.parse(value, false); }
    }

    @Version("1.0") @RegisterCss(value = "margin-left", layouts = {BOX, FLOW})
    public static final class MarginLeft extends Parameter<Length> {
        @Override public Length compute(String value) { return Length.parse(value, false); }
    }
}
