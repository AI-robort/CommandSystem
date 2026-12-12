package org.blackhuhu.commandsystem.auto_register.control_pack.building;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.state.BlockState;
import org.blackhuhu.commandsystem.api.database.construction.ConstructionView;
import org.blackhuhu.commandsystem.api.database.control_pack.render.ControlPackRenderBaker;
import org.blackhuhu.commandsystem.api.database.control_pack.render.ControlPackRenderBaker.Asset;
import org.blackhuhu.commandsystem.api.database.control_pack.render.RegisterControlPackRender;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

import static org.blackhuhu.commandsystem.auto_register.control_pack.building.ShellFormat.*;

@Version("1.0.0")
@RegisterControlPackRender(type = TYPE, formatVersion = VERSION, side = Side.CLIENT)
public final class BuildingShellReader implements ControlPackRenderBaker.Reader<ConstructionView.Shell> {
    private record Shell(Asset asset, List<ConstructionView.Block> surface) implements ConstructionView.Shell {}

    @Override
    public ConstructionView.Shell load(Asset asset, InputStream input) throws IOException {
        if (!FORMAT.equals(asset.format()) || asset.sizeBytes() <= 0 || asset.sizeBytes() > MAX_BYTES) {
            throw new IOException("建筑外观格式或长度无效");
        }
        byte[] bytes = input.readNBytes((int) asset.sizeBytes() + 1);
        if (bytes.length != asset.sizeBytes()) throw new IOException("建筑外观长度不符");
        var data = new DataInputStream(new ByteArrayInputStream(bytes));
        int width = data.readUnsignedShort(), height = data.readUnsignedShort(), depth = data.readUnsignedShort();
        int volume = volume(width, height, depth);
        int length = data.readUnsignedShort();
        if (length == 0 || length > Math.min(volume, MAX_PALETTE)) throw new IOException("建筑外观调色板无效");
        var states = new BlockState[length];
        var unique = new HashSet<BlockState>();
        for (int i = 0; i < length; i++) {
            String value = data.readUTF();
            if (value.length() > MAX_STATE_LENGTH) throw new IOException("建筑方块状态过长");
            try {
                var reader = new StringReader(value);
                var state = BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK.asLookup(), reader, false).blockState();
                if (reader.canRead() || empty(state) || !unique.add(state) || !BlockStateParser.serialize(state).equals(value)) {
                    throw new IOException("建筑方块状态无效");
                }
                states[i] = state;
            } catch (CommandSyntaxException invalid) {
                throw new IOException("无法识别建筑方块状态", invalid);
            }
        }
        int count = data.readInt();
        if (count < length || count > Math.min(volume, MAX_BLOCKS) || data.available() != count * 6) {
            throw new IOException("建筑外观方块数或剩余长度无效");
        }
        var blocks = new ArrayList<ConstructionView.Block>(count);
        int last = -1, nextState = 0;
        for (int i = 0; i < count; i++) {
            int index = data.readInt(), state = data.readUnsignedShort();
            if (index <= last || index >= volume || state >= length || state > nextState) {
                throw new IOException("建筑外观坐标或调色板下标无效");
            }
            if (state == nextState) nextState++;
            last = index;
            blocks.add(new ConstructionView.Block(index % width, index / (width * depth), index / width % depth, states[state]));
        }
        if (nextState != length) throw new IOException("建筑外观调色板含未用条目");
        return new Shell(asset, List.copyOf(blocks));
    }
}
