package org.blackhuhu.commandsystem.api.html.tree;

import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaRef;
import org.blackhuhu.commandsystem.api.html.css.CssRuleList;
import org.blackhuhu.commandsystem.api.html.file.scope.CompiledTree;
import org.blackhuhu.commandsystem.api.html.tree.box.ChildBoxes;
import org.blackhuhu.commandsystem.api.html.tree.box.RenderBox;
import org.blackhuhu.commandsystem.api.html.tree.update.ReloadForest;
import java.util.List;
import java.util.concurrent.locks.ReadWriteLock;

/** 页面或嵌入作用域的运行时根。页面负责回收，所有子根沿用本页的更新批次。 */
public interface RenderRoot {
    ReadWriteLock treeLock();
    ReloadForest reloadForest();
    CompiledTree template();
    /** 纯静态模板无脚本时返回 null。 */
    LuaRef luaRef();
    List<CssRuleList> cssLists();
    RenderBox box();
    ChildBoxes childBoxes();
    List<RenderNode> nodes();
    List<RenderRoot> rootList();
    boolean ready();
}
