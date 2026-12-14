package org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree;

import org.blackhuhu.commandsystem.api.gui_vm.input.GuiKeyInput;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiKeyInput.Binding;
import org.blackhuhu.commandsystem.api.sub_system.html.input.GuiActionHandler;
import org.blackhuhu.commandsystem.api.sub_system.html.input.GuiInputFrame;
import org.blackhuhu.commandsystem.api.sub_system.html.input.GuiInputFrame.Gesture;
import org.blackhuhu.commandsystem.api.sub_system.html.input.GuiInputFrame.Phase;
import org.blackhuhu.commandsystem.api.sub_system.html.input.SampleSource;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderNode;

import java.util.*;

/** 仅由前台页面处理输入。按下时固定匹配结果，按节点顺序选择手势，接手后不再竞争。 */
final class GuiInputSession {
    private static final long LONG_NS = 500_000_000L;
    private static final long DOUBLE_NS = 350_000_000L;
    private final Map<String, Press> held = new LinkedHashMap<>();
    private final Map<String, Pending> pending = new LinkedHashMap<>();
    private long sequence;
    private GuiKeyInput last;

    private static final class Choice {
        SimpleRenderNode node;
        final String action;
        final Gesture gesture;
        final Binding binding;
        final Map<String, Object> fields;
        GuiActionHandler handler;

        Choice(SimpleRenderNode node, String action, Binding binding, GuiActionHandler handler, GuiInputFrame press) {
            this.node = node;
            this.action = action;
            this.binding = binding;
            this.gesture = gesture(binding);
            this.handler = handler;
            var args = new LinkedHashMap<>(press.arguments());
            if (node.inputInstance() instanceof SampleSource source) {
                source.captureInput(action, press).forEach((key, value) ->
                        args.put(key, GuiFrameSnapshot.snapshot(value, 0)));
            }
            fields = Collections.unmodifiableMap(args);
        }

        boolean migrate(SimpleRenderRoot next) {
            var replacement = next.version.nodes.get(node.identity());
            if (replacement == null || node.inputInstance() != replacement.inputInstance()
                    || !HtmlInput.available(replacement)) return false;
            var bound = replacement.action(action);
            if (bound == null) return false;
            handler = bound;
            node = replacement;
            return true;
        }

        boolean same(Choice other) {
            return node.identity() == other.node.identity() && action.equals(other.action)
                    && (!(node.inputInstance() instanceof SampleSource source)
                    || source.sameInputTarget(action, fields, other.fields));
        }
    }

    private record Pending(Press press, GuiKeyInput release) {}

    private static final class Press {
        final long id;
        final GuiKeyInput start;
        final Set<String> keys;
        final List<String> eligible;
        final ArrayDeque<List<Choice>> groups = new ArrayDeque<>();
        final EnumSet<Gesture> attempted = EnumSet.noneOf(Gesture.class);
        List<RenderNode.Identity> hover;
        Choice owner;
        Gesture continuing;
        double lastX, lastY, threshold;
        boolean moved, crossed, ended;

        Press(long id, GuiKeyInput input, List<SimpleRenderNode> hover) {
            this.id = id;
            start = input;
            keys = input.candidates().sequencedKeySet();
            eligible = new ArrayList<>(keys);
            eligible.sort(Comparator.comparingInt((String action) ->
                    input.candidates().get(action).conditions().size()).reversed());
            lastX = input.x();
            lastY = input.y();
            if (input.arguments().containsKey("button")) this.hover = identities(hover);
        }

        void collect(List<SimpleRenderNode> route) {
            groups.clear();
            attempted.clear();
            var frame = new GuiFrameSnapshot(id, "", keys, Gesture.PRESS, Phase.BEGIN, start.key(),
                    start.downKeys(), start.downKeys(), 0, start.x(), start.y(), start.x(), start.y(),
                    0, 0, start.arguments(), false);
            for (var node : route) {
                var group = new ArrayList<Choice>();
                for (String action : eligible) {
                    var binding = start.candidates().get(action);
                    if (crossed && gesture(binding) != (continuing == null ? Gesture.DRAG : continuing)) continue;
                    var handler = node.action(action);
                    if (handler != null) group.add(new Choice(node, action, binding, handler, frame));
                }
                if (!group.isEmpty()) groups.addLast(group);
            }
            if (!groups.isEmpty()) {
                String value = groups.getFirst().getFirst().node.values().getOrDefault("drag-threshold", "4");
                threshold = Double.parseDouble(value);
                if (threshold < 0 || !Double.isFinite(threshold)) throw new IllegalArgumentException("无效 drag-threshold " + value);
            }
        }

