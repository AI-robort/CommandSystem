package org.blackhuhu.commandsystem.api.html.tree;

import org.blackhuhu.commandsystem.api.html.css.CssIdentity;

import java.util.Objects;
import java.util.Set;

/**
 * 同一父节点内的复用键，不是全局唯一业务身份，也不是 CSS 结果缓存键。
 *
 * <p>tag、id 沿用解析器的大小写语义；缺省 id 规范为空串。
 * class 按词元集合比较，忽略顺序和重复词元。集合防御复制，不受原集合后续写入影响。
 * 同键可有多个候选，更新器必须逐个消费，不能用单值映射覆盖或重复复用旧节点。
 */
public record NodeKey(String tag, String id, Set<String> classes) {

    public NodeKey {
        Objects.requireNonNull(tag, "tag");
        id = id == null ? "" : id;
        classes = Set.copyOf(classes);
    }

    /** 从当前身份建立匹配键；读取不执行 CSS 匹配或推进版本。 */
    public static NodeKey from(CssIdentity identity) {
        Objects.requireNonNull(identity, "identity");
        return new NodeKey(identity.tag(), identity.id(), identity.classes());
    }
}
