package org.blackhuhu.commandsystem.backend;

import net.minecraft.client.Minecraft;
import org.blackhuhu.commandsystem.api.backend.CommandFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation.RegisterBackend;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation.RegisterCommand;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity.PlayerIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

@Version("1") @RegisterBackend(key = "test:client", side = Side.CLIENT)
public final class BackendClientMethods extends BackendProbe {
    @RegisterCommand(template = "probe local", side = Side.CLIENT)
    CompletionStage<DataObject> local(CommandFrame frame, DataObject args) {
        return frame.call("probe inspect 2");
    }

    @RegisterCommand(template = "probe focus <slot:long>", side = Side.SERVER)
    CompletionStage<DataObject> focus(CommandFrame frame, DataObject args) {
        return frame.call("probe here").thenApply(reply ->
                reply.withLocal("slot", args.get("slot").orElseThrow().toJava(Long.class)));
    }

    @RegisterCommand(template = "probe here", side = Side.CLIENT)
    CompletionStage<DataObject> here(CommandFrame frame, DataObject args) {
        var game = Minecraft.getInstance();
        var player = (PlayerIdentity) frame.getIdentity();
        if (!ready || !game.isSameThread() || !game.player.getUUID().equals(player.playerUuid()))
            throw new AssertionError("客户端初始化、线程或身份错误");
        return CompletableFuture.completedFuture(args.withLocal("player", player.playerUuid().toString()));
    }
}
