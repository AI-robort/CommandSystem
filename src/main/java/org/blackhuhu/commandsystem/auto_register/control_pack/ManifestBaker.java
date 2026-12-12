package org.blackhuhu.commandsystem.auto_register.control_pack;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackBaker;
import org.blackhuhu.commandsystem.api.database.control_pack.RegisterControlPackMethod;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.util.data_object.JsonData;

import java.io.IOException;

/** 包描述走普通内容注册，保留扩展字段和原始键。 */
@Version("1.0.0")
@RegisterControlPackMethod(key = "manifest")
public final class ManifestBaker implements ControlPackBaker {
    @Override public DataObject bake(Input input, DataObjectCodec objects) throws IOException {
        return JsonData.parse(input.readText("pack.json"), objects);
    }
}
