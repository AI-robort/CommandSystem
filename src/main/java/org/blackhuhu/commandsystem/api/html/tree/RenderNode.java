package org.blackhuhu.commandsystem.api.html.tree;

import org.blackhuhu.commandsystem.api.html.css.CssIdentity;
import org.blackhuhu.commandsystem.api.html.tree.box.ChildBoxes;
import org.blackhuhu.commandsystem.api.html.tree.box.RenderBox;
import org.blackhuhu.commandsystem.api.html.tree.render.RenderSlot;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReadWriteLock;

/** 已装载的节点。只在同一父节点下匹配复用。读取整帧须持树读锁。 */
public interface RenderNode extends ChildBoxes {
    ReadWriteLock treeLock();
    NodeKey matchKey();
    CssIdentity cssIdentity();
    Map<String, String> attrs();
    Set<NodeState> states();
    @Override List<RenderBox> children();
    List<RenderNode> childNodes();
    List<RenderSlot> slots();
    /** 属性键到本次代码页上对应函数名的只读表。 */
    Map<String, String> events();
}
