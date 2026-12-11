package org.blackhuhu.commandsystem.subsystem.database.file_web;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.file_web.FileWeb;
import org.blackhuhu.commandsystem.api.database.file_web.WebNode;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Optional;

/** 账号只持有轻量入口。节点、后缀工厂、持有计数和监听均归本端运行时所有。 */
@Version("1.0.0")
@RegisterDatabase(key = FileWeb.KEY, side = Side.COMMON)
public final class FileWebImpl implements FileWeb {
    private volatile FileWebRuntime web;

    public synchronized void bind(FileWebRuntime runtime) {
        if (runtime == null) throw new IllegalStateException("数据库尚未装配文件网");
        if (web != null && web != runtime) throw new IllegalStateException("文件网不能跨运行时使用");
        web = runtime;
    }

    @Override public Optional<WebNode<?>> getNode(String path) { return web.find(path); }

    @Override
    public WebNode<?> retainRoot(String path) throws IOException {
        return web.retain(path, null);
    }

    @Override
    @SuppressWarnings("unchecked") // retain 在增加持有次数前核对工厂声明的完整类型。
    public <T> WebNode<T> retainRoot(String path, Class<T> type) throws IOException {
        return (WebNode<T>) web.retain(path, Objects.requireNonNull(type));
    }

    @Override public void releaseRoot(WebNode<?> root) { web.release(root); }
    @Override public int collect() { return web.collect(); }

    @Override
    public String readText(String path) throws IOException {
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(readBytes(path))).toString();
    }

    @Override public byte[] readBytes(String path) throws IOException { return web.read(path); }

    // 工厂由运行时按后缀管理。账号入口没有下属模块和需要单独存盘的数据。
    @Override public void init(DataObject data) {}
    @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) { return Optional.empty(); }
    @Override public boolean release(String key) { return false; }
    @Override public void saveOnRelease() {}
}
