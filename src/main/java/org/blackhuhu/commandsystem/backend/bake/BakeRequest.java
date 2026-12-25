package org.blackhuhu.commandsystem.backend.bake;

import com.google.gson.JsonObject;
import org.blackhuhu.commandsystem.api.database.cache.BakeBackend;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;

import java.util.Set;
import java.util.UUID;

/** 指令仅携带逻辑引用。内部单次提交的凭据不在文件描述或缓存中保存。 */
record BakeRequest(String request, String version) {
    static final BakeRequest ALL = new BakeRequest("*", null);
    static final BakeRequest DIRECT = new BakeRequest("@submit", null);

    static BakeRequest read(DataObject file, boolean internal) {
        var keys = file.values().keySet();
        if (!Set.of("request", "version").containsAll(keys) && !(internal
                && Set.of("request", "version", "ticket").containsAll(keys)))
            throw new IllegalArgumentException("未知烘焙参数");
        String request = text(file, "request");
        if (request.startsWith("/") || request.indexOf('\\') >= 0 || request.contains(":/")
                || request.indexOf('\0') >= 0 || !request.equals(request.strip()))
            throw new IllegalArgumentException("需要本端逻辑文件引用");
        for (var part : request.split("/", -1)) {
            if (part.isBlank() || part.equals(".") || part.equals(".."))
                throw new IllegalArgumentException("烘焙引用越界");
        }
        return new BakeRequest(request, keys.contains("version") ? text(file, "version") : null);
    }

    static String text(DataObject object, String key) {
        var raw = object.get(key).filter(field -> !field.current().isNull()).orElseThrow().toJava(Object.class);
        if (raw instanceof String text && !text.isBlank()) return text;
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
