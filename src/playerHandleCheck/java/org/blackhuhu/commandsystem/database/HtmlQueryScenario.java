package org.blackhuhu.commandsystem.database;

import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.HtmlRef;
import org.blackhuhu.commandsystem.gui_vm.GuiRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.html.HtmlRegistryImpl;
import org.blackhuhu.commandsystem.util.data_object.DataObject;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** 通过另一份普通 HTML 验证 onload。只有页面内的 Lua 调用注册句柄，检查方只观察已发布的视图。 */
final class HtmlQueryScenario {
    private static final Path DIR = Path.of("config/command_system/shared");
    private static final String PAGE = """
            <lua>
              runs = 0
              function query(data)
                runs = runs + 1
                local profile = db.remote("test:profile/root", "read", {viewOnly=true})
                assert(profile.errorCode == nil, profile.errorCode)
                local path = profile.value == nil and "guest.json" or "member.json"
                local file = db.read("command_system", "read", {request="shared/" .. path})
                assert(file.errorCode == nil, file.errorCode)
                assert(db.remote("command_system", "read", {request="shared/guest.json"}).errorCode == "FORBIDDEN")
                assert(db.read("", "read").errorCode == "INVALID_ARGUMENT")
                if profile.value ~= nil then
                  local echo = db.remote("test:profile/root", "echo", nil, {word = data.word})
                  assert(echo.word == data.word)
                end
                return { label = data.word .. "/" .. file.value .. "/" .. tostring(runs) }
              end
            </lua>
            <template onload:="return query(data)">
              <text text="{{label}}"/>
            </template>
            """;

    private final GuiVM gui;
    private final HtmlRef page;
    private final long started = System.nanoTime();
    private int step;
    private int stable;
    private long node;

    HtmlQueryScenario() throws IOException {
        Files.createDirectories(DIR);
        Files.writeString(DIR.resolve("query.html"), PAGE);
        change("guest", "anonymous");
        change("member", "account");
        var options = new DataObject(Map.of("path", "shared/query.html", "data", new DataObject(Map.of("word", "ok"))));
        gui = GuiRegistryImpl.getInstance().create(List.of("html"), new DataObject(Map.of("html", options)));
        page = HtmlRegistryImpl.getInstance().getRef(gui).orElseThrow();
    }

    private static void change(String file, String value) throws IOException {
        Files.writeString(DIR.resolve(file + ".json"), "{\"value\":\"" + value + "\"}");
    }

    private String update() {
        if (GuiRegistryImpl.Lifecycle.retain(gui, false, 320, 240) != gui
                || HtmlRegistryImpl.getInstance().getRef(gui).orElseThrow() != page)
            throw new AssertionError("建号重建了原页面");
        if (page.getLastError().isPresent()) throw new AssertionError("onload " + step, page.getLastError().get());
        if (System.nanoTime() - started > TimeUnit.SECONDS.toNanos(25)) throw new AssertionError("onload 超时 " + step);
        if (page.getView().isEmpty()) return "";
        var row = page.getView().get().getRoots().getFirst();
        if (node == 0) node = row.getInstanceId();
        if (node != row.getInstanceId()) throw new AssertionError("刷新时重建未变模板");
        return row.get("text", String.class).orElseThrow();
    }

    boolean guest() throws IOException {
        var text = update();
        if (text.isEmpty()) return false;
        if (step == 0) {
            if (!text.equals("ok/anonymous/1")) throw new AssertionError("首次加载次数或结果错误 " + text);
            if (++stable < 8) return false;
            change("guest", "edited");
            step++;
            return false;
        }
        if (text.equals("ok/anonymous/1")) return false;
        if (!text.equals("ok/edited/2")) throw new AssertionError("本端桥刷新错误 " + text);
        stable = 0;
        step = 2;
        return true;
    }

    boolean member() throws Exception {
        var text = update();
        if (step == 2) {
            if (text.equals("ok/edited/2")) return false;
            if (!text.equals("ok/account/3")) throw new AssertionError("首次建号未精确重跑 onload " + text);
            change("guest", "expired");
            step++;
        }
        if (step == 3) {
            if (!text.equals("ok/account/3")) throw new AssertionError("旧分支仍触发查询 " + text);
            if (++stable < 12) return false;
            change("member", "updated");
            step++;
            return false;
        }
        if (text.equals("ok/account/3")) return false;
        if (!text.equals("ok/updated/4")) throw new AssertionError("新分支未按需更新 " + text);
        ((AutoCloseable) gui).close();
        if (!page.isClosed()) throw new AssertionError("页面未关闭");
        return true;
    }
}
