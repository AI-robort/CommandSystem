# DataObject 字段与转换

[DataObject](../DataObject.java) 保存有序的 `Map<String, ValueContainer>`。键按原名匹配，点号和反斜杠没有特殊含义。普通写入不查注册表。读取时由字段容器复用已有表示，只有需要转换时才按协议类型查询[编解码注册表](codec/DataCodecRegistry.java)。

## 统一读取字段和列表元素

字段和协议列表元素都使用 [ValueContainer](ValueContainer.java)。每个容器保存一个表示环。数据对象只负责按键找到容器。普通读取自动使用本进程的共享注册表。容器与节点都不保留编解码器、注册表或捕获它们的回调。

```java
var data = new DataObject();
data.put("name", "drone");
var name = data.get("name").orElseThrow();
String text = name.toJava(String.class);
org.squiddev.cobalt.LuaValue lua = name.toLua();
byte[] bytes = name.toBytes();

var registry = DataObjectTypeRegister.shared();
var inventory = BuiltinCodecs.fromMap(registry, Map.of("items", List.of("iron", "wood")));
List<?> items = inventory.get("items").orElseThrow().toJava(List.class);
var first = (ValueContainer) items.getFirst();
assert first.toJava(String.class).equals("iron");
```

示例中的 `registry` 是自动注册完成后的 [DataCodecRegistry](codec/DataCodecRegistry.java)。`DataObject` 是 [util.data_object.DataObject](../../util/data_object/DataObject.java)，`ValueContainer` 是 `api.data.ValueContainer` 接口。协议列表是只读的 `List<ValueContainer>`。普通 `put(map)` 中直接传入的 Java 列表仍按原始引用保存，只有显式导入为协议列表才拆分元素。

`get(key)` 返回空表示键不存在。显式空值有容器，使用 `field.current().isNull()` 判断。转换时容器身份不变。重新写入后，原容器不会自动跟到新值。

## 三种表示

| 字段 | 用途 | 实现 |
|---|---|---|
| [JavaValue](JavaValue.java) | 保留同端原始引用，或提供从快照解码的 Java 数据 | [value/JavaValue.java](../../util/data_object/value/JavaValue.java) |
| [ByteValue](ByteValue.java) | 保存协议字节，读取时交付独立副本 | [value/ByteValue.java](../../util/data_object/value/ByteValue.java) |
| [LuaValue](LuaValue.java) | 保存 Lua 快照，交付隔离的 Cobalt 数据 | [value/LuaValue.java](../../util/data_object/value/LuaValue.java) |

同一字段已生成的表示组成[双向环](Value.java)。`get(key)` 和 `values()` 返回同一字段的容器，`current()` 返回当前节点。直接访问邻居不会生成新节点。用 `==` 检查节点身份，同一环内的节点在业务上相等。

- 单节点的 `forward()` 和 `backward()` 都指向自己。
- 两个节点的两个方向都指向对方。
- 读取时先检查当前入口，类型不符再沿环查找。命中已有节点只移动入口，前后顺序不变。
- 环里没有所需表示时才转换。成功后将新节点插入当前入口和它的后继之间，再把入口移到新节点。前后顺序由插入过程决定，与类型无关。

下面使用 `util.data_object.DataObject` 和共享注册表。转换命中缓存时直接切换当前节点。Java 和 Lua 互转时用过的中转字节可以复用，第一次实际请求字节时才挂接二进制节点。

```java
var data = new DataObject();
data.put("name", "drone");
var field = data.get("name").orElseThrow();
var java = field.current();
assert java.forward() == java && java.backward() == java;

field.toLua();
var lua = field.current();
assert java.forward() == lua && java.backward() == lua;

field.toBytes();
var bytes = field.current();
assert java.forward() == lua && lua.forward() == bytes && bytes.forward() == java;
assert java.backward() == bytes && bytes.backward() == lua && lua.backward() == java;
assert field.toJava(String.class).equals("drone");
assert data.get("name").orElseThrow() == field && field.current() == java;
assert java.forward() == lua && java.backward() == bytes;

data.put(Map.of("name", "base"));
var fresh = data.get("name").orElseThrow();
assert fresh != field && fresh.current().forward() == fresh.current();
assert field.toJava(String.class).equals("drone");
```

需要转换时，`toJava(...)`、`toLua()` 和 `toBytes()` 在缺少所需转换器时返回 Java `null`，不改变当前节点或表示环。Java 目标类型不符、显式空值转 Java、已注册的转换器执行失败时仍抛出 `IllegalArgumentException`。协议空值转 Lua 得到 `nil`。

组装 Lua 表时，无法转换的字段会被省略，列表中的后续元素保留原下标。例如内置的 `BlockPos` 可以转成字节，单独调用 `toLua()` 返回 `null`，放在对象中也不影响其他字段转成 Lua。原字段仍可在 Java 中读取。

另一份独立编解码器不能借用先前注册表的解码结果。可安全复制的解码结果可以缓存。不提供复制能力的 Java 转换器仍需从字节独立解码，以免调用方改动后续读取的结果。

