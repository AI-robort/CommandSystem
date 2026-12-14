package org.blackhuhu.commandsystem.auto_register.html;

import org.blackhuhu.commandsystem.api.sub_system.html.register.RegisterEvent;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.event.EventKey;
import org.blackhuhu.commandsystem.api.util.version.Version;

public final class HtmlEvents {
    private HtmlEvents() {}

    @Version("1.0.0")
    @RegisterEvent(name = "onload", since = "1.0.0")
    public static final class Load implements EventKey {}

    @Version("1.0.0")
    @RegisterEvent(name = "onclick", params = {"x", "y", "button"}, since = "1.0.0")
    public static final class Click implements EventKey {}

    @Version("1.0.0")
    @RegisterEvent(name = "onmousedown", params = {"x", "y", "button"}, since = "1.0.0")
    public static final class Mousedown implements EventKey {}

    @Version("1.0.0")
    @RegisterEvent(name = "onmouseup", params = {"x", "y", "button"}, since = "1.0.0")
    public static final class Mouseup implements EventKey {}

    @Version("1.0.0")
    @RegisterEvent(name = "onmousemove", params = {"x", "y"}, since = "1.0.0")
    public static final class Mousemove implements EventKey {}

    @Version("1.0.0")
    @RegisterEvent(name = "onmouseenter", params = {"x", "y"}, since = "1.0.0")
    public static final class Mouseenter implements EventKey {}

    @Version("1.0.0")
    @RegisterEvent(name = "onmouseleave", params = {"x", "y"}, since = "1.0.0")
    public static final class Mouseleave implements EventKey {}

    @Version("1.0.0")
    @RegisterEvent(name = "ondrag", params = {"x", "y", "button", "dx", "dy"}, since = "1.0.0")
    public static final class Drag implements EventKey {}

    @Version("1.0.0")
    @RegisterEvent(name = "onscroll", params = {"x", "y", "dx", "dy"}, since = "1.0.0")
    public static final class Scroll implements EventKey {}

    @Version("1.0.0")
    @RegisterEvent(name = "onkeydown", params = {"key", "scanCode", "modifiers"}, since = "1.0.0")
    public static final class Keydown implements EventKey {}

    @Version("1.0.0")
    @RegisterEvent(name = "onkeyup", params = {"key", "scanCode", "modifiers"}, since = "1.0.0")
    public static final class Keyup implements EventKey {}

    @Version("1.0.0")
    @RegisterEvent(name = "onchar", params = {"character", "modifiers"}, since = "1.0.0")
    public static final class Char implements EventKey {}

    @Version("1.0.0")
    @RegisterEvent(name = "onchange", params = {"value"}, since = "1.0.0")
    public static final class Change implements EventKey {}
}
