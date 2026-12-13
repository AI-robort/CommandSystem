package org.blackhuhu.commandsystem.subsystem.gui_vm.html.css;

import org.blackhuhu.commandsystem.api.sub_system.html.css.CssCombinator;
import org.blackhuhu.commandsystem.api.sub_system.html.css.CssEngine;
import org.blackhuhu.commandsystem.api.sub_system.html.css.CssExecutor;
import org.blackhuhu.commandsystem.api.sub_system.html.css.CssIdentity;
import org.blackhuhu.commandsystem.api.sub_system.html.css.CssRule;
import org.blackhuhu.commandsystem.api.sub_system.html.css.CssRuleList;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;

/**
 * CssEngine 的默认实现：最右端特征索引 + 共享选择器状态 + 自右向左匹配。
 *
 * <p>单线程使用；一次遍历独占一个实例。规则列表在压栈时取 rules() 快照，
 * 同一层内文件重装不影响正在进行的遍历。
 * 匹配缓存只在一次查询内共享，不跨查询保留身份或树结构的旧结果。
 * 工作量取决于候选规则、实际访问的节点与共享状态数，不保证任意规则集下严格线性。
 */
public final class SimpleCssEngine implements CssEngine {

    private static final Comparator<IndexedRule> CASCADE_ORDER = Comparator
            .comparingInt((IndexedRule entry) -> entry.rule.exactSpecificity().ids())
            .thenComparingInt(entry -> entry.rule.exactSpecificity().classes())
            .thenComparingInt(entry -> entry.rule.exactSpecificity().tags())
            .thenComparingInt(entry -> entry.layer)
            .thenComparingInt(entry -> entry.position);

    /** 规则列表栈：栈顶在尾部，便于按压入顺序遍历。 */
    private final ArrayList<CssRuleList> ruleListStack = new ArrayList<>();

    /** 与 ruleListStack 一一对应的编译快照，记录本次压入持有的索引和状态。 */
    private final ArrayList<RuleFrame> ruleFrameStack = new ArrayList<>();

    private final Map<String, List<IndexedRule>> ruleIndex = new HashMap<>();
    private final Map<SelectorKey, SelectorState> selectorIndex = new HashMap<>();

    /** 身份栈。 */
    private final Deque<CssIdentity> identityStack = new ArrayDeque<>();

    /** 与身份栈一一对应的已排序命中规则。 */
    private final Deque<List<CssRule>> matchedStack = new ArrayDeque<>();

    @Override
    public List<CssRuleList> ruleLists() {
        return List.copyOf(ruleListStack);
    }

    @Override
    public CssRuleList currentRuleList() {
        return ruleListStack.isEmpty() ? null : ruleListStack.getLast();
    }

    @Override
    public CssIdentity currentIdentity() {
        return identityStack.peek();
    }

    @Override
    public List<CssRule> matchedRules() {
        List<CssRule> top = matchedStack.peek();
        return top == null ? List.of() : top;
    }

    @Override
    public boolean matches(CssRule rule, CssIdentity identity) {
        Objects.requireNonNull(rule, "rule");
        Objects.requireNonNull(identity, "identity");
        if (!isElement(identity)) {
            return false;
        }
        SelectorState selector = compileSelector(rule, new HashMap<>(), new HashMap<>(), new HashSet<>());
        if (selector == null) {
            return false;
        }
        MatchContext context = new MatchContext();
        context.evaluate(identity, Set.of(selector));
        return context.matched(identity, selector);
    }

    @Override
    public void pushRuleList(CssRuleList ruleList) {
        Objects.requireNonNull(ruleList, "ruleList");
        List<CssRule> snapshot = List.copyOf(ruleList.rules());
        Map<SelectorKey, SelectorState> additions = new HashMap<>();
        Set<SelectorState> retained = new HashSet<>();
        List<IndexedRule> entries = new ArrayList<>();
        int layer = ruleListStack.size();
        for (int position = 0; position < snapshot.size(); position++) {
            CssRule rule = snapshot.get(position);
            SelectorState selector = compileSelector(rule, selectorIndex, additions, retained);
            if (selector != null) {
                entries.add(new IndexedRule(rule, selector, indexKey(selector.key.segment()), layer, position));
            }
        }
        RuleFrame frame = new RuleFrame(List.copyOf(entries), Set.copyOf(retained));
        selectorIndex.putAll(additions);
        for (SelectorState selector : retained) {
            selector.references++;
        }
        for (IndexedRule entry : entries) {
            ruleIndex.computeIfAbsent(entry.key, ignored -> new ArrayList<>()).add(entry);
        }
        ruleListStack.add(ruleList);
        ruleFrameStack.add(frame);
    }

