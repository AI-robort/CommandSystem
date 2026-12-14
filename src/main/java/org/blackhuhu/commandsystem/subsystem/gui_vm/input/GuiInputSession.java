package org.blackhuhu.commandsystem.subsystem.gui_vm.input;

import org.blackhuhu.commandsystem.api.gui_vm.input.GuiActionHandler;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiInputFrame;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiInputFrame.Gesture;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiInputFrame.Phase;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiKeyTarget;
import org.blackhuhu.commandsystem.subsystem.gui_vm.input.KeyBindings.Binding;

import java.util.*;
import java.util.function.UnaryOperator;

/** 每个 GuiVM 独占一份。按下时固定候选，只让命中链实际支持的手势参与竞争。 */
final class GuiInputSession {
    private static final long LONG_NS = 500_000_000L;
    private static final long DOUBLE_NS = 350_000_000L;
    private final Map<String, Press> held = new LinkedHashMap<>();
    private final Map<String, Pending> pending = new LinkedHashMap<>();
    private GuiFrameSnapshot last;

    private static final class Choice {
        GuiKeyTarget node;
        final String action;
        final Gesture gesture;
        final Binding binding;
        final Map<String, Object> fields;
        GuiActionHandler handler;

        Choice(GuiKeyTarget node, String action, Binding binding, GuiActionHandler handler, GuiFrameSnapshot press) {
            this.node = node;
            this.action = action;
            this.binding = binding;
            this.gesture = binding.gesture();
            this.handler = handler;
            var source = node.sampleSource();
            if (source == null) {
                fields = press.physicalArgs();
            } else {
                var args = new LinkedHashMap<String, Object>();
                source.captureInput(action, press).forEach((key, value) ->
                        args.put(key, GuiFrameSnapshot.snapshot(value, 0)));
                args.putAll(press.physicalArgs());
                fields = Collections.unmodifiableMap(args);
            }
        }

        boolean migrate(UnaryOperator<GuiKeyTarget> remap) {
            var replacement = remap.apply(node);
            if (replacement == null || replacement.identity() != node.identity()) return false;
            var bound = replacement.action(action);
            if (bound == null) return false;
            handler = bound;
            node = replacement;
            return true;
        }

        boolean same(Choice other) {
            var source = node.sampleSource();
            return node.identity() == other.node.identity() && action.equals(other.action)
                    && (source == null || source.sameInputTarget(action, fields, other.fields));
        }
    }

    private record Pending(Press press, GuiFrameSnapshot release) {}

    private static final class Press {
        final GuiFrameSnapshot start;
        final List<String> eligible;
        final ArrayDeque<List<Choice>> groups = new ArrayDeque<>();
        final EnumSet<Gesture> attempted = EnumSet.noneOf(Gesture.class);
        List<Object> hover;
        Choice owner;
        Gesture continuing;
        double lastX, lastY, threshold;
        boolean moved, crossed, ended;

        Press(GuiFrameSnapshot input, List<? extends GuiKeyTarget> hover) {
            start = input;
            eligible = new ArrayList<>(input.candidateActionKeys());
            eligible.sort(Comparator.comparingInt((String action) ->
                    input.origin().candidates().get(action).conditions().size()).reversed());
            lastX = input.x();
            lastY = input.y();
            if (input.mouseButton() >= 0) this.hover = identities(hover);
        }

        void collect(List<? extends GuiKeyTarget> route) {
            groups.clear();
            attempted.clear();
            for (var node : route) {
                var group = new ArrayList<Choice>();
                for (String action : eligible) {
                    var binding = start.origin().candidates().get(action);
                    if (crossed && binding.gesture() != (continuing == null ? Gesture.DRAG : continuing)) continue;
                    var handler = node.action(action);
                    if (handler != null) group.add(new Choice(node, action, binding, handler, start));
                }
                if (!group.isEmpty()) groups.addLast(group);
            }
            if (!groups.isEmpty()) {
                threshold = groups.getFirst().getFirst().node.dragThreshold();
                if (threshold < 0 || !Double.isFinite(threshold)) throw new IllegalArgumentException("无效拖动阈值 " + threshold);
            }
        }