## 写入和断链

`put(key, value)` 和 `put(map)` 都使被写入的键脱离旧环，包括同类型替换。已经开始的旧转换只能更新旧环。其他键或调用方持有的旧节点仍可用，最后一个外部引用释放后，整个旧环可由 JVM 回收。字段不保存版本戳。

两个结构化对象合并时，保留原有子对象，只递归写入传入的键。例如把 `{nested: {y: 20}}` 写入 `{x: 1, nested: {y: 2, z: 3}}`，只替换被写入的字段，`x` 和 `z` 保留原值和缓存。列表与标量整体替换。子字段可以独立更新，所以重新导出容器时会组合当前子字段，复用仍有效的叶子数据。

`new DataObject(data.values())` 浅复制映射，共享字段容器及其表示切换。`DataObject.copyOf(data)` 隔离受管字段和子对象，原始 Java 引用仍指向原对象。`with`、`without`、`withLocal` 用于派生另一份数据。

## 整对象与列表的二进制注册

[内置编解码器](../../subsystem/data_object_type_register/BuiltinCodecs.java) 使用 `@RegisterDataCodec` 分别注册两个结构。两者独立按 `@Version` 选版，首次实际转换时才创建实例。

| 协议键 | 注册类 | 写入顺序 |
|---|---|---|
| `commandsystem:object` | `ObjectCodec` | 格式版本、16 字节保留区、有效字段数，再按顺序写键与值 |
| `commandsystem:list` | `ListCodec` | 元素数量，再按下标写值，不写键 |

每个值包含类型键、格式版本、内容长度和内容。标量通过字段容器按需取出字节。对象和列表通过各自注册的 `DataCodecRegistry.Binary<T>` 递归读写，整树共用深度和元素额度。解包时只解析结构，未知类型保留字节，业务读取时再解码。

网络、[StructuredDataCodec](../../util/data_object/codec/StructuredDataCodec.java) 的 JSON 和 NBT 存档统一调用 `registry.objectCodec().encode(data, registry)` 与 `registry.objectCodec().decode(bytes, registry)`。网络分段只切分一次整包编码的结果，收齐所有分段后才解码。

文件服务通过 [JsonFileReader](../../subsystem/file_reader_write/JsonFileReader.java) 读取普通 UTF-8 JSON 对象，通过 [JsonFileWriter](../../subsystem/file_reader_write/JsonFileWriter.java) 写入。使用 `FileWatchEvents.files().reader(path)` 和 `FileWatchEvents.files().write(path, data)`。不支持的字段会使整次写入失败，保留原文件。

## 自动转换和传输

`put(key, object)` 和 `put(map)` 都直接保存原始引用。传入 Value 或 ValueContainer 时按原始数据写入。可以在本端存取没有登记转换器的 Java 对象。**直接修改原始可变对象后，必须重新 put 才能丢弃旧的转换缓存。**

显式导入 `BuiltinCodecs.fromJava(...)` 和 `BuiltinCodecs.fromMap(...)` 只按注册元数据确定协议类型、规范化数字并组织嵌套结构。Java 标量直接保存为 JavaValue，不提前执行编码。显式导入的字节数组复制保存，自定义可变对象在第一次编码前保留原引用。若交付前需要固定某一刻的字节内容，应显式取得 `field.toBytes()` 或整包 `registry.objectCodec().encode(data, registry)`。

`@RegisterDataCodec(id = "commandsystem:string", javaType = String.class)` 显式允许把原始字符串写入二进制。按原始对象的实际类精确匹配。省略 `javaType` 时不参与这项自动转换。按协议键和格式版本完成选版后，同一个 Java 类只能有一个自动写出格式。

- `put(Map.of("child", child))` 中的项目 DataObject 现在也会自动写出，子对象内部继续按字段过滤。直接放入普通 Java Map 或 List 仍按原始引用处理。要发送协议列表，显式使用 `BuiltinCodecs.fromJava(registry, list)`。
- 网络和 `StructuredDataCodec` 存档使用相同的字段规则。未登记的原始 Java 引用整项跳过，列表内的子对象保持下标。已登记的转换失败会报错。直接请求未登记引用的字节或 Lua 数据返回 `null`。
- `put(Map.of("n", 8))` 存入原始 Integer，内置 Long 注册不会匹配它。需要按长整数传输时可传 `8L`，或显式写入 `BuiltinCodecs.fromJava(registry, 8)`。显式批量导入使用 `BuiltinCodecs.fromMap(registry, map)`。Java null 的协议空值用 `BuiltinCodecs.fromJava(registry, null)` 表示。
- **JavaValue 和 withLocal 不保证数据只留在本地**。组包前必须排除不允许交付的字段。原始引用不能作为授权依据，转换也不增加权限。
- 保留格式 1 的协议布局。只写字段键、协议类型、格式版本和内容，不写节点链接。未知类型可以保留原始字节并转发。

## 数据有效期

替换字段后，先前取得的容器仍指向旧值。需要最新数据时，请重新按键读取字段。
