package org.blackhuhu.commandsystem.auto_register.control_pack.building;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import it.unimi.dsi.fastutil.ints.IntArrayFIFOQueue;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackBaker.Input;
import org.blackhuhu.commandsystem.api.database.control_pack.render.ControlPackRenderBaker;
import org.blackhuhu.commandsystem.api.database.control_pack.render.RegisterControlPackRender;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.OutputStream;
import java.io.StringReader;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.blackhuhu.commandsystem.auto_register.control_pack.building.ShellFormat.*;

/** 只解释旧建筑卡的结构引用。方块实体、实体和其他卡牌字段不参与外观序列化。 */
@Version("1.0.0")
@RegisterControlPackRender(type = TYPE, formatVersion = VERSION, side = Side.SERVER)
public final class BuildingShellBaker implements ControlPackRenderBaker {
    private static final String CARDS = "cards/buildings.json";

    @Override
    public List<String> entries(Input input) throws IOException {
        try {
            return List.copyOf(cards(input.readText(CARDS), null).keySet());
        } catch (FileNotFoundException missing) {
            return List.of();
        }
    }

    @Override
    public void bake(String entry, Input input, OutputStream output) throws IOException {
        String descriptor = cards(input.readText(CARDS), entry).get(entry);
        if (descriptor == null) throw new IOException("未找到建筑卡 " + entry);
        String nbt;
        try (var reader = new JsonReader(new StringReader(input.readText(descriptor)))) {
            nbt = reference(reader, "nbt_url", ".nbt");
            if (reader.peek() != JsonToken.END_DOCUMENT) throw new IOException("结构描述有多余内容");
        } catch (IllegalStateException invalid) {
            throw new IOException("结构描述格式错误 " + descriptor, invalid);
        }
        var structure = readStructure(input.readBytes(nbt));
        var size = triple(structure, "size");
        int width = size.getInt(0), height = size.getInt(1), depth = size.getInt(2);
        int volume = volume(width, height, depth);
        var palette = structure.getList("palette", Tag.TAG_COMPOUND);
        if (palette.isEmpty() && structure.contains("palettes", Tag.TAG_LIST)) {
            // 多套随机材质的模板固定选择首套，保证相同输入得到相同成品。
            palette = structure.getList("palettes", Tag.TAG_LIST).getList(0);
        }
        var blocks = structure.getList("blocks", Tag.TAG_COMPOUND);
        if (palette.isEmpty() || palette.size() > MAX_PALETTE || blocks.isEmpty()
                || blocks.size() > Math.min(volume, MAX_BLOCKS)) throw new IOException("建筑调色板或方块数无效");

        short[] grid = new short[volume];
        for (var tag : blocks) {
            var block = (CompoundTag) tag;
            var pos = triple(block, "pos");
            int x = pos.getInt(0), y = pos.getInt(1), z = pos.getInt(2);
            int state = block.getInt("state");
            if (x < 0 || x >= width || y < 0 || y >= height || z < 0 || z >= depth
                    || !block.contains("state", Tag.TAG_INT) || state < 0 || state >= palette.size()) {
                throw new IOException("建筑方块位置或状态下标无效");
            }
            int index = (y * depth + z) * width + x;
            if (grid[index] != 0) throw new IOException("建筑方块位置重复");
            grid[index] = (short) (state + 1);
        }
        var states = new BlockState[palette.size() + 1];
        for (int i = 1; i < states.length; i++) states[i] = state(palette.getCompound(i - 1));
        for (int i = 0; i < volume; i++) {
            if (grid[i] != 0 && empty(states[grid[i]])) grid[i] = 0;
        }
        BitSet surface = exterior(grid, width, depth);
        if (surface.isEmpty()) throw new IOException("建筑没有可见方块");

        var used = new LinkedHashMap<BlockState, Integer>();
        for (int i = surface.nextSetBit(0); i >= 0; i = surface.nextSetBit(i + 1)) {
            used.putIfAbsent(states[grid[i]], used.size());
        }
        var out = new DataOutputStream(output);
        out.writeShort(width);
        out.writeShort(height);
        out.writeShort(depth);
        out.writeShort(used.size());
        for (var state : used.keySet()) {
            String value = BlockStateParser.serialize(state);
            if (value.length() > MAX_STATE_LENGTH) throw new IOException("建筑方块状态过长");
            out.writeUTF(value);
        }
        int count = surface.cardinality();
        if (out.size() + 4 + count * 6 > MAX_BYTES) throw new IOException("建筑外观超过 4 MiB");
        out.writeInt(count);
        for (int i = surface.nextSetBit(0); i >= 0; i = surface.nextSetBit(i + 1)) {
            out.writeInt(i);
            out.writeShort(used.get(states[grid[i]]));
        }
    }

