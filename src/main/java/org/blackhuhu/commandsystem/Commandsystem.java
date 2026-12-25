package org.blackhuhu.commandsystem;

import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import org.blackhuhu.commandsystem.register_list.ServerConfig;

@Mod(Commandsystem.MODID)
public class Commandsystem {
    public static final String MODID = "commandsystem";

    public Commandsystem(ModContainer container) {
        ServerConfig.register(container);
    }
}
