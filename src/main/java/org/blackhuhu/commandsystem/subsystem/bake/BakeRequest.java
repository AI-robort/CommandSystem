package org.blackhuhu.commandsystem.subsystem.bake;

import com.google.gson.JsonObject;
import org.blackhuhu.commandsystem.api.database.cache.BakeBackend;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** 指令仅携带逻辑引用。内部单次提交的凭据不在文件描述或缓存中保存。 */
record BakeRequest(String request, String version) {
    static final BakeRequest RESOURCES = new BakeRequest("@resources", null);
    static final BakeRequest DIRECT = new BakeRequest("@submit", null);

    BakeRequest {
        if (request.equals("*") || request.startsWith("/") || request.indexOf('\\') >= 0 || request.contains(":/")
                || request.indexOf('\0') >= 0 || !request.equals(request.strip()))
            throw new IllegalArgumentException("需要本端逻辑文件引用");
        for (var part : request.split("/", -1)) {
            if (part.isBlank() || part.equals(".") || part.equals(".."))
                throw new IllegalArgumentException("烘焙引用越界");
        }
    }

    /** 先校验整批。版本和一次性提交凭据只属于单个文件。 */
    static List<BakeRequest> targets(DataObject file) {
        var raw = value(file.get("request").orElseThrow());
        if (!(raw instanceof List<?> items)) return List.of(read(file, false));
        if (items.isEmpty() || file.values().size() != 1) throw new IllegalArgumentException("需要非空的烘焙入口列表");
        var requests = new LinkedHashSet<BakeRequest>();
        for (var item : items) requests.add(new BakeRequest(text(item, "request"), null));
        return List.copyOf(requests);
    }

    static BakeRequest read(DataObject file, boolean internal) {
        var keys = file.values().keySet();
        if (!Set.of("request", "version").containsAll(keys) && !(internal
                && Set.of("request", "version", "ticket").containsAll(keys)))
            throw new IllegalArgumentException("未知烘焙参数");
        return new BakeRequest(text(file, "request"), keys.contains("version") ? text(file, "version") : null);
    }

    static String text(DataObject object, String key) {
        return text(object.get(key).orElseThrow(), key);
    }

    private static Object value(Object item) {
        if (!(item instanceof ValueContainer field)) return item;
        return field.current().isNull() ? null : field.toJava(Object.class);
    }

    private static String text(Object item, String key) {
        if (value(item) instanceof String text && !text.isBlank()) return text;
        throw new IllegalArgumentException("需要非空字段 " + key);
    }

    String command(UUID ticket) {
        var file = new JsonObject();
        file.addProperty("request", request);
        if (version != null) file.addProperty("version", version);
        file.addProperty("ticket", ticket.toString());
        return BakeBackend.KEY + " " + file;
    }
}
