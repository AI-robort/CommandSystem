package org.blackhuhu.commandsystem.util.data_object;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataValue;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** 只保存协议字段名及其版本，避免基线持有业务数据和本地引用。 */
final class Baseline implements DataObject.Baseline {
    private final UUID revision;
    private final Map<String, Object> versions = new LinkedHashMap<>();

    Baseline(DataObject source) {
        revision = source.revision();
        source.values().forEach((key, field) -> {
            if (field instanceof DataValue data) versions.put(key, version(data));
        });
    }

    private static Object version(DataValue value) {
        return value instanceof org.blackhuhu.commandsystem.util.data_object.DataValue field
                ? field.dataVersion() : value.stamp().value();
    }

    @Override public UUID revision() { return revision; }

    @Override public DataObject diff(DataObject target) {
        return Delta.create(revision, versions.keySet(), target,
                (key, field) -> Objects.equals(versions.get(key), version(field)));
    }
}
