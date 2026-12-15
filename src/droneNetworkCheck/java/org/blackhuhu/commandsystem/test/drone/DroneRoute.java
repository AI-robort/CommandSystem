package org.blackhuhu.commandsystem.test.drone;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/** 两台客户端只共用固定测试路线。实体 UUID、方块和坐标变化均须从真实连接收到。 */
enum DroneRoute {
    EAST("DroneEast", "frontier", 1, Blocks.GOLD_BLOCK, Blocks.EMERALD_BLOCK),
    WEST("DroneWest", "skyline", -1, Blocks.DIAMOND_BLOCK, Blocks.LAPIS_BLOCK);

    final String player, pack;
    final int sign;
    final Block initial, changed;

    DroneRoute(String player, String pack, int sign, Block initial, Block changed) {
        this.player = player;
        this.pack = "resource:commandsystem:" + pack;
        this.sign = sign;
        this.initial = initial;
        this.changed = changed;
    }

    DroneRoute other() { return this == EAST ? WEST : EAST; }
    ChunkPos center(int site) { return new ChunkPos(sign * (40 + 12 * site), 0); }
    BlockPos marker(int site) { return new BlockPos(center(site).getMiddleBlockX(), -60, 1); }
    double x(int site, int offset) { return marker(site).getX() + 0.5 + sign * offset; }
    Vec3 camera(int site, int offset) { return new Vec3(x(site, offset), -36, 12.5); }
    String name(int site) { return "DroneProbe-" + name() + "-" + site; }
    boolean foreign(int chunkX) { return sign * chunkX < -30; }
}
