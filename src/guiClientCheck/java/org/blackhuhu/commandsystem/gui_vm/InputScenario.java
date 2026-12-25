package org.blackhuhu.commandsystem.gui_vm;

import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.gui_vm.MailFrame;
import org.blackhuhu.commandsystem.api.gui_vm.OperationFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.GuiRegistry;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderLayer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.util.data_object.DataObject;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.blackhuhu.commandsystem.gui_vm.GuiProbe.check;

/** 两层真实 GuiVM，从物理键走注册手势桥。测试端只记录收到的操作帧。 */
final class InputScenario {
    private static final String LEFT = "key.mouse.left";
    private static final String FILE = "input-test/operations.json";
    private static final String TABLE = """
            {"bindings":[
              {"trigger":"A","type":"press","gesture":"hold"},
              {"trigger":"Q","type":"release","gesture":"release"},
              {"trigger":"L","type":"long","gesture":"long"},
              {"trigger":"F","down":["Ctrl"],"gesture":"search"},
              {"trigger":"U","type":"double","gesture":"double"},
              {"trigger":"U","gesture":"single"},
              {"trigger":"MouseLeft","type":"drag","gesture":"drag"},
              {"trigger":"Wheel","type":"scroll","gesture":"scroll"}
            ]}
            """;
    private static final Path PATH = Path.of("config/command_system").resolve(FILE);
    private final List<OperationFrame> events = new ArrayList<>();
    private final GuiVM gui;
    private final GuiInput input;
    private final DataHandle observer;
    private java.util.concurrent.CompletableFuture<?> observed;
    private int step;

    public static final class Bottom implements RenderLayer.Factory {
        @Override public RenderLayer create(GuiVM vm, org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject data) {
            return new Layer(null);
        }
    }

    public static final class Top implements RenderLayer.Factory {
        @Override public RenderLayer create(GuiVM vm, org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject data) {
            return new Layer(data.get("inputProbe").orElseThrow().toJava(InputScenario.class));
        }
    }

    private record Layer(InputScenario probe) implements RenderLayer {
        @Override public void receiveMail(MailFrame mail) {}
        @Override public void render(RenderFrame frame) {}
        @Override public void operate(OperationFrame operation) {
            check(probe != null, "操作穿透到下层");
            var data = operation.getData();
            check(operation.getKey().equals(data.get("gesture").orElseThrow().toJava(String.class)), "手势桥结果丢失");
            probe.events.add(operation);
        }
    }

    InputScenario(GuiRegistry registry) throws IOException {
        Files.createDirectories(PATH.getParent());
        Files.writeString(PATH, TABLE);
        registry.registerFactory("input.lower", 10, Bottom.class);
        registry.registerFactory("input.upper", 20, Top.class);
        gui = registry.create(List.of("input.upper", "input.lower"), new DataObject(Map.of(
                "gestures", new DataObject(Map.of("path", FILE)), "inputProbe", this)));
        input = GuiInput.of(gui);
        observer = ClientManager.getInstance().call("commandsystem:gestures", new DataObject(Map.of("path", FILE)));
    }

    private void tap(String key) {
        input.down(key, -1, 10, 10, Set.of());
        input.up(key, 10, 10);
    }

    private long id(int index) {
        return events.get(index).getData().get("operationId").orElseThrow().toJava(Long.class);
    }

    private List<String> received() {
        return events.stream().map(frame -> frame.getKey() + "/" +
                frame.getData().get("phase").orElseThrow().toJava(String.class)).toList();
    }

    private boolean expect(String... expected) {
        if (events.size() < expected.length) return false;
        check(received().equals(List.of(expected)), "操作次序或次数错误 " + step + " " + received());
        return true;
    }

    boolean done() { return step == 11; }
    String status() { return "Input step " + step + " " + received(); }

    void draw(RenderFrame frame) throws Exception {
        gui.render(frame);
        switch (step) {
            case 0 -> {
                input.down("key.keyboard.a", -1, 12, 13, Set.of());
                input.down("key.keyboard.a", -1, 12, 13, Set.of());
                input.up("key.keyboard.a", 12, 13);
                input.down("key.keyboard.f", -1, 12, 13, Set.of("Ctrl"));
                input.up("key.keyboard.f", 12, 13);
                tap("Q");
                input.wheel(20, 15, 0, -2, Set.of());
            }
            case 1 -> {
                if (!expect("hold/BEGIN", "hold/END", "search/END", "release/END", "scroll/END")) return;
                check(id(0) == id(1) && id(1) != id(2) && events.get(4).getData().get("scrollY")
                        .orElseThrow().toJava(Double.class) == -2.0, "操作编号或滚轮值丢失");
                events.clear();
                tap("U");
                tap("U");
                input.down(LEFT, 0, 10, 11, Set.of());
                input.drag(0, 16, 11);
                input.drag(0, 24, 14);
                input.up(LEFT, 25, 14);
            }
            case 2 -> {
                if (!expect("double/END", "drag/BEGIN", "drag/UPDATE", "drag/END")) return;
                var update = events.get(2).getData();
                check(id(1) == id(2) && id(2) == id(3) && update.get("deltaX").orElseThrow().toJava(Integer.class) == 8
                        && update.get("startY").orElseThrow().toJava(Integer.class) == 11, "拖动起点或位移错误");
                events.clear();
                input.down("L", -1, 10, 10, Set.of());
            }
            case 3 -> {
                if (!expect("long/BEGIN")) return;
                input.up("L", 10, 10);
                check(expect("long/BEGIN", "long/END") && id(0) == id(1), "长按没有正常结束");
                events.clear();
                input.down("A", -1, 10, 10, Set.of());
            }
            case 4 -> {
                if (!expect("hold/BEGIN")) return;
                input.cancel();
                input.cancel();
                check(!input.up("A", 10, 10) && expect("hold/BEGIN", "hold/CANCEL"), "取消后松开仍然生效");
                events.clear();
                input.down("A", -1, 10, 10, Set.of());
            }
            case 5 -> {
                if (!expect("hold/BEGIN")) return;
                Files.writeString(PATH, TABLE.replace("hold", "rebound"));
            }
            case 6 -> {
                if (!expect("hold/BEGIN", "hold/CANCEL")) return;
                input.up("A", 10, 10);
                events.clear();
                tap("A");
                tap("U");
            }
            case 7 -> {
                if (!expect("rebound/BEGIN", "rebound/END", "single/END")) return;
                events.clear();
                observed = observer.get("resolve", new DataObject(Map.of("keys", "U"))).toCompletableFuture();
            }
            case 8 -> {
                if (!observed.isDone()) return;
                observed.join();
                tap("U");
                Files.writeString(PATH, "{\"U\":\"plain\"}");
            }
            case 9 -> {
                if (!observer.getBridges().get("resolve").getDirtyMark().getAsBoolean()) return;
                tap("U");
            }
            case 10 -> {
                if (!expect("plain/END")) return;
                ((AutoCloseable) gui).close();
            }
            default -> throw new AssertionError(step);
        }
        step++;
    }
}
