package org.blackhuhu.commandsystem.auto_register.control_pack.building;

import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import org.blackhuhu.commandsystem.api.database.control_pack.render.ControlPackRenderBaker.Format;

import java.io.IOException;

/** v1 使用无符号短整数表示三轴长度和调色板下标。局部索引按 Y、Z、X 升序排列。 */
final class ShellFormat {
    static final String TYPE = "building.shell";
    static final int VERSION = 1;
    static final Format FORMAT = new Format(TYPE, VERSION);
    static final int MAX_BYTES = 4 << 20;
    static final int MAX_PALETTE = 4096;
    static final int MAX_BLOCKS = 262144;
    static final int MAX_STATE_LENGTH = 1024;

    static int volume(int width, int height, int depth) throws IOException {
        if (width < 1 || height < 1 || depth < 1 || width > 2048 || height > 2048 || depth > 2048
                || (long) width * height * depth > 4_194_304) throw new IOException("建筑结构尺寸超限");
        return width * height * depth;
    }

    static boolean empty(BlockState state) {
        return state.isAir() || state.is(Blocks.STRUCTURE_VOID);
    }

    private ShellFormat() {}
}
