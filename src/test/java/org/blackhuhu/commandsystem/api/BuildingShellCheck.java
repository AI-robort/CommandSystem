package org.blackhuhu.commandsystem.api;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackBaker;
import org.blackhuhu.commandsystem.api.database.control_pack.render.ControlPackRenderBaker.Asset;
import org.blackhuhu.commandsystem.api.database.control_pack.render.ControlPackRenderBaker.Format;
import org.blackhuhu.commandsystem.auto_register.control_pack.building.BuildingShellBaker;
import org.blackhuhu.commandsystem.auto_register.control_pack.building.BuildingShellReader;
import org.blackhuhu.commandsystem.auto_register.control_pack.building.BuildingSurfaceCheck;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** 不启动方块注册表的文件、模板及成品边界检查。 */
public final class BuildingShellCheck {
    private static final String CARDS = "cards/buildings.json";
    private static final String DESCRIPTOR = "structures/workshop.json";
    private static final String NBT = "structures/workshop.nbt";
    private static final Format FORMAT = new Format("building.shell", 1);

    private static final class Pack implements ControlPackBaker.Input {
        final List<String> reads = new ArrayList<>();
        String cards;
        String descriptor = "{\"nbt_url\":\"file::structures/workshop.nbt::\"}";
        byte[] nbt;

        @Override public List<String> files(String directory) { throw new AssertionError(); }
        @Override public DataObject data(String key) { throw new AssertionError(); }
        @Override public String readText(String path) throws IOException {
            reads.add(path);
            if (path.equals(CARDS) && cards != null) return cards;
            if (path.equals(DESCRIPTOR)) return descriptor;
            throw new FileNotFoundException(path);
        }
        @Override public byte[] readBytes(String path) {
            reads.add(path);
            if (!path.equals(NBT)) throw new AssertionError(path);
            return nbt.clone();
        }
    }

    public static void main(String[] args) throws IOException {
        BuildingSurfaceCheck.run();
        var baker = new BuildingShellBaker();
        var pack = new Pack();
        if (!baker.entries(pack).isEmpty()) throw new AssertionError("没有建筑卡应返回空清单");
        pack.cards = "{\"detail_data\":{\"a\":{},\"a\":{}}}";
        reject(() -> baker.entries(pack));
        pack.cards = """
                {"roleType":"building","detail_data":{
                "workshop":{"structure_url":"file::structures/workshop.json::","img":"file::img/workshop.png::"},
                "broken":{"structure_url":"file::../escape.json::"}}}
                """;
        pack.reads.clear();
        if (!baker.entries(pack).equals(List.of("broken", "workshop")) || !pack.reads.equals(List.of(CARDS))) {
            throw new AssertionError("清单只应依赖卡牌文件");
        }
        var output = new ByteArrayOutputStream();
        reject(() -> baker.bake("broken", pack, output));
        reject(() -> baker.bake("unknown", pack, output));
        for (boolean compressed : List.of(true, false)) {
            pack.reads.clear();
            pack.nbt = structure(compressed, 2, 2, 0);
            reject(() -> baker.bake("workshop", pack, output));
            if (!pack.reads.equals(List.of(CARDS, DESCRIPTOR, NBT))) throw new AssertionError(pack.reads);
            pack.nbt = structure(compressed, 2, 0, 1);
            reject(() -> baker.bake("workshop", pack, output));
            pack.nbt = structure(compressed, Integer.MAX_VALUE, 0, 0);
            reject(() -> baker.bake("workshop", pack, output));
        }
        pack.descriptor = "{\"nbt_url\":\"file::D:/escape.nbt::\"}";
        reject(() -> baker.bake("workshop", pack, output));
        if (output.size() != 0) throw new AssertionError("非法输入泄露到成品");

        var reader = new BuildingShellReader();
        var invalid = new byte[]{0, 1, 0, 1, 0, 1, 0, 2};
        reject(() -> reader.load(new Asset(FORMAT, "", invalid.length), new ByteArrayInputStream(invalid)));
        reject(() -> reader.load(new Asset(FORMAT, "", invalid.length - 1), new ByteArrayInputStream(invalid)));
        reject(() -> reader.load(new Asset(FORMAT, "", (4 << 20) + 1), new ByteArrayInputStream(invalid)));
        var unknown = new Asset(new Format("building.shell", 2), "", invalid.length);
        reject(() -> reader.load(unknown, new ByteArrayInputStream(invalid)));
        System.out.println("BuildingShellCheck passed");
    }

    private static byte[] structure(boolean compressed, int width, int x, int state) throws IOException {
        var root = new CompoundTag();
        root.put("size", list(IntTag.valueOf(width), IntTag.valueOf(2), IntTag.valueOf(2)));
        var palette = new CompoundTag();
        palette.putString("Name", "minecraft:oak_log");
        root.put("palette", list(palette));
        var block = new CompoundTag();
        block.put("pos", list(IntTag.valueOf(x), IntTag.valueOf(0), IntTag.valueOf(0)));
        block.putInt("state", state);
        root.put("blocks", list(block));
        var bytes = new ByteArrayOutputStream();
        if (compressed) NbtIo.writeCompressed(root, bytes);
        else NbtIo.write(root, new DataOutputStream(bytes));
        return bytes.toByteArray();
    }

    private static ListTag list(Tag... values) {
        var list = new ListTag();
        list.addAll(List.of(values));
        return list;
    }

    @FunctionalInterface private interface Checked { void run() throws IOException; }

    private static void reject(Checked test) {
        try {
            test.run();
            throw new AssertionError("错误输入未被拒绝");
        } catch (IOException expected) {
            // 输入校验应向宿主报告一次失败，不触碰游戏注册表。
        }
    }
}