        void migrate(UnaryOperator<GuiKeyTarget> next, GuiFrameSnapshot last) {
            if (ended) return;
            if (owner != null) {
                if (!owner.migrate(next)) finish(Phase.CANCEL, last);
                return;
            }
            var current = groups.peekFirst();
            prune(choice -> !choice.migrate(next));
            // 按下时命中的节点已经消失，延迟单击不能改投其父节点。
            if (current != null && current != groups.peekFirst()) finish(Phase.CANCEL, last);
        }

        void prune(java.util.function.Predicate<Choice> remove) {
            for (var group : groups) group.removeIf(remove);
            while (!groups.isEmpty() && groups.getFirst().isEmpty()) next();
        }

        void next() {
            groups.removeFirst();
            attempted.clear();
        }

        boolean shortClick(GuiFrameSnapshot at) {
            return !crossed && !moved && at.timeNanos() - start.timeNanos() < LONG_NS;
        }

        boolean invoke(Choice choice, Phase phase, GuiFrameSnapshot input) {
            boolean entering = crossed && phase == Phase.BEGIN;
            boolean reset = entering || phase == Phase.CANCEL;
            var frame = input.action(start.origin(), choice.action, choice.gesture, phase,
                    reset ? 0 : input.x() - lastX, reset ? 0 : input.y() - lastY, choice.fields,
                    entering && continuing != null);
            boolean accepted = choice.handler.handle(frame);
            if (!accepted && (phase == Phase.BEGIN || frame.isActivation())) return false;
            lastX = input.x();
            lastY = input.y();
            return true;
        }

        boolean deliver(Gesture gesture, GuiFrameSnapshot at) {
            if (!attempted.add(gesture)) return false;
            boolean once = gesture == Gesture.SHORT || gesture == Gesture.DOUBLE || gesture == Gesture.RELEASE;
            for (var choice : groups.getFirst()) {
                if (choice.gesture != gesture) continue;
                if (!once) owner = choice;
                boolean accepted = false;
                try {
                    accepted = invoke(choice, once ? Phase.END : Phase.BEGIN, at);
                    // 持续手势已有唯一接收者，释放其他候选对上一版组件的引用。
                    if (accepted && !once) groups.clear();
                    if (accepted || ended) return true;
                } finally {
                    if (!accepted) owner = null;
                }
            }
            return false;
        }

        void finish(Phase phase, GuiFrameSnapshot input) {
            ended = true;
            groups.clear();
            var previous = owner;
            owner = null;
            if (previous != null) invoke(previous, phase, input);
        }
    }

    private static List<Object> identities(List<? extends GuiKeyTarget> path) {
        return path.stream().map(GuiKeyTarget::identity).toList();
    }

    private static int indexOfIdentity(List<Object> path, Object identity) {
        for (int i = 0; i < path.size(); i++) if (path.get(i) == identity) return i;
        return -1;
    }

    private static boolean unchanged(List<Object> previous, List<? extends GuiKeyTarget> hover) {
        if (previous.size() != hover.size()) return false;
        for (int i = 0; i < previous.size(); i++) if (previous.get(i) != hover.get(i).identity()) return false;
        return true;
    }

    private static boolean matches(Binding binding, GuiFrameSnapshot input) {
        for (var condition : binding.conditions().entrySet())
            if (input.isDown(condition.getKey()) != condition.getValue()) return false;
        return true;
    }

    void migrate(UnaryOperator<GuiKeyTarget> next) {
        for (var press : List.copyOf(held.values())) press.migrate(next, last);
        pending.values().removeIf(saved -> {
            saved.press.migrate(next, last);
            return saved.press.ended;
        });
    }

    boolean idle() { return held.isEmpty() && pending.isEmpty(); }

