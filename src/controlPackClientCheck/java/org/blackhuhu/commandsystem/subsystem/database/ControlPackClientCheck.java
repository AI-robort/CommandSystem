package org.blackhuhu.commandsystem.subsystem.database;

import com.google.common.hash.Hashing;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RotatedPillarBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.phys.AABB;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCache;
import org.blackhuhu.commandsystem.api.database.construction.ConstructionView;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemData;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;
import org.blackhuhu.commandsystem.register_list.AutoRegistryHandler;
import org.blackhuhu.commandsystem.subsystem.database.construction.ConstructionServer;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** 仅在独立的自检目录中运行。游戏自己驱动注册、内置服、载荷分块和两端的烘焙线程。 */
@EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
public final class ControlPackClientCheck {
    private static final String REPORT = System.getProperty("commandsystem.packCheck");
    private static final boolean WARM = Boolean.getBoolean("commandsystem.packWarm");
    private static Map<String, String> previous;
    private static final UUID OWNER = UUID.randomUUID(), VIEWER = UUID.randomUUID(), OTHER = UUID.randomUUID();
    private static final UUID JOB = UUID.randomUUID();
    private static final DirtyMarkTransfer MARK = new DirtyMarkTransfer();
    private static final AABB AREA = new AABB(1, 65, 1, 65, 66, 129);
    private static int step, ticks, since;
    private static boolean allow;
    private static ConstructionView view;
    private static ConstructionView.Shell first;
    private static CompletableFuture<?> operation;
    private static CommandSystemClientProbe page;

    @SubscribeEvent
    public static void draw(RenderGuiEvent.Post event) {
        if (page != null) page.draw(event.getGuiGraphics());
    }

    private static ListTag xyz(int x, int y, int z) {
        var list = new ListTag();
        for (int value : new int[]{x, y, z}) list.add(IntTag.valueOf(value));
        return list;
    }

    private static void setup() throws IOException {
        var config = Path.of("config/command_system");
        check(Files.isDirectory(config), "command_system must exist before any file or account");
        Files.writeString(config.resolve("test-cache-source.txt"), "independent-resource-".repeat(2048));
        CommandSystemClientProbe.setup(config);
        Path folder = Path.of("config/command_system/custom");
        Files.writeString(Files.createDirectories(folder.resolve("observer")).resolve("pack.json"), "{\"name\":\"viewer\"}");
        var root = Files.createDirectories(folder.resolve("builder"));
        Files.writeString(root.resolve("pack.json"), "{\"name\":\"builder\"}");
        Files.writeString(Files.createDirectories(root.resolve("cards")).resolve("buildings.json"), """
                {"roleType":"building","detail_data":{"workshop":{"structure_url":"file::structures/workshop.json::"}}}
                """);
        var structures = Files.createDirectories(root.resolve("structures"));
        Files.writeString(structures.resolve("workshop.json"), "{\"nbt_url\":\"file::structures/workshop.nbt::\"}");
        var template = new CompoundTag();
        template.put("size", xyz(64, 1, 128));
        var palette = new ListTag();
        var state = new CompoundTag();
        state.putString("Name", "minecraft:oak_log");
        var properties = new CompoundTag();
        properties.putString("axis", "x");
        state.put("Properties", properties);
        palette.add(state);
        template.put("palette", palette);
        var blocks = new ListTag();
        for (int i = 0; i < 8192; i++) {
            var block = new CompoundTag();
            block.put("pos", xyz(i % 64, 0, i / 64));
            block.putInt("state", 0);
            blocks.add(block);
        }
        template.put("blocks", blocks);
        NbtIo.writeCompressed(template, structures.resolve("workshop.nbt"));
    }

    private static Map<String, String> indexes() throws IOException {
        Map<String, String> result = new TreeMap<>();
        for (var side : List.of("server", "client")) {
            var base = Path.of("config/command_system/cache", side, "entries");
            check(Files.isDirectory(base), "no " + side + " cache");
            try (var stream = Files.walk(base)) {
                for (var file : stream.filter(Files::isRegularFile).toList()) {
                    result.put(side + "/" + base.relativize(file),
                            Hashing.sha256().hashBytes(Files.readAllBytes(file)).toString());
                }
            }
        }
        return result;
    }

    private static Path shellPath(String side) {
        String hash = first.asset().sha256();
        return Path.of("config/command_system/cache", side, "objects", hash.substring(0, 2), hash);
    }

