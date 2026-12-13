package org.blackhuhu.commandsystem.auto_register.html;

import org.blackhuhu.commandsystem.api.sub_system.html.file.scope.*;
import org.blackhuhu.commandsystem.api.sub_system.html.register.RegisterScope;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderRoot;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.data.NodeWatch;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree.HtmlScopes;

public final class ScopeMethods {
    private ScopeMethods() {}

    @Version("1.0.0") @RegisterScope(name = "if", since = "1.0.0")
    public static final class Conditional implements ScopeMethod {
        @Override public NodeWatch create(String key, String expression, RenderRoot root, CompiledTree.Node host) {
            return HtmlScopes.conditional(key, expression, root, host);
        }
    }

    @Version("1.0.0") @RegisterScope(name = "for", since = "1.0.0")
    public static final class Loop implements ScopeMethod {
        @Override public NodeWatch create(String key, String expression, RenderRoot root, CompiledTree.Node host) {
            return HtmlScopes.loop(key, expression, root, host);
        }
    }

}