    /** 从六个外表面向空格扩散，密封空腔和内部填充方块均不下发。 */
    static BitSet exterior(short[] grid, int width, int depth) {
        int plane = width * depth;
        var surface = new BitSet(grid.length);
        var queue = new IntArrayFIFOQueue();
        // 0 为空格，-1 为已访问的外部空气，正数为调色板下标加一。
        class Flood {
            void visit(int i) {
                if (grid[i] > 0) surface.set(i);
                else if (grid[i] == 0) {
                    grid[i] = -1;
                    queue.enqueue(i);
                }
            }
        }
        var flood = new Flood();
        for (int i = 0; i < grid.length; i++) {
            if (i < plane || i >= grid.length - plane || i % width == 0 || i % width == width - 1
                    || i % plane < width || i % plane >= plane - width) flood.visit(i);
        }
        while (!queue.isEmpty()) {
            int i = queue.dequeueInt();
            if (i % width != 0) flood.visit(i - 1);
            if (i % width != width - 1) flood.visit(i + 1);
            if (i % plane >= width) flood.visit(i - width);
            if (i % plane < plane - width) flood.visit(i + width);
            if (i >= plane) flood.visit(i - plane);
            if (i < grid.length - plane) flood.visit(i + plane);
        }
        return surface;
    }

    private static CompoundTag readStructure(byte[] bytes) throws IOException {
        var limit = NbtAccounter.create(64L << 20);
        var raw = new ByteArrayInputStream(bytes);
        try {
            if (bytes.length >= 2 && bytes[0] == 0x1f && bytes[1] == (byte) 0x8b) {
                return NbtIo.readCompressed(raw, limit);
            }
            return NbtIo.read(new DataInputStream(raw), limit);
        } catch (RuntimeException malformed) {
            throw new IOException("无法读取建筑结构 NBT", malformed);
        }
    }

    private static ListTag triple(CompoundTag tag, String key) throws IOException {
        var value = tag.getList(key, Tag.TAG_INT);
        if (value.size() != 3) throw new IOException("建筑结构缺少三维整数 " + key);
        return value;
    }

    private static BlockState state(CompoundTag tag) throws IOException {
        var id = ResourceLocation.tryParse(tag.getString("Name"));
        if (id == null) throw new IOException("建筑方块名称无效");
        var block = BuiltInRegistries.BLOCK.getOptional(id).orElseThrow(() -> new IOException("未知建筑方块 " + id));
        var state = block.defaultBlockState();
        if (tag.contains("Properties") && !tag.contains("Properties", Tag.TAG_COMPOUND)) {
            throw new IOException("建筑方块属性格式无效");
        }
        var values = tag.getCompound("Properties");
        for (var key : values.getAllKeys()) {
            var property = block.getStateDefinition().getProperty(key);
            if (property == null || !values.contains(key, Tag.TAG_STRING)) throw new IOException("无效方块属性 " + key);
            state = withValue(state, property, values.getString(key));
        }
        return state;
    }

    private static <T extends Comparable<T>> BlockState withValue(BlockState state, Property<T> property, String value)
            throws IOException {
        return state.setValue(property, property.getValue(value).orElseThrow(() -> new IOException("无效方块属性值 " + value)));
    }

    /** 枚举只读取键，实际烘焙重新解析所选建筑的路径，一项的损坏不阻塞其他建筑。 */
    private static Map<String, String> cards(String text, String entry) throws IOException {
        var keys = new TreeMap<String, String>();
        try (var reader = new JsonReader(new StringReader(text))) {
            reader.beginObject();
            boolean seen = false;
            while (reader.hasNext()) {
                if (!reader.nextName().equals("detail_data")) {
                    reader.skipValue();
                    continue;
                }
                if (seen) throw new IOException("建筑卡重复声明 detail_data");
                seen = true;
                reader.beginObject();
                while (reader.hasNext()) {
                    String key = reader.nextName();
                    if (key.isBlank() || keys.containsKey(key)) throw new IOException("建筑卡键为空或重复 " + key);
                    if (key.equals(entry)) keys.put(key, reference(reader, "structure_url", ".json"));
                    else {
                        reader.skipValue();
                        keys.put(key, "");
                    }
                }
                reader.endObject();
            }
            reader.endObject();
            if (reader.peek() != JsonToken.END_DOCUMENT) throw new IOException("建筑卡有多余内容");
            return keys;
        } catch (IllegalStateException invalid) {
            throw new IOException("建筑卡格式错误", invalid);
        }
    }

    private static String reference(JsonReader reader, String field, String extension) throws IOException {
        String path = null;
        reader.beginObject();
        while (reader.hasNext()) {
            if (!reader.nextName().equals(field)) {
                reader.skipValue();
                continue;
            }
            if (path != null || reader.peek() != JsonToken.STRING) throw new IOException("非法建筑引用 " + field);
            String ref = reader.nextString();
            if (!ref.startsWith("file::") || !ref.endsWith(extension + "::")) throw new IOException("非法建筑引用 " + ref);
            path = ref.substring(6, ref.length() - 2);
            if (path.contains(":") || path.contains("\\")) throw new IOException("非法建筑路径 " + path);
            for (String segment : path.split("/", -1)) {
                if (segment.isBlank() || segment.equals(".") || segment.equals("..")) throw new IOException("非法建筑路径 " + path);
            }
        }
        reader.endObject();
        if (path == null) throw new IOException("缺少建筑引用 " + field);
        return path;
    }
}