    @Override
    public void popRuleList(CssRuleList ruleList) {
        Objects.requireNonNull(ruleList, "ruleList");
        int top = ruleListStack.size() - 1;
        if (top < 0 || ruleListStack.get(top) != ruleList) {
            throw new IllegalStateException("popRuleList 与栈顶规则列表不对应: " + ruleList.file());
        }
        RuleFrame frame = ruleFrameStack.get(top);
        for (int position = frame.entries().size() - 1; position >= 0; position--) {
            IndexedRule entry = frame.entries().get(position);
            List<IndexedRule> bucket = ruleIndex.get(entry.key);
            bucket.removeLast();
            if (bucket.isEmpty()) {
                ruleIndex.remove(entry.key);
            }
        }
        for (SelectorState selector : frame.selectors()) {
            selector.references--;
            if (selector.references == 0) {
                selectorIndex.remove(selector.key);
            }
        }
        ruleListStack.remove(top);
        ruleFrameStack.remove(top);
    }

    @Override
    public Map<String, String> pushIdentity(CssIdentity identity, Set<String> states) {
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(states, "states");
        List<CssRule> matched = isElement(identity) ? collectMatched(identity) : List.of();
        Map<String, String> declarations = cascade(matched, states);
        identityStack.push(identity);
        matchedStack.push(matched);
        return declarations;
    }

    @Override
    public void popIdentity(CssIdentity identity) {
        Objects.requireNonNull(identity, "identity");
        if (identityStack.peek() != identity) {
            throw new IllegalStateException("popIdentity 与栈顶身份不对应");
        }
        identityStack.pop();
        matchedStack.pop();
    }

    @Override
    public void reset() {
        ruleListStack.clear();
        ruleFrameStack.clear();
        ruleIndex.clear();
        selectorIndex.clear();
        identityStack.clear();
        matchedStack.clear();
    }

    @Override
    public Map<String, String> cascade(List<CssRule> matchedRules, Set<String> states) {
        Objects.requireNonNull(matchedRules, "matchedRules");
        Objects.requireNonNull(states, "states");
        if (matchedRules.isEmpty()) {
            return Map.of();
        }
        Map<String, String> result = new LinkedHashMap<>();
        for (CssRule rule : matchedRules) {
            if (states.containsAll(rule.pseudoClasses())) {
                result.putAll(rule.executor().declarations());
            }
        }
        return Collections.unmodifiableMap(result);
    }

    /**
     * 用当前规则文件栈匹配目标，将通过状态筛选的执行器按低到高优先级整批装载。
     * 不压入或弹出身份栈；父子和兄弟关系直接取目标身份的真实关联。
     * 状态、身份或规则变化后由装载流程再次调用；不改变 pushIdentity 的纯计算契约。
     * 整批装载失败保留身份旧栈，最终声明等值时不推进身份修改戳。
     */
    public void apply(SimpleCssIdentity identity, Set<String> states) {
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(states, "states");
        List<CssExecutor> executors = new ArrayList<>();
        if (isElement(identity)) {
            for (CssRule rule : collectMatched(identity)) {
                if (states.containsAll(rule.pseudoClasses())) {
                    executors.add(rule.executor());
                }
            }
        }
        identity.replaceExecutors(executors);
    }

