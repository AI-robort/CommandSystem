package org.blackhuhu.commandsystem.subsystem.gui_vm.html.css;

import org.blackhuhu.commandsystem.api.sub_system.html.css.CssExecutor;
import org.blackhuhu.commandsystem.api.sub_system.html.css.CssIdentity;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.util.infrastructure.ProducerStamp;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 最小 CSS 身份：支持 tag、#id、.class、* 及单节点复合条件，名称按原文区分大小写。
 * 不支持属性选择器、转义或函数；伪类状态由引擎筛选，不写进匹配片段。
 *
 * <p>单线程使用。父子关系由本实现维护，不接管实际渲染树；结构变化后需重新匹配。
 * 执行器须遵循只读声明契约，不得在装载后就地修改声明；每次查询从栈底向栈顶合并。
 */
public final class SimpleCssIdentity implements CssIdentity {
    static final Pattern SELECTOR_CONDITION = Pattern.compile(
            "(\\*|[\\p{L}_-][\\p{L}\\p{N}_-]*+)?((?:[.#][\\p{L}_-][\\p{L}\\p{N}_-]*+)*+)");
    static final Pattern SELECTOR_FEATURE = Pattern.compile("([.#])([\\p{L}_-][\\p{L}\\p{N}_-]*+)");

    private long applied;
    private final ProducerStamp producerStamp = new ProducerStamp();
    private final Runnable beforeWrite;
    private final Stamp stampView = new Stamp() {
        @Override
        public boolean same(Stamp other) {
            return other != null && other.value() == value();
        }

        @Override
        public long value() {
            return applied;
        }
    };
    private final List<SimpleCssIdentity> children = new ArrayList<>();
    private SimpleCssIdentity parent;
    private String tag;
    private String id;
    private Set<String> classes;
    private List<CssExecutor> executorStack = List.of();

    public SimpleCssIdentity(String tag) {
        this(tag, "", Set.of());
    }

    public SimpleCssIdentity(String tag, String id, Set<String> classes) {
        this(tag, id, classes, () -> {});
    }

    /** 已挂入渲染树的身份与节点共用写入约束。 */
    public SimpleCssIdentity(String tag, String id, Set<String> classes, Runnable beforeWrite) {
        this.beforeWrite = Objects.requireNonNull(beforeWrite);
        this.tag = Objects.requireNonNull(tag, "tag");
        this.id = Objects.requireNonNull(id, "id");
        this.classes = Set.copyOf(classes);
    }

    @Override
    public SimpleCssIdentity parent() {
        return parent;
    }

    @Override
    public List<CssIdentity> children() {
        return List.copyOf(children);
    }

    @Override
    public String tag() {
        return tag;
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public Set<String> classes() {
        return classes;
    }

    @Override
    public List<CssExecutor> executors() {
        return executorStack;
    }

    @Override
    public Map<String, String> declarations() {
        return mergeExecutors(executorStack);
    }

    @Override
    public Stamp stamp() {
        return stampView;
    }

    @Override
    public boolean matches(String condition) {
        Objects.requireNonNull(condition, "condition");
        if (tag.isEmpty() || condition.isEmpty()) {
            return false;
        }
        Matcher matcher = SELECTOR_CONDITION.matcher(condition);
        if (!matcher.matches()) {
            return false;
        }
        String expectedTag = matcher.group(1);
        if (expectedTag != null && !expectedTag.equals("*") && !tag.equals(expectedTag)) {
            return false;
        }
        Matcher features = SELECTOR_FEATURE.matcher(matcher.group(2));
        while (features.find()) {
            String name = features.group(2);
            if (features.group(1).equals("#") ? !id.equals(name) : !classes.contains(name)) {
                return false;
            }
        }
        return true;
    }

    /** 更新节点特征；初次构造的戳为 0，等值更新不推进戳。 */
    public void update(String tag, String id, Set<String> classes) {
        beforeWrite.run();
        String nextTag = Objects.requireNonNull(tag, "tag");
        String nextId = Objects.requireNonNull(id, "id");
        Set<String> nextClasses = Set.copyOf(classes);
        if (this.tag.equals(nextTag) && this.id.equals(nextId) && this.classes.equals(nextClasses)) {
            return;
        }
        this.tag = nextTag;
        this.id = nextId;
        this.classes = nextClasses;
        producerStamp.now();
        applied = producerStamp.value();
    }

    /** 建立双向父子关系，禁止成环；已有其他父节点的身份须先移除。 */
    /** 作用域的内部容器只继承祖先上下文，不占宿主的同级选择器位置。 */
    public void bindParent(SimpleCssIdentity host) {
        beforeWrite.run();
        parent = host;
    }

    public void replaceChildren(List<SimpleCssIdentity> next) {
        beforeWrite.run();
        for (var old : children) if (old.parent == this) old.parent = null;
        children.clear();
        for (var child : next) addChild(child);
    }

    public void addChild(SimpleCssIdentity child) {
        beforeWrite.run();
        child.beforeWrite.run();
        Objects.requireNonNull(child, "child");
        for (SimpleCssIdentity ancestor = this; ancestor != null; ancestor = ancestor.parent) {
            if (ancestor == child) {
                throw new IllegalArgumentException("CSS 身份父子关系不能成环");
            }
        }
        if (child.parent == this) {
            return;
        }
        if (child.parent != null) {
            throw new IllegalStateException("CSS 身份已有父节点，请先移除");
        }
        children.add(child);
        child.parent = this;
    }

    /** 移除直接子节点并断开父引用；结构变化本身不计入节点数据修改戳。 */
    public boolean removeChild(SimpleCssIdentity child) {
        beforeWrite.run();
        child.beforeWrite.run();
        Objects.requireNonNull(child, "child");
        if (child.parent != this) {
            return false;
        }
        children.remove(child);
        child.parent = null;
        return true;
    }

    @Override
    public void pushExecutor(CssExecutor executor) {
        List<CssExecutor> replacement = new ArrayList<>(executorStack);
        replacement.add(Objects.requireNonNull(executor, "executor"));
        replaceExecutors(replacement);
    }

    @Override
    public void clearExecutors() {
        replaceExecutors(List.of());
    }

    /** 内部装载入口：先完成全部合并，再整批发布，失败或等值重装不推进戳。 */
    /** 候选视图只重新连接父子关系。未失效的 CSS 结果沿用冻结的执行器表。 */
    public void inherit(SimpleCssIdentity previous) {
        beforeWrite.run();
        executorStack = previous.executorStack;
        applied = previous.stamp().value();
    }

    void replaceExecutors(List<? extends CssExecutor> executors) {
        beforeWrite.run();
        List<CssExecutor> replacement = List.copyOf(executors);
        Map<String, String> previousDeclarations = declarations();
        Map<String, String> nextDeclarations = mergeExecutors(replacement);
        executorStack = replacement;
        if (!previousDeclarations.equals(nextDeclarations)) {
            producerStamp.now();
            applied = producerStamp.value();
        }
    }

    private static Map<String, String> mergeExecutors(List<? extends CssExecutor> executors) {
        Map<String, String> result = new LinkedHashMap<>();
        for (CssExecutor executor : executors) {
            result.putAll(Objects.requireNonNull(executor.declarations(), "executor.declarations"));
        }
        return Collections.unmodifiableMap(result);
    }
}
