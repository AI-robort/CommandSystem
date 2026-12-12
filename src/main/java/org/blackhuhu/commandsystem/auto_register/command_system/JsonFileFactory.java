package org.blackhuhu.commandsystem.auto_register.command_system;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.file_web.RegisterWebNodeFactory;
import org.blackhuhu.commandsystem.api.database.file_web.WebNodeFactory;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.register_list.AutoRegistryHandler;
import org.blackhuhu.commandsystem.util.data_object.JsonData;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/** 文件网负责持有与重载，本工厂只解析文件内容。 */
@Version("1.0.0")
@RegisterWebNodeFactory(suffix = "json")
public final class JsonFileFactory implements WebNodeFactory<DataObject> {
    private final DataObjectCodec objects;

    public JsonFileFactory() { this(AutoRegistryHandler.createDataObjects()); }

    public JsonFileFactory(DataObjectCodec objects) { this.objects = Objects.requireNonNull(objects); }

    @Override public Class<DataObject> type() { return DataObject.class; }

    @Override public DataObject parse(String path, byte[] bytes) throws IOException {
        String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        return JsonData.parse(text, objects);
    }
}