        void migrate(SimpleRenderRoot next, GuiKeyInput last) {
            if (ended) return;
            if (owner != null) {
                if (!owner.migrate(next)) finish(Phase.CANCEL, last);
                return;
            }
            var current = groups.peekFirst();
            prune(choice -> !choice.migrate(next));
            // 按下时命中的节点已经消失，延迟单击不能改投其父节点。
            if (current != null && current != groups.peekFirst()) ended = true;
        }

        void prune(java.util.function.Predicate<Choice> remove) {
            for (var group : groups) group.removeIf(remove);
            while (!groups.isEmpty() && groups.getFirst().isEmpty()) next();
        }

        void next() {
            groups.removeFirst();
            attempted.clear();
        }

        boolean shortClick(GuiKeyInput at) {
            return !crossed && !moved && at.timeNanos() - start.timeNanos() < LONG_NS;
        }

        boolean invoke(Choice choice, Phase phase, GuiKeyInput input) {
            boolean entering = crossed && phase == Phase.BEGIN;
            boolean reset = entering || phase == Phase.CANCEL;
            var frame = new GuiFrameSnapshot(id, choice.action, keys, choice.gesture, phase, start.key(),
                    start.downKeys(), input.downKeys(), Math.max(0, input.timeNanos() - start.timeNanos()),
                    start.x(), start.y(), input.x(), input.y(), reset ? 0 : input.x() - lastX,
                    reset ? 0 : input.y() - lastY, choice.fields, entering && continuing != null);
            boolean accepted = choice.handler.handle(frame);
            if (!accepted && (phase == Phase.BEGIN || frame.isActivation())) return false;
            lastX = input.x();
            lastY = input.y();
            return true;
        }

        boolean deliver(Gesture gesture, GuiKeyInput at) {
            if (!attempted.add(gesture)) return false;
            boolean once = gesture == Gesture.SHORT || gesture == Gesture.DOUBLE || gesture == Gesture.RELEASE;
            for (var choice : groups.getFirst()) {
                if (choice.gesture != gesture) continue;
                if (!once) owner = choice;
                boolean accepted = false;
                try {
                    accepted = invoke(choice, once ? Phase.END : Phase.BEGIN, at);
                    if (accepted || ended) return true;
                } finally {
                    if (!accepted) owner = null;
                }
            }
            return false;
        }

        void finish(Phase phase, GuiKeyInput input) {
            ended = true;
            var previous = owner;
            owner = null;
            if (previous != null) invoke(previous, phase, input);
        }
    }

    private static Gesture gesture(Binding binding) {
        return Gesture.valueOf(binding.gesture().toUpperCase(Locale.ROOT));
    }

    private static List<RenderNode.Identity> identities(List<SimpleRenderNode> path) {
        return path.stream().map(SimpleRenderNode::identity).toList();
    }

    private static boolean matches(Binding binding, GuiKeyInput input) {
        for (var condition : binding.conditions().entrySet())
            if (input.isDown(condition.getKey()) != condition.getValue()) return false;
        return true;
    }

    void migrate(SimpleRenderRoot next) {
        for (var press : List.copyOf(held.values())) press.migrate(next, last);
        pending.values().removeIf(saved -> {
            saved.press.migrate(next, last);
            return saved.press.ended;
        });
    }

    boolean idle() { return held.isEmpty() && pending.isEmpty(); }

    void cancel(GuiKeyInput cancellation) {
        var previous = List.copyOf(held.values());
        pending.clear();
        held.clear();
        var at = cancellation == null ? last : cancellation;
        last = null;
        RuntimeException error = null;
        for (var press : previous) {
            try { press.finish(Phase.CANCEL, at); }
            catch (RuntimeException failure) {
                if (error == null) error = failure;
                else if (error != failure) error.addSuppressed(failure);
            }
        }
        if (error != null) throw error;
    }

