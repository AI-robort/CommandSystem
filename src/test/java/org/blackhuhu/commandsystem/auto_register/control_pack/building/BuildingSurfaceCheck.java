package org.blackhuhu.commandsystem.auto_register.control_pack.building;

import java.util.Arrays;

/** 不依赖方块注册表，验证实心外壁、封闭空腔、开放通道和单层模板。 */
public final class BuildingSurfaceCheck {
    public static void run() {
        short[] cube = new short[125];
        Arrays.fill(cube, (short) 1);
        if (BuildingShellBaker.exterior(cube.clone(), 5, 5).cardinality() != 98) throw new AssertionError("实心外表数量");
        cube[62] = 0;
        var sealed = BuildingShellBaker.exterior(cube.clone(), 5, 5);
        if (sealed.cardinality() != 98 || sealed.get(61)) throw new AssertionError("密封空腔暴露");
        cube[63] = cube[64] = 0;
        var open = BuildingShellBaker.exterior(cube, 5, 5);
        if (!open.get(61) || open.get(62) || open.get(63) || open.get(64)) throw new AssertionError("开放通道表面错误");
        var narrow = BuildingShellBaker.exterior(new short[]{1, 0, 2, 0, 3, 0}, 1, 3);
        if (narrow.cardinality() != 3 || !(narrow.get(0) && narrow.get(2) && narrow.get(4))) throw new AssertionError("单层模板");
    }
}
