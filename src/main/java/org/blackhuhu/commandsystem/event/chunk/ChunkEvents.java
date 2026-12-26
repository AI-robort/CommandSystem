package org.blackhuhu.commandsystem.event.chunk;

import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.database.chunk.TerrainWorld;

@EventBusSubscriber(modid = Commandsystem.MODID)
public final class ChunkEvents {
    private ChunkEvents() {}

    @SubscribeEvent
    private static void open(LevelEvent.Load event) {
        if (event.getLevel() instanceof Level level) TerrainWorld.open(level);
    }

    @SubscribeEvent
    private static void close(LevelEvent.Unload event) {
        if (event.getLevel() instanceof Level level) TerrainWorld.close(level);
    }

    @SubscribeEvent
    private static void load(ChunkEvent.Load event) {
        if (event.getChunk() instanceof LevelChunk chunk) TerrainWorld.load(chunk);
    }

    @SubscribeEvent
    private static void unload(ChunkEvent.Unload event) {
        if (event.getChunk() instanceof LevelChunk chunk) TerrainWorld.unload(chunk);
    }

    @SubscribeEvent
    private static void tick(LevelTickEvent.Pre event) {
        TerrainWorld.tick(event.getLevel());
    }
}
