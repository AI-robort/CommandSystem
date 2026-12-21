package org.blackhuhu.commandsystem.database;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity.PlayerIdentity;
import org.blackhuhu.commandsystem.database.cache.BakeFileReader;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/** 只在游戏自检源集中附带资源。两端使用同一包身份，各有独立的清单。 */
final class ControlPackGameCheck {
    static final String PACK = "test:probe#b386a17e-08a6-4586-b9f4-fb1b04bdf52e";

    private static DataObject request(String key) {
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("key", key));
    }

    private static DataObject select() {
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("controlPackKey", PACK));
    }

    private static String text(DataObject answer, String key) {
        return answer.get(key).orElseThrow(() -> new AssertionError("missing " + key + " in "
                + answer.values().keySet() + " error=" + answer.get("errorCode").map(v -> v.toJava(String.class))))
                .toJava(String.class);
    }

    private static void check(DataObject answer, String path, String expected) {
        if (!text(answer, "path").equals("resource:commandsystem:control_pack/probe/" + path))
            throw new AssertionError("wrong pack path " + text(answer, "path"));
        var content = answer.get("data").orElseThrow().toJava(DataObject.class);
        if (!expected.equals(text(content, "source"))) throw new AssertionError("wrong resource for " + path);
    }

    static CompletableFuture<Void> client(int login) {
        var client = ClientManager.getInstance();
        var manage = client.call("control_pack", null);
        var chosen = login == 1 ? manage.get("select", select()) : manage.get("current", null);
        return chosen.thenCompose(result -> {
            if (!PACK.equals(text(result, "controlPackKey"))) throw new AssertionError("wrong selection");
            return client.call("control_pack", request(":gui")).get("read", null);
        }).thenCompose(result -> {
            check(result, "ui/title.json", "client-resource");
            return client.call("control_pack", request("help")).get("read", null);
        }).thenCompose(result -> {
            check(result, "fallback.json", "server-client-resource");
            return client.remote().getHandle("control_pack", request("tech_pack")).get("read", null);
        }).thenCompose(result -> {
            check(result, "tech.json", "server-resource");
            return ClientManager.current().worker().flush();
        }).thenRunAsync(ControlPackGameCheck::verifyClientBake).toCompletableFuture();
    }

    static CompletableFuture<Void> server(PlayerIdentity identity) {
        var server = ServerAccountManager.getInstance();
        return server.call(identity, "control_pack", null).get("select", select()).thenCompose(result -> {
            if (!PACK.equals(text(result, "controlPackKey"))) throw new AssertionError("wrong selection");
            return server.call(identity, "control_pack", request("tech_pack")).get("read", null);
        }).thenAccept(result -> check(result, "tech.json", "server-resource")).toCompletableFuture();
    }

    private static void verifyClientBake() {
        var directory = Path.of("config/command_system/cache/client/remote");
        try (var files = Files.list(directory)) {
            var sources = new HashSet<String>();
            for (var file : files.filter(path -> path.toString().endsWith(".csb")).toList()) {
                var snapshot = new BakeFileReader().read(file);
                sources.add(text(snapshot.get("data").orElseThrow().toJava(DataObject.class), "source"));
            }
            if (!sources.contains("server-client-resource") || !sources.contains("server-resource"))
                throw new AssertionError("missing client baked pack " + sources);
            System.out.println("ControlPackGameCheck read back client snapshots " + sources);
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }
}
