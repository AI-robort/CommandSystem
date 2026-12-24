package org.blackhuhu.commandsystem.dashboard;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebImport;
import org.blackhuhu.commandsystem.database.ClientManager;

import java.util.Map;
import java.util.function.BooleanSupplier;

/** 每个界面只保留一个 get_build 句柄。读取和监听均由它的 read 桥负责。 */
final class GuiFileText {
    private DataHandle handle;
    private BooleanSupplier dirty;
    private boolean loading;
    private long retryAt;
    private String text;

    String current() {
        if (!loading && (handle == null || dirty.getAsBoolean()) && Util.getMillis() >= retryAt) refresh();
        return text == null ? "" : text;
    }

    private void refresh() {
        if (handle == null) {
            var request = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("key", "gui_file"));
            handle = ClientManager.getInstance().call("get_build", request);
            var read = handle.getBridges().get("read");
            if (read == null) {
                retry();
                return;
            }
            dirty = read.getDirtyMark();
        }

        loading = true;
        handle.get("read", null).thenApply(GuiFileText::rootData).whenCompleteAsync((data, failure) -> {
            loading = false;
            if (failure != null || data == null) {
                retry();
            } else if (!dirty.getAsBoolean()) {
                // 已成功读取的 JSON 即使缺少 test 也保留订阅，等文件再次变化才重读。
                Object next = data.get("test").map(value -> value.toJava(Object.class)).orElse(null);
                if (next instanceof String value) text = value;
                else if (text == null) text = I18n.get("screen.commandsystem.gui_file.invalid");
            }
        }, Minecraft.getInstance());
    }

    private static DataObject rootData(DataObject reply) {
        if (reply.get("errorCode").isPresent()) return null;
        var root = reply.get(FileWebHandle.ROOT).orElseThrow().toJava(FileWebImport.class);
        return root.data();
    }

    private void retry() {
        // 编辑器可能短暂写出空文件或无效 JSON。保留上一次有效文字，限频后重新申请。
        handle = null;
        dirty = null;
        retryAt = Util.getMillis() + 500;
        if (text == null) text = I18n.get("screen.commandsystem.gui_file.invalid");
    }
}
