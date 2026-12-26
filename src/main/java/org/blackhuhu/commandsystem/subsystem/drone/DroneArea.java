package org.blackhuhu.commandsystem.subsystem.drone;

import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import org.blackhuhu.commandsystem.api.subsystem.drone.DroneView.Pose;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** 复制玩家的原版收块形状，中心跟随无人机。玩家本体已经跟踪的列不另行申请。 */
final class DroneArea {
    private static final double RISE = 24;
    private static final double BACK = RISE / Math.tan(Math.toRadians(Pose.INITIAL_PITCH));

    private DroneArea() {}

    static Vec3 initial(Player player) {
        var position = player.getEyePosition().add(0, RISE, BACK);
        // 靠近世界边界时只升高，避免把观察中心推到界外。
        if (!ChunkPos.rangeClosed(DroneMotion.chunk(position), 1).allMatch(player.level().getWorldBorder()::isWithinBounds))
            return player.getEyePosition().add(0, RISE, 0);
        return position;
    }

    static ChunkTrackingView drone(ServerPlayer player, ChunkPos center) {
        int distance = player.getChunkTrackingView() instanceof ChunkTrackingView.Positioned view
                ? view.viewDistance()
                : Math.clamp(player.requestedViewDistance(), 2, Math.clamp(player.server.getPlayerList().getViewDistance(), 2, 32));
        return ChunkTrackingView.of(center, distance);
    }

    static List<ChunkPos> missing(ServerPlayer player, ChunkPos center, ChunkTrackingView drone) {
        var result = new ArrayList<ChunkPos>();
        var border = player.level().getWorldBorder();
        ChunkTrackingView.difference(player.getChunkTrackingView(), drone, pos -> {
            if (border.isWithinBounds(pos)) result.add(pos);
        }, ignored -> {});
        result.sort(Comparator.comparingInt(center::distanceSquared));
        return result;
    }
}
