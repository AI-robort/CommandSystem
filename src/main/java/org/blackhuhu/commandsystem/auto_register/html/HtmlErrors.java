package org.blackhuhu.commandsystem.auto_register.html;

import org.blackhuhu.commandsystem.api.sub_system.html.error.*;
import org.blackhuhu.commandsystem.api.util.version.Version;

@Version("1.0.0")
@RegisterErrorHandler(key = "html", strategy = "log", since = "1.0.0")
public final class HtmlErrors implements ErrorHandler {
    @Override public boolean handle(ErrorContext context) {
        context.report("HTML " + context.key() + " 失败");
        return true;
    }
}
