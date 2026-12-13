package org.blackhuhu.commandsystem.auto_register.database.test;

import net.minecraft.client.Minecraft;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.dashboard.ControlPackScreen;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;

/** 专用世界中热改同一个页面，按帧比较实际绘制的父盒、正文、后继组件和滚动条。 */
final class DashboardFlowCheck {
    private static final String SHORT = "短文本";
    private static final String LONG = "首" + "自动换行测试".repeat(12) + "1".repeat(120) + "尾";
    private static final int PADDING = 4;
    private static final int GAP = 6;
    private static final int VIEW = 36;
    private static final String PAGE = """
            <style>text { dashboard-check: on; font-size: 9px; white-space: normal; }</style>
            <template>
              <div style="width: 220px; gap: 6px; background-color: #142737; text-align: center;">
                <div id="parent" style="padding: 4px 8px; dashboard-check: on; %s">
                  %s
                </div>
                <text id="after" style="height: 18px; dashboard-check: on; background-color: #285765;" text="下方组件 %s"/>
              </div>
            </template>
            """;

    private enum Test { SHORT_TEXT, LONG_TEXT, PARENT_HEIGHT, RAW_PARENT_MAX, TEXT_HEIGHT, TEXT_MAX_HEIGHT, SHRINK, HIDDEN }
    private enum Scroll { TOP, MIDDLE, BOTTOM, RETURN }
    private final Consumer<String> log;
    private final Path file;
    private Test test;
    private Scroll scroll;
    private RenderArea initialParent, initialBody, initialAfter, fixedAfter, topThumb;
    private int ticks;

    DashboardFlowCheck(Path file, Consumer<String> log) throws IOException {
        this.file = file;
        this.log = log;
        load(Test.SHORT_TEXT);
    }

    private void load(Test next) throws IOException {
        test = next;
        scroll = Scroll.TOP;
        String parent = switch (test) {
            case PARENT_HEIGHT -> "height: 44px;";
            case RAW_PARENT_MAX -> "max-height: 44px; overflow-y: auto;";
            default -> "";
        };
        String text = switch (test) {
            case TEXT_MAX_HEIGHT, SHRINK -> "max-height: 36px;";
            case TEXT_HEIGHT -> "height: 36px;";
            case HIDDEN -> "max-height: 36px; overflow-y: hidden;";
            default -> "";
        };
        String content = test == Test.SHORT_TEXT || test == Test.SHRINK ? SHORT : LONG;
        String body = test == Test.RAW_PARENT_MAX ? content :
                "<text id=\"body\" style=\"" + text + "\" text=\"" + content + "\"/>";
        Files.writeString(file, PAGE.formatted(parent, body, next.name()));
        ticks = 0;
    }

