package org.blackhuhu.commandsystem.subsystem.html.tree;

import org.blackhuhu.commandsystem.api.subsystem.html.file.FileNode;
import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderFunction;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.LayoutMethod;

import java.util.List;
import java.util.Map;
import java.util.SequencedMap;
import java.util.Set;

/**
 * 只属于一次成功准备的节点结果。保留当时的文件节点，绘制不再从句柄或注册表查最新版。
 * 位置由排布单独保存，因此仅移动、滚动或调整宽度时也可以复用这个结果。
 */
record CompiledNode(long id, FileNode file, ComponentBinding component, PageScript.Bindings bindings, NodeData data,
                    DataObject edits, Map<String, String> styles, List<RenderFunction> intrinsic,
                    List<RenderFunction> renders, SequencedMap<String, LayoutMethod> layouts,
                    Set<String> layoutInputs) {
    /** 只有排布步骤、读取的参数或有效状态发生变化时，才需要重新执行步骤。 */
    boolean sameLayout(CompiledNode other) {
        if (this == other) return true;
        if (!layouts.equals(other.layouts) || !layoutInputs.equals(other.layoutInputs)) return false;
        for (String key : layoutInputs) {
            if (data.getStates().contains(key) != other.data.getStates().contains(key)
                    || !NodeData.same(data.get(key).orElse(null), other.data.get(key).orElse(null))) return false;
        }
        return true;
    }
}