    void cancel(GuiFrameSnapshot cancellation) {
        var previous = List.copyOf(held.values());
        pending.clear();
        held.clear();
        last = null;
        RuntimeException error = null;
        for (var press : previous) {
            try { press.finish(Phase.CANCEL, cancellation); }
            catch (RuntimeException failure) {
                if (error == null) error = failure;
                else if (error != failure) error.addSuppressed(failure);
            }
        }
        if (error != null) throw error;
    }

    boolean input(GuiFrameSnapshot input, List<? extends GuiKeyTarget> hover, List<? extends GuiKeyTarget> focus) {
        last = input;
        for (var saved : List.copyOf(pending.values())) {
            if (input.timeNanos() - saved.release.timeNanos() >= DOUBLE_NS
                    && pending.remove(saved.press.start.triggerKey(), saved)) end(saved, false);
        }
        boolean moving = input.type() == GuiInputFrame.Type.MOVE || input.type() == GuiInputFrame.Type.DRAG;
        for (var press : List.copyOf(held.values())) {
            if (press.ended) continue;
            if (input.type() == GuiInputFrame.Type.PRESS || input.type() == GuiInputFrame.Type.RELEASE) {
                press.eligible.removeIf(action -> !matches(press.start.origin().candidates().get(action), input));
                if (press.owner != null && !matches(press.owner.binding, input)) {
                    press.finish(Phase.CANCEL, input);
                    continue;
                }
                if (press.owner == null) press.prune(choice -> !matches(choice.binding, input));
            }
            if (moving || input.type() == GuiInputFrame.Type.TICK || input.type() == GuiInputFrame.Type.RELEASE) {
                if (press.hover != null && transfer(press, hover, input)) continue;
                if (moving || input.type() == GuiInputFrame.Type.TICK) advance(press, input, true);
            }
        }
        return switch (input.type()) {
            case PRESS -> {
                if (input.origin().candidates().isEmpty()) yield false;
                var press = new Press(input, hover);
                // 焦点只给键盘补充候选，鼠标的新操作只认当前命中链。
                if (input.mouseButton() < 0 && !focus.isEmpty()) {
                    var route = new ArrayList<GuiKeyTarget>(hover);
                    for (var node : focus) {
                        if (hover.stream().noneMatch(other -> other.identity() == node.identity())) route.add(node);
                    }
                    press.collect(route);
                } else press.collect(hover);
                if (press.groups.isEmpty()) yield false;
                held.put(input.triggerKey(), press);
                advance(press, input, false);
                if (!press.ended && press.owner == null && press.groups.isEmpty()) {
                    held.remove(input.triggerKey());
                    yield false;
                }
                yield true;
            }
            case RELEASE -> {
                var press = held.remove(input.triggerKey());
                if (press == null) yield false;
                if (!press.ended) {
                    if (press.owner != null) press.finish(Phase.END, input);
                    else yield end(new Pending(press, input), true);
                }
                yield true;
            }
            case REPEAT, DRAG -> held.containsKey(input.triggerKey());
            default -> false;
        };
    }

    private boolean transfer(Press press, List<? extends GuiKeyTarget> hover, GuiFrameSnapshot input) {
        var previous = press.hover;
        if (unchanged(previous, hover)) return false;
        press.hover = identities(hover);
        if (press.owner != null) {
            var owner = press.owner;
            int index = indexOfIdentity(press.hover, owner.node.identity());
            if (index >= 0 && hover.subList(0, index).stream().noneMatch(node -> indexOfIdentity(previous, node.identity()) < 0
                    && press.eligible.stream().anyMatch(action -> press.start.origin().candidates().get(action).gesture() == owner.gesture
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

    private static void advance(Press press, GuiFrameSnapshot at, boolean update) {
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
                    var first = pending.remove(press.start.triggerKey());
                    if (first != null) {
                        if (deliverDouble(first.press, saved)) return true;
                        end(first, false);
                    }
                    pending.put(press.start.triggerKey(), saved);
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