    boolean tick(Minecraft game) throws IOException {
        check(game.screen instanceof ControlPackScreen, "选择界面提前关闭");
        var frame = new DashboardGameCheck.TextProbe(game);
        game.screen.render(frame, 0, 0, 0);
        String visible = String.join("", frame.lines);
        if (++ticks > 120) throw new AssertionError(test + "/" + scroll + " timeout " + visible + frame.verticalBars);
        if (!visible.contains(test.name())) return false;
        var parent = frame.boxes.get("parent");
        var body = frame.boxes.get(test == Test.RAW_PARENT_MAX ? null : "body");
        var after = frame.boxes.get("after");
        check(parent != null && body != null && after != null, test + " 缺少绘制区域 " + frame.boxes);
        check(after.y() == parent.y() + parent.h() + GAP, test + " 下方组件位置错误 " + frame.boxes);
        int line = game.font.lineHeight;
        switch (test) {
            case SHORT_TEXT -> {
                check(Math.abs(frame.centers.getFirst() - (body.x() + body.w() / 2f)) <= 1.5f,
                        "热插入分支的首帧没有继承居中样式");
                log.accept("FLOW_ALIGN inserted=true center=" + frame.centers.getFirst());
                initialParent = parent;
                initialBody = body;
                initialAfter = after;
                check(body.h() == line && parent.h() == line + 2 * PADDING && frame.verticalBars.isEmpty(),
                        "短文本初始排布错误");
                load(Test.LONG_TEXT);
            }
            case LONG_TEXT -> {
                int lines = frame.lines.size() - 1;
                int delta = body.h() - initialBody.h();
                int movement = after.y() - initialAfter.y();
                int relative = movement - (parent.y() - initialParent.y());
                log.accept("FLOW_WRAP lines=" + lines + " textH=" + initialBody.h() + "->" + body.h()
                        + " parentH=" + initialParent.h() + "->" + parent.h()
                        + " siblingY=" + initialAfter.y() + "->" + after.y() + " relativeShift=" + relative);
                check(visible.contains(LONG) && frame.clipped.isEmpty() && frame.verticalBars.isEmpty(), "正文有截断");
                check(lines > 4 && body.h() == line * lines && parent.h() == body.h() + 2 * PADDING
                        && delta == parent.h() - initialParent.h() && movement > 0 && relative == delta, "撑高或跟随失败");
                load(Test.PARENT_HEIGHT);
            }
            case PARENT_HEIGHT, RAW_PARENT_MAX, TEXT_HEIGHT, TEXT_MAX_HEIGHT -> {
                check(parent.h() == VIEW + 2 * PADDING, test + " 限高未生效 " + frame.boxes);
                check(frame.verticalBars.size() == 2, test + " 未绘制轨道与滑块 " + frame.verticalBars + " " + visible);
                var track = frame.verticalBars.getFirst();
                var thumb = frame.verticalBars.getLast();
                check(track.h() == VIEW && track.y() == parent.y() + PADDING && track.x() == thumb.x()
                        && thumb.h() < track.h() && thumb.y() >= track.y()
                        && thumb.y() + thumb.h() <= track.y() + track.h(), test + " 滚动条几何错误");
                if (scroll != Scroll.TOP) check(fixedAfter.equals(after), "滚动改变了下方组件位置");
                double x = parent.x() + parent.w() / 2.0, y = parent.y() + parent.h() / 2.0;
                switch (scroll) {
                    case TOP -> {
                        check(visible.contains("首") && !visible.contains("尾") && thumb.y() == track.y(), "初始可见内容错误");
                        fixedAfter = after;
                        topThumb = thumb;
                        check(game.screen.mouseScrolled(x, y, 0, -1), "滚轮事件未被消费");
                        scroll = Scroll.MIDDLE;
                    }
                    case MIDDLE -> {
                        if (thumb.y() == topThumb.y()) return false;
                        check(thumb.y() > topThumb.y() && !visible.contains("首"), "正文或滑块未跟随滚轮");
                        check(game.screen.mouseScrolled(x, y, 0, -100), "无法向下滚动");
                        scroll = Scroll.BOTTOM;
                    }
                    case BOTTOM -> {
                        if (!visible.contains("尾") || thumb.y() + thumb.h() != track.y() + track.h()) return false;
                        check(!visible.contains("首") && frame.clipped.isEmpty(), "末行不可见或未完整绘制");
                        log.accept("FLOW_SCROLL " + test + " trackH=" + track.h() + " thumbH=" + thumb.h()
                                + " thumbY=" + topThumb.y() + "->" + thumb.y() + " lastLine=true siblingFixed=true");
                        // 在末尾直接缩短正文，验证不需要先手动复位。
                        if (test == Test.TEXT_MAX_HEIGHT) {
                            load(Test.SHRINK);
                            return false;
                        }
                        check(game.screen.mouseScrolled(x, y, 0, 100), "无法返回首行");
                        scroll = Scroll.RETURN;
                    }
                    case RETURN -> {
                        if (!visible.contains("首") || !thumb.equals(topThumb)) return false;
                        load(switch (test) {
                            case PARENT_HEIGHT -> Test.RAW_PARENT_MAX;
                            case RAW_PARENT_MAX -> Test.TEXT_HEIGHT;
                            case TEXT_HEIGHT -> Test.TEXT_MAX_HEIGHT;
                            default -> throw new AssertionError(test);
                        });
                    }
                }
            }
            case HIDDEN -> {
                check(frame.verticalBars.isEmpty() && !game.screen.mouseScrolled(parent.x() + 12, parent.y() + 12, 0, -1),
                        "显式 hidden 仍有滚动条或消费了滚轮");
                log.accept("FLOW_HIDDEN scrollbar=false wheel=false");
                return true;
            }
            case SHRINK -> {
                check(frame.verticalBars.isEmpty() && parent.equals(initialParent) && after.equals(initialAfter)
                        && visible.contains(SHORT) && frame.clipped.isEmpty(), "缩短正文后未恢复初始排布");
                log.accept("FLOW_RESTORE fromBottom=true shortText=true scrollbarGone=true siblingReset=true");
                load(Test.HIDDEN);
            }
        }
        return false;
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
