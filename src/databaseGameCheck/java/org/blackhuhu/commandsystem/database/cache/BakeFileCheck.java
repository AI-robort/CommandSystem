package org.blackhuhu.commandsystem.database.cache;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/** 在游戏进程正常退出后独立读盘，不能命中游戏内的内存缓存。 */
public final class BakeFileCheck {
    public static void main(String[] args) throws IOException {
        var root = Path.of(args[0], "config", "command_system", "cache");
        var client = root.resolve("client");
        if ("client".equals(args[1])) {
            check(new BakeQueue.Key("system", "test:warmup", "slow").path(client), 5);
            var sources = new java.util.HashSet<String>();
            try (var paths = Files.list(client.resolve("remote"))) {
                var snapshots = paths.filter(p -> p.toString().endsWith(".csb")).toList();
                if (snapshots.size() != 2) throw new AssertionError("重复登录后快照数量应为两份 " + snapshots);
                for (var path : snapshots) {
                    var snapshot = new BakeFileReader().read(path);
                    var data = snapshot.get("data").orElseThrow().toJava(
                            org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject.class);
                    sources.add(data.get("source").orElseThrow().toJava(String.class));
                }
            }
            if (!sources.contains("server-resource") || !sources.contains("server-client-resource"))
                throw new AssertionError("退出游戏后服务端快照不完整 " + sources);
            System.out.println("BakeFileCheck verified remote control packs after client exit " + sources);
        } else if (Files.exists(client)) {
            throw new AssertionError("独立服务端创建了客户端缓存目录 " + client);
        }

        var server = root.resolve("server");
        try (var scopes = Files.list(server)) {
            var files = scopes.filter(Files::isDirectory)
                    .map(path -> new BakeQueue.Key(path.getFileName().toString(), "test:server_bake", "result").path(server))
                    .filter(Files::isRegularFile).toList();
            if (files.size() != 1) throw new AssertionError("服务端应只有一份测试成品 " + files);
            var file = files.getFirst();
            UUID.fromString(file.getParent().getFileName().toString());
            check(file, 7);
        }
    }

    private static void check(Path file, long expected) throws IOException {
        long number = new BakeFileReader().read(file).get("number").orElseThrow().toJava(Long.class);
        if (number != expected) throw new AssertionError(file + " 读回值错误 " + number);
        System.out.println("BakeFileCheck passed " + file + " number=" + number);
    }
}
