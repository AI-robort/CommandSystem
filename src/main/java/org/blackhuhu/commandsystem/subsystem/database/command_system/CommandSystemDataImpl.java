package org.blackhuhu.commandsystem.subsystem.database.command_system;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemData;
import org.blackhuhu.commandsystem.api.database.file_web.FileWeb;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.PackSelection;
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** 同端装配一次，业务请求始终使用本次授权的数据库访问入口。 */
@Version("1.0.0")
@RegisterDatabase(key = CommandSystemData.KEY, side = Side.COMMON)
public final class CommandSystemDataImpl implements CommandSystemData {
    private final CommandSystemDataImpl owner;
    private final CommandSystemRuntime runtime;
    private final DatabaseRegistry database;
    private final UUID player;
    private final BooleanSupplier valid;
    private final Supplier<PackSelection> selection;

    public CommandSystemDataImpl() { this(null, null, null, null, () -> false, null); }

    private CommandSystemDataImpl(CommandSystemDataImpl owner, CommandSystemRuntime runtime,
                                  DatabaseRegistry database, UUID player, BooleanSupplier valid,
                                  Supplier<PackSelection> selection) {
        this.owner = owner;
        this.runtime = runtime;
        this.database = database;
        this.player = player;
        this.valid = valid;
        this.selection = selection;
    }

    public CommandSystemDataImpl scoped(CommandSystemDataImpl prior, CommandSystemRuntime runtime,
                                         DatabaseRegistry database, UUID player, BooleanSupplier valid,
                                         Supplier<PackSelection> selection) {
        if (runtime == null) throw new IllegalStateException("尚未装配通用数据读取");
        if (prior != null && prior.owner == this) return prior;
        return new CommandSystemDataImpl(this, runtime, database, player, valid, selection);
    }

    private void check() {
        if (runtime == null || !runtime.active()) throw new IllegalStateException("通用数据读取未绑定或已关闭");
        if (!valid.getAsBoolean()) throw new SecurityException("数据库绑定已失效");
    }

    @Override @DataGetter(key = READ, side = Side.SERVER)
    public CompletionStage<DataObject> read(DataObject args, DirtyMarkTransfer dirty) {
        try {
            check();
            return runtime.reads.read(database, player, valid, args, dirty);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    @DataGetter(key = READ, side = Side.CLIENT)
    public CompletionStage<DataObject> readLocal(DataObject args, DirtyMarkTransfer dirty) {
        return read(args, dirty);
    }

    @DataGetter(key = PREPARE, side = Side.CLIENT)
    public CompletionStage<DataObject> prepare(DataObject args) {
        check();
        return runtime.prepare(args, selection);
    }

    private FileWeb files() {
        check();
        return database.get(FileWeb.KEY, FileWeb.class).orElseThrow();
    }

    @Override public byte[] readBytes(String path) throws IOException {
        byte[] bytes = files().readBytes(path);
        check();
        return bytes;
    }

    @Override public String readText(String path) throws IOException {
        String text = files().readText(path);
        check();
        return text;
    }

    @Override public void init(DataObject data) {}
    @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) { return Optional.empty(); }
    @Override public boolean release(String key) { return false; }
    @Override public void saveOnRelease() {}
}
