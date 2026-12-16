package org.blackhuhu.commandsystem.auto_register.file_web;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.sub_system.file_web.*;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.api.AutoRegistry;
import org.blackhuhu.commandsystem.register_list.AutoRegistryHandler;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.util.data_object.DataObjectContents;
import org.blackhuhu.commandsystem.util.data_object.JsonData;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** 只有由后端明确交给文件网的 JSON 才使用这里的 import 语法。 */
@Version("1.0.0")
@RegisterWebNodeFactory(suffix = "json", importReader = JsonFileNodeFactory.class)
public final class JsonFileNodeFactory implements WebNodeFactory.WithImports<JsonFile>, WebNodeFactory.ImportReader {
    private final org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec codec = AutoRegistry.isReady()
            ? AutoRegistryHandler.createDataObjects() : DataObjectTypeRegister.builtins().create();

    private record Contents(DataObject data, Map<String,String> imports) implements JsonFile {}

    @Override public Class<JsonFile> type() { return JsonFile.class; }

    @Override public JsonFile parse(String path, byte[] bytes) throws IOException {
        var data = JsonData.parse(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString(), codec);
        var result = new LinkedHashMap<String,String>();
        if (data.values().containsKey("import")) {
            data.getObject("import").values().forEach((alias, raw) -> {
                String reference = codec.registry().toJava(raw, String.class);
                if (alias.isBlank() || reference.isBlank()) throw new IllegalArgumentException("空导入声明 " + path);
                result.put(alias, reference);
            });
            data = data.without("import");
        }
        return new Contents(DataObjectContents.readOnly(data), Collections.unmodifiableMap(result));
    }

    @Override public List<String> imports(JsonFile file) { return List.copyOf(file.imports().values()); }
    @Override public List<String> imports(String path, byte[] bytes) throws IOException {
        return imports(parse(path, bytes));
    }
}