    /**
     * 只收集身份特征对应的候选，共享节点访问、片段判断和选择器前缀状态。
     * 索引桶的访问次序不参与层叠，最终显式按优先级、文件层和声明位置排序。
     */
    private List<CssRule> collectMatched(CssIdentity identity) {
        Set<String> keys = new LinkedHashSet<>();
        keys.add("*");
        keys.add(identity.tag());
        String id = identity.id();
        if (id != null && !id.isEmpty()) {
            keys.add("#" + id);
        }
        for (String className : identity.classes()) {
            keys.add("." + className);
        }
        List<IndexedRule> candidates = new ArrayList<>();
        for (String key : keys) {
            candidates.addAll(ruleIndex.getOrDefault(key, List.of()));
        }
        if (candidates.isEmpty()) {
            return List.of();
        }
        Set<SelectorState> selectors = new LinkedHashSet<>();
        for (IndexedRule candidate : candidates) {
            selectors.add(candidate.selector);
        }
        MatchContext context = new MatchContext();
        context.evaluate(identity, selectors);
        List<IndexedRule> matched = new ArrayList<>();
        for (IndexedRule candidate : candidates) {
            if (context.matched(identity, candidate.selector)) {
                matched.add(candidate);
            }
        }
        if (matched.isEmpty()) {
            return List.of();
        }
        matched.sort(CASCADE_ORDER);
        List<CssRule> rules = new ArrayList<>(matched.size());
        for (IndexedRule entry : matched) {
            rules.add(entry.rule);
        }
        return List.copyOf(rules);
    }

    /**
     * 编译相同前缀为同一状态；先暂存新增状态，确保解析失败不污染已装载索引。
     */
    private static SelectorState compileSelector(CssRule rule, Map<SelectorKey, SelectorState> existing,
                                                 Map<SelectorKey, SelectorState> additions,
                                                 Set<SelectorState> retained) {
        List<String> segments = List.copyOf(rule.selector());
        if (segments.isEmpty()) {
            return null;
        }
        List<CssCombinator> combinators = List.copyOf(rule.combinators());
        if (combinators.size() != segments.size() - 1) {
            throw new IllegalArgumentException("CSS 连接关系数量必须等于选择器片段数减一");
        }
        SelectorState previous = null;
        for (int position = 0; position < segments.size(); position++) {
            SelectorKey key = new SelectorKey(segments.get(position), previous,
                    position == 0 ? null : combinators.get(position - 1));
            SelectorState selector = existing.get(key);
            if (selector == null) {
                selector = additions.computeIfAbsent(key, SelectorState::new);
            }
            retained.add(selector);
            previous = selector;
        }
        return previous;
    }

    /** 最右端只提取一个必要特征作为入口，复合条件仍交给身份完整核验。 */
    public static String indexKey(String segment) {
        Matcher condition = SimpleCssIdentity.SELECTOR_CONDITION.matcher(segment);
        if (!condition.matches()) {
            return "*";
        }
        String classKey = null;
        Matcher features = SimpleCssIdentity.SELECTOR_FEATURE.matcher(condition.group(2));
        while (features.find()) {
            if (features.group(1).equals("#")) {
                return features.group();
            }
            if (classKey == null) {
                classKey = features.group();
            }
        }
        if (classKey != null) {
            return classKey;
        }
        String tag = condition.group(1);
        return tag == null ? "*" : tag;
    }

    private static boolean isElement(CssIdentity identity) {
        String tag = identity.tag();
        return tag != null && !tag.isEmpty();
    }

    private record SelectorKey(String segment, SelectorState previous, CssCombinator combinator) {
    }

    private static final class SelectorState {

        private final SelectorKey key;
        private int references;

        private SelectorState(SelectorKey key) {
            this.key = key;
        }
    }

    private static final class IndexedRule {

        private final CssRule rule;
        private final SelectorState selector;
        private final String key;
        private final int layer;
        private final int position;

        private IndexedRule(CssRule rule, SelectorState selector, String key, int layer, int position) {
            this.rule = rule;
            this.selector = selector;
            this.key = key;
            this.layer = layer;
            this.position = position;
        }
    }

    private record RuleFrame(List<IndexedRule> entries, Set<SelectorState> selectors) {
    }

    private enum Search {
        EXACT,
        ANCESTORS,
        PRECEDING_SIBLINGS
    }

    private record Cursor(NodeState node, SelectorState selector, Search search) {
    }

    private static final class NodeState {

        private final CssIdentity identity;
        private final Map<String, Boolean> conditions = new HashMap<>();
        private NodeState parent;
        private NodeState previous;
        private boolean parentKnown;
        private boolean previousKnown;
        private boolean childrenIndexed;

        private NodeState(CssIdentity identity) {
            this.identity = identity;
        }