    boolean input(GuiKeyInput input, List<SimpleRenderNode> route, List<SimpleRenderNode> hover) {
        last = input;
        for (var saved : List.copyOf(pending.values())) {
            if (input.timeNanos() - saved.release.timeNanos() >= DOUBLE_NS
                    && pending.remove(saved.press.start.key(), saved)) end(saved, false);
        }
        boolean moving = input.type() == GuiKeyInput.Type.MOVE || input.type() == GuiKeyInput.Type.DRAG;
        for (var press : List.copyOf(held.values())) {
            if (press.ended) continue;
            if (input.type() == GuiKeyInput.Type.PRESS || input.type() == GuiKeyInput.Type.RELEASE) {
                press.eligible.removeIf(action -> !matches(press.start.candidates().get(action), input));
                if (press.owner != null && !matches(press.owner.binding, input)) {
                    press.finish(Phase.CANCEL, input);
                    continue;
                }
                if (press.owner == null) press.prune(choice -> !matches(choice.binding, input));
            }
            if (moving || input.type() == GuiKeyInput.Type.TICK || input.type() == GuiKeyInput.Type.RELEASE) {
                if (press.hover != null && transfer(press, hover, input)) continue;
                if (moving || input.type() == GuiKeyInput.Type.TICK) advance(press, input, true);
            }
        }
        return switch (input.type()) {
            case PRESS -> {
                if (input.candidates().isEmpty()) yield false;
                var press = new Press(++sequence, input, hover);
                press.collect(route);
                if (press.groups.isEmpty()) yield false;
                held.put(input.key(), press);
                advance(press, input, false);
                if (!press.ended && press.owner == null && press.groups.isEmpty()) {
                    held.remove(input.key());
                    yield false;
                }
                yield true;
            }
            case RELEASE -> {
                var press = held.remove(input.key());
                if (press == null) yield false;
                if (!press.ended) {
                    if (press.owner != null) press.finish(Phase.END, input);
                    else yield end(new Pending(press, input), true);
                }
                yield true;
            }
            case REPEAT, DRAG -> held.containsKey(input.key());
            default -> false;
        };
    }

    private boolean transfer(Press press, List<SimpleRenderNode> hover, GuiKeyInput input) {
        var path = identities(hover);
        if (press.hover.equals(path)) return false;
        var previous = press.hover;
        press.hover = path;
        if (press.owner != null) {
            var owner = press.owner;
            int index = path.indexOf(owner.node.identity());
            if (index >= 0 && hover.subList(0, index).stream().noneMatch(node -> !previous.contains(node.identity())
                    && press.eligible.stream().anyMatch(action -> gesture(press.start.candidates().get(action)) == owner.gesture
                    && node.action(action) != null))) return false;
            press.continuing = owner.gesture;
            press.owner = null;
            press.invoke(owner, Phase.CANCEL, input);
            if (press.ended) return true;
        }
        press.crossed = true;
        press.collect(hover);
        advance(press, input, false);
        return true;
    }

    private static void advance(Press press, GuiKeyInput at, boolean update) {
        if (press.owner != null) {
            if (update) press.invoke(press.owner, Phase.UPDATE, at);
            return;
        }
        while (!press.groups.isEmpty() && !press.ended) {
            if (press.continuing != null) {
                if (press.deliver(press.continuing, at)) return;
            } else {
                if (press.deliver(Gesture.PRESS, press.start)) return;
                double distance = Math.hypot(at.x() - press.start.x(), at.y() - press.start.y());
                if (distance > 0 && distance >= press.threshold) press.moved = true;
                if (press.moved && press.deliver(Gesture.DRAG, at)) return;
                if (!press.moved && at.timeNanos() - press.start.timeNanos() >= LONG_NS
                        && press.deliver(Gesture.LONG, at)) return;
                for (var choice : press.groups.getFirst()) {
                    if (!press.attempted.contains(choice.gesture) && switch (choice.gesture) {
                        case SHORT, DOUBLE -> press.shortClick(at);
                        case LONG, DRAG -> !press.moved;
                        case RELEASE -> true;
                        default -> false;
                    }) return;
                }
            }
            press.next();
        }
    }

    private boolean end(Pending saved, boolean allowDouble) {
        Press press = saved.press;
        var at = saved.release;
        while (!press.groups.isEmpty() && !press.ended) {
            advance(press, at, false);
            if (press.owner != null) {
                press.finish(Phase.END, at);
                return true;
            }
            if (press.groups.isEmpty()) break;
            if (press.shortClick(at)) {
                if (allowDouble && press.groups.getFirst().stream().anyMatch(c -> c.gesture == Gesture.DOUBLE)) {
                    var first = pending.remove(press.start.key());
                    if (first != null) {
                        if (deliverDouble(first.press, saved)) return true;
                        end(first, false);
                    }
                    pending.put(press.start.key(), saved);
                    return true;
                }
                if (press.deliver(Gesture.SHORT, at)) return true;
            }
            if (press.deliver(Gesture.RELEASE, at)) return true;
            press.next();
        }
        return press.crossed || press.moved;
    }

    private static boolean deliverDouble(Press first, Pending second) {
        var next = second.press.groups.getFirst().stream().filter(c -> c.gesture == Gesture.DOUBLE).toList();
        var prior = first.groups.getFirst().stream().filter(c -> c.gesture == Gesture.DOUBLE).toList();
        if (prior.isEmpty() || !prior.getFirst().same(next.getFirst())) return false;
        for (var candidate : prior) {
            if (next.stream().anyMatch(candidate::same) && first.invoke(candidate, Phase.END, second.release))
                return true;
        }
        return false;
    }
}