    private static void start(MinecraftServer server, UUID player) {
        var objects = AutoRegistryHandler.createDataObjects();
        var db = DatabaseNetwork.server(server);
        var account = objects.builder().put("accountId", VIEWER).put("playerId", player)
                .put("controlPackKey", "custom.observer").build();
        db.putAccount(VIEWER, account);
        db.putAccount(OTHER, account.with("accountId", OTHER).without("controlPackKey"));
        var builder = account.with("playerId", UUID.randomUUID()).with("accountId", OWNER)
                .with("controlPackKey", "custom.builder");
        db.putAccount(OWNER, builder);
        DatabaseNetwork.construction(server).confirm(new ConstructionServer.Order(JOB, OWNER, "building.shell", "workshop",
                Level.OVERWORLD, new BlockPos(1, 65, 1), Rotation.NONE, List.of(AREA)),
                observer -> allow && observer.account().equals(VIEWER));
        db.putAccount(OWNER, builder.without("controlPackKey"));
    }

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (REPORT == null || step < 0) return;
        Minecraft game = Minecraft.getInstance();
        try {
            if (++ticks > 2400 || ticks - since > 1100) throw new AssertionError("timeout at " + step);
            if (operation != null) {
                if (!operation.isDone()) return;
                operation.join();
            }
            var server = game.getSingleplayerServer();
            switch (step) {
                case 0 -> {
                    if (!(game.screen instanceof TitleScreen) || game.getOverlay() != null) return;
                    if (WARM) previous = indexes();
                    else setup();
                    advance("STARTING");
                    game.createWorldOpenFlows().createFreshLevel(WARM ? "pack_warm" : "pack_check", new LevelSettings("Pack check",
                            GameType.CREATIVE, false, Difficulty.PEACEFUL, true, new GameRules(), WorldDataConfiguration.DEFAULT),
                            new WorldOptions(733L, false, false), registries -> registries.registryOrThrow(Registries.WORLD_PRESET)
                                    .getHolderOrThrow(WorldPresets.FLAT).value().createWorldDimensions(), game.screen);
                }
                case 1 -> {
                    if (game.player == null || server == null || game.level == null || game.screen != null) return;
                    view = DatabaseNetwork.client().get(ConstructionView.KEY, ConstructionView.class).orElseThrow();
                    UUID player = game.player.getUUID();
                    operation = server.submit(() -> start(server, player));
                    advance("IN_WORLD");
                }
                case 2 -> {
                    var tag = DatabaseNetwork.client().accountTag();
                    if (tag == null || !VIEWER.equals(tag.account()) || ticks - since < 10) return;
                    check(view.visible(MARK).isEmpty(), "unauthorized job");
                    operation = DatabaseNetwork.client().read(CommandSystemData.READ,
                            AutoRegistryHandler.createDataObjects().builder().put("key", "manifest").build()).toCompletableFuture();
                    advance("DENIED_BEFORE_GRANT");
                }
                case 3 -> {
                    check(((DataObject) operation.join()).getString("name").equals("viewer"), "wrong local manifest");
                    var cache = DatabaseNetwork.client().get(ResourceCache.KEY, ResourceCache.class).orElseThrow();
                    var sample = cache.current(CacheProbe.KEY, String.class, null);
                    if (sample.isEmpty()) return;
                    check(sample.get().value().equals("independent-resource-".repeat(2048)), "public cache content");
                    check(CacheProbe.BAKES.get() == (WARM ? 0 : 1), "unnecessary file bake");
                    operation = CommandSystemClientProbe.prepare();
                    advance("ACCOUNT_AND_MANIFEST");
                    step = 13;
                }
                case 13 -> {
                    page = new CommandSystemClientProbe((DataObject) operation.join());
                    advance("PREPARED localFile=true cache=true receiptOnly=true");
                }
                case 14 -> {
                    if (!page.done()) return;
                    page.close();
                    page = null;
                    operation = server.submit(() -> { allow = true; });
                    advance("HTML_CLAIMED luaRead=viewer closed=true");
                    step = 4;
                }
                case 4 -> {
                    var sites = view.visible(MARK);
                    if (sites.isEmpty()) return;
                    var site = sites.getFirst();
                    check(MARK.markClean() && sites.size() == 1 && JOB.equals(site.jobId())
                            && site.occupied().equals(List.of(AREA)), "invalid occupancy");
                    advance("OCCUPANCY");
                }
                case 5 -> {
                    var site = view.visible(null).getFirst();
                    if (site.shell().isEmpty()) return;
                    first = site.shell().get();
                    check(first.asset().equals(site.asset().orElseThrow()) && first.asset().sizeBytes() > 30720
                            && first.surface().size() == 8192, "asset identity, length or count mismatch");
                    var state = first.surface().getFirst().state();
                    check(state.is(Blocks.OAK_LOG) && state.getValue(RotatedPillarBlock.AXIS) == Direction.Axis.X, "state mismatch");
                    var records = indexes();
                    check(records.keySet().stream().filter(key -> key.startsWith("client/")).count() >= 3, "missing client entries");
                    check(records.keySet().stream().filter(key -> key.startsWith("server/")).count() >= 3, "missing server entries");
                    if (WARM) check(records.equals(previous), "restart unexpectedly replaced entries");
                    for (var side : List.of("server", "client")) {
                        check(Files.size(shellPath(side)) == first.asset().sizeBytes(), "missing " + side + " artifact");
                    }
                    operation = server.submit(() -> { allow = false; });
                    advance("SHELL bytes=" + first.asset().sizeBytes() + " blocks=" + first.surface().size()
                            + " warm=" + WARM + " entries=" + records.size() + " publicBakes=" + CacheProbe.BAKES.get());
                }
                case 6 -> {
                    if (!view.visible(null).isEmpty()) return;
                    operation = server.submit(() -> { allow = true; });
                    advance("REVOKED");
                }
                case 7 -> {
                    if (view.visible(null).isEmpty()) return;
                    check(view.visible(null).getFirst().shell().orElseThrow() == first, "expected cache hit");
                    UUID player = game.player.getUUID();
                    operation = server.submit(() -> DatabaseNetwork.server(server).bindAccount(player, OTHER));
                    advance("CACHE_HIT");
                }
                case 8 -> {
                    if (!OTHER.equals(DatabaseNetwork.client().accountTag().account())) return;
                    check(view.visible(null).isEmpty(), "old account retained job");
                    if (WARM) {
                        // 独立测试目录内仅破坏客户端外观正文，保持长度不变。重新获权后应只补传该件。
                        byte[] bytes = Files.readAllBytes(shellPath("client"));
                        bytes[bytes.length - 1] ^= 1;
                        Files.write(shellPath("client"), bytes);
                    }
                    UUID player = game.player.getUUID();
                    operation = server.submit(() -> DatabaseNetwork.server(server).bindAccount(player, VIEWER));
                    advance("ACCOUNT_CLEARED");
                    if (!WARM) step = 11;
                }
                case 9 -> {
                    var sites = view.visible(null);
                    if (sites.isEmpty() || sites.getFirst().shell().isEmpty()) return;
                    check(sites.getFirst().shell().get().asset().equals(first.asset()), "unexpected repaired asset");
                    check(Hashing.sha256().hashBytes(Files.readAllBytes(shellPath("client"))).toString()
                            .equals(first.asset().sha256()), "damaged shell was not repaired");
                    var records = indexes();
                    var changed = records.keySet().stream().filter(k -> !records.get(k).equals(previous.get(k))).toList();
                    check(records.keySet().equals(previous.keySet()) && changed.size() == 1 && changed.getFirst().startsWith("client/"),
                            "repair should only rewrite one client entry " + changed);
                    UUID player = game.player.getUUID();
                    operation = server.submit(() -> DatabaseNetwork.server(server).bindAccount(player, OTHER));
                    advance("CORRUPT_SHELL_REPAIRED");
                }
                case 10 -> {
                    if (!OTHER.equals(DatabaseNetwork.client().accountTag().account())) return;
                    check(view.visible(null).isEmpty(), "repaired asset retained after account change");
                    UUID player = game.player.getUUID();
                    operation = server.submit(() -> DatabaseNetwork.server(server).bindAccount(player, VIEWER));
                    advance("REPAIRED_ACCOUNT_CLEARED");
                }
                case 11 -> {
                    if (view.visible(null).isEmpty()) return;
                    operation = server.submit(() -> DatabaseNetwork.construction(server).remove(JOB));
                    advance("CANCEL_DURING_LOAD");
                }
                case 12 -> {
                    if (ticks - since < 25) return;
                    check(view.visible(null).isEmpty(), "revoked job returned");
                    game.level.disconnect();
                    game.disconnect();
                    check(game.getSingleplayerServer() == null && view.visible(null).isEmpty(), "disconnect leak");
                    advance("DISCONNECTED");
                    Files.writeString(Path.of(REPORT), "PASS\n", StandardOpenOption.APPEND);
                    step = -1;
                }
            }
        } catch (Throwable failure) {
            step = -1;
            var trace = new StringWriter();
            failure.printStackTrace(new PrintWriter(trace));
            failure.printStackTrace();
            try { advance("FAIL\n" + trace); } catch (IOException ignored) {}
            step = -1;
        } finally {
            if (step < 0) game.stop();
        }
    }

    private static void advance(String line) throws IOException {
        Files.writeString(Path.of(REPORT), line + " tick=" + ticks + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        since = ticks;
        step++;
    }

    private static void check(boolean condition, String error) {
        if (!condition) throw new AssertionError(error);
    }
}
