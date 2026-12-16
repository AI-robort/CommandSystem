package org.blackhuhu.commandsystem.test.drone;

import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build;
import org.blackhuhu.commandsystem.api.database.terrain.TerrainView;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.subsystem.database.FileSystemModule;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.dashboard.drone.DroneTracking;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;

import java.io.IOException;
import java.util.UUID;

import static org.blackhuhu.commandsystem.test.drone.DroneServerProbe.check;
import static org.blackhuhu.commandsystem.test.drone.DroneServerProbe.log;

/** 两个地点都由无人机自己申请。观察者只检查跟踪结果，绝不主动加载区块。 */
final class DronePairServer {
    private final Pilot east = new Pilot(DroneRoute.EAST);
    private final Pilot west = new Pilot(DroneRoute.WEST);
    private int stage, simultaneous, movingTogether, standbyTicks, aloneTicks;
    private String error;

    private static final class Pilot {
        final DroneRoute route;
        ServerPlayer player;
        Vec3 body;
        UUID account;
        TerrainView.Observation terrain;
        Mob animal;
        int sent, tracked;

        Pilot(DroneRoute route) { this.route = route; }

        boolean bind(MinecraftServer server) throws IOException {
            if (player != null) return true;
            var online = server.getPlayerList().getPlayerByName(route.player);
            if (online == null) return false;
            var db = DatabaseNetwork.server(server);
            var tag = db.accountTag(online.getUUID());
            if (tag == null) return false;
            check(!online.connection.getConnection().isMemoryConnection(), "需要 TCP 连接");
            player = online;
            body = player.position();
            account = tag.account();
            var accountDb = db.forPlayer(player.getUUID());
            var files = FileSystemModule.filesOf(accountDb);
            var pack = files.get(ControlPack.KEY, ControlPack.class).orElseThrow();
            check(files.get(Build.KEY, Module.class).isPresent() && pack.get(Build.KEY, Module.class).isPresent(),
                    route + " 独立服缺少项目或当前资源包的 Build");
            log("BUILD " + route + " project=true resource=" + route.pack);
            var store = accountDb.get(TerrainView.KEY, TerrainView.class).orElseThrow();
            terrain = store.observe(player);
            log("LOGIN " + route + " tcp=true player=" + player.getUUID() + " account=" + account + " body=" + body);
            return true;
        }

        void verify(MinecraftServer server) {
            check(player == server.getPlayerList().getPlayerByName(route.player), route + " 意外断开");
            var db = DatabaseNetwork.server(server);
            check(account.equals(db.accountTag(player.getUUID()).account())
                    && route.pack.equals(db.forPlayer(player.getUUID()).account().getString(ControlPack.ACCOUNT_FIELD)),
                    route + " 账号或控制包被另一连接替换");
            check(player.position().distanceTo(body) < 0.05, route + " 玩家本体被移动");
            check(!route.foreign(DroneTracking.center(player).x), route + " 观察中心串到对方区域");
            for (int site = 0; site <= 1; site++) {
                var other = route.other().center(site);
                check(!player.getChunkTrackingView().contains(other) && !terrain.request(other), route + " 可观察对方区域");
            }
        }

        boolean at(int site, int offset) {
            return DroneTracking.center(player).equals(route.center(site))
                    && Math.abs(DroneTracking.origin(player).x - route.x(site, offset)) < 0.001;
        }

        boolean inFlight() {
            int x = DroneTracking.center(player).x * route.sign;
            return x > 40 && x < 52;
        }

        boolean returned() {
            return DroneTracking.center(player).equals(player.chunkPosition())
                    && !player.getChunkTrackingView().contains(route.center(1));
        }

        void spawn(int site) throws IOException {
            var pos = route.marker(site);
            check(terrain.surfaceY(pos.getX(), pos.getZ()).orElseThrow() == pos.getY(), "初始地表高度");
            var world = player.serverLevel();
            check(world.setBlockAndUpdate(pos, route.initial.defaultBlockState()), "放置标记失败");
            animal = route == DroneRoute.EAST ? EntityType.COW.create(world) : EntityType.PIG.create(world);
            animal.setNoAi(true);
            animal.setPersistenceRequired();
            animal.setCustomName(Component.literal(route.name(site)));
            animal.moveTo(route.x(site, 0), pos.getY() + 1, 1.5, 0, 0);
            check(world.addFreshEntity(animal), "创建实体失败");
            log("SPAWN " + route + " site=" + site + " center=" + route.center(site)
                    + " block=" + route.initial + " entity=" + animal.getType() + " uuid=" + animal.getUUID());
        }