        private boolean matches(String segment) {
            return conditions.computeIfAbsent(segment, identity::matches);
        }
    }

    /**
     * 一次查询的共享状态图。同一节点、选择器前缀与搜索方式只求值一次，
     * 用显式工作栈保留所有祖先及兄弟候选，避免递归深度和贪心丢失分支。
     */
    private static final class MatchContext {

        private final Map<CssIdentity, NodeState> nodes = new IdentityHashMap<>();
        private final Map<Cursor, Boolean> results = new HashMap<>();

        private boolean matched(CssIdentity identity, SelectorState selector) {
            return Boolean.TRUE.equals(results.get(new Cursor(node(identity), selector, Search.EXACT)));
        }

        private NodeState node(CssIdentity identity) {
            return identity == null ? null : nodes.computeIfAbsent(identity, NodeState::new);
        }

        private NodeState parent(NodeState current) {
            if (!current.parentKnown) {
                current.parent = node(current.identity.parent());
                current.parentKnown = true;
            }
            return current.parent;
        }

        private NodeState previous(NodeState current) {
            if (current.previousKnown) {
                return current.previous;
            }
            NodeState parent = parent(current);
            if (parent != null && !parent.childrenIndexed) {
                NodeState previous = null;
                for (CssIdentity sibling : parent.identity.children()) {
                    NodeState siblingNode = node(sibling);
                    siblingNode.previous = previous;
                    siblingNode.previousKnown = true;
                    if (isElement(sibling)) {
                        previous = siblingNode;
                    }
                }
                parent.childrenIndexed = true;
            }
            current.previousKnown = true;
            return current.previous;
        }

        private void evaluate(CssIdentity identity, Set<SelectorState> selectors) {
            Deque<Cursor> pending = new ArrayDeque<>();
            NodeState target = node(identity);
            for (SelectorState selector : selectors) {
                pending.push(new Cursor(target, selector, Search.EXACT));
            }
            while (!pending.isEmpty()) {
                Cursor cursor = pending.peek();
                if (results.containsKey(cursor)) {
                    pending.pop();
                } else if (cursor.search() == Search.EXACT) {
                    evaluateExact(cursor, pending);
                } else {
                    evaluateSearch(cursor, pending);
                }
            }
        }

        private void evaluateExact(Cursor cursor, Deque<Cursor> pending) {
            SelectorKey key = cursor.selector().key;
            if (!cursor.node().matches(key.segment())) {
                results.put(cursor, false);
                return;
            }
            if (key.previous() == null) {
                results.put(cursor, true);
                return;
            }
            NodeState next;
            Search search;
            switch (key.combinator()) {
                case CHILD -> {
                    next = parent(cursor.node());
                    search = Search.EXACT;
                }
                case DESCENDANT -> {
                    next = parent(cursor.node());
                    search = Search.ANCESTORS;
                }
                case ADJACENT_SIBLING -> {
                    next = previous(cursor.node());
                    search = Search.EXACT;
                }
                case GENERAL_SIBLING -> {
                    next = previous(cursor.node());
                    search = Search.PRECEDING_SIBLINGS;
                }
                default -> throw new IllegalStateException("未知 CSS 连接关系");
            }
            resolve(cursor, next == null ? null : new Cursor(next, key.previous(), search), pending);
        }

        private void evaluateSearch(Cursor cursor, Deque<Cursor> pending) {
            Cursor exact = new Cursor(cursor.node(), cursor.selector(), Search.EXACT);
            Boolean result = results.get(exact);
            if (result == null) {
                pending.push(exact);
            } else if (result) {
                results.put(cursor, true);
            } else {
                NodeState next = cursor.search() == Search.ANCESTORS
                        ? parent(cursor.node()) : previous(cursor.node());
                resolve(cursor, next == null ? null : new Cursor(next, cursor.selector(), cursor.search()), pending);
            }
        }

        private void resolve(Cursor cursor, Cursor dependency, Deque<Cursor> pending) {
            if (dependency == null) {
                results.put(cursor, false);
                return;
            }
            Boolean result = results.get(dependency);
            if (result == null) {
                pending.push(dependency);
            } else {
                results.put(cursor, result);
            }
        }
    }
}