        void update(int site, int offset, Block block) throws IOException {
            var pos = route.marker(site);
            var world = player.serverLevel();
            check(terrain.surfaceY(pos.getX(), pos.getZ()).orElseThrow() == pos.getY() + 1, "标记高度失效");
            check(world.getEntity(animal.getUUID()) == animal, "实体在另一人切换时失效");
            check(world.setBlockAndUpdate(pos, block.defaultBlockState()), "改变方块失败");
            animal.moveTo(route.x(site, offset), pos.getY() + 1, 1.5, 0, 0);
            log("UPDATE " + route + " site=" + site + " block=" + block + " x=" + animal.getX());
        }
    }

    void sent(ServerPlayer player, int x) {
        var pilot = pilot(player);
        if (pilot == null) return;
        if (pilot.route.foreign(x)) error = pilot.route + " 收到对方区块 " + x;
        if (Math.abs(x) > 30) pilot.sent++;
    }

    void tracking(ServerPlayer player, Entity target) {
        var pilot = pilot(player);
        if (pilot == null || !target.getName().getString().startsWith("DroneProbe-")) return;
        if (pilot.route.foreign(target.chunkPosition().x)) error = pilot.route + " 收到对方实体 " + target.getUUID();
        pilot.tracked++;
    }

    private Pilot pilot(ServerPlayer player) {
        String name = player.getGameProfile().getName();
        return name.equals(east.route.player) ? east : name.equals(west.route.player) ? west : null;
    }

    boolean tick(MinecraftServer server) throws IOException {
        check(error == null, error);
        if (!east.bind(server) || !west.bind(server)) return false;
        check(!east.account.equals(west.account) && !east.player.getUUID().equals(west.player.getUUID()), "玩家身份重复");
        boolean eastOnline = server.getPlayerList().getPlayerByName(east.route.player) != null;
        if (stage < 4 || eastOnline) east.verify(server);
        west.verify(server);
        if (stage < 4 && Math.abs(DroneTracking.center(east.player).x) > 30
                && Math.abs(DroneTracking.center(west.player).x) > 30) simultaneous++;
        if (east.inFlight() && west.inFlight()) movingTogether++;

        switch (stage) {
            case 0, 2 -> {
                int site = stage / 2;
                if (!east.at(site, 0) || !west.at(site, 0)
                        || !east.terrain.request(east.route.center(site)) || !west.terrain.request(west.route.center(site)))
                    return false;
                if (site == 1) {
                    check(movingTogether > 0, "两架无人机未在同一时段移动");
                    log("BOTH_MOVING overlappingTicks=" + movingTogether + " distinctAccounts=true");
                }
                east.spawn(site);
                west.spawn(site);
            }
            case 1, 3 -> {
                int site = stage / 2;
                // 客户端实际绘制过本区实体后才会平移两格。两个观察者都到达才发下一次变化。
                if (!east.at(site, 2) || !west.at(site, 2)) return false;
                east.update(site, 2, east.route.changed);
                west.update(site, 2, west.route.changed);
            }
            case 4 -> {
                if (!east.returned()) return false;
                check(west.at(1, 2) && west.player.getChunkTrackingView().contains(west.route.center(1)),
                        "东侧返回本体时西侧失去追踪");
                if (++standbyTicks < 12) return false;
                check(eastOnline, "未能验证待机阶段");
                log("EAST_STANDBY westStillTracking=true");
                west.update(1, 4, Blocks.IRON_BLOCK);
            }
            case 5 -> {
                if (eastOnline || !west.at(1, 4)) return false;
                check(east.terrain.isClosed() && !west.terrain.isClosed(), "退出一人后观察生命周期错误");
                if (++aloneTicks < 10) return false;
                log("EAST_DISCONNECTED westStillTracking=true");
                west.update(1, 6, Blocks.COPPER_BLOCK);
            }
            case 6 -> {
                if (!west.returned()) return false;
                check(east.sent > 0 && west.sent > 0 && east.tracked >= 2 && west.tracked >= 2,
                        "未捕获两边的区块和实体跟踪事件");
                west.terrain.close();
                log("ISOLATION simultaneousTicks=" + simultaneous + " sentEast=" + east.sent + " sentWest=" + west.sent
                        + " trackedEast=" + east.tracked + " trackedWest=" + west.tracked
                        + " foreignChunks=0 foreignEntities=0 bothReturned=true");
                log("PASS");
                return true;
            }
        }
        stage++;
        return false;
    }
}
