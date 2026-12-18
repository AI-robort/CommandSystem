# DataObject 字段与转换

[DataObject](../DataObject.java) 保存有序的 `Map<String, Value>`。键按原名匹配，点号和反斜杠没有特殊含义。构造和写入不需要编解码器。需要转换时，由调用方传入 [DataObjectCodec](codec/DataObjectCodec.java)。

## 三种表示

| 字段 | 用途 | 实现 |
|---|---|---|
| [JavaValue](JavaValue.java) | 保留同端原始引用，或提供从快照解码的 Java 数据 | [java/JavaValue.java](../../util/data_object/java/JavaValue.java) |
| [ByteValue](ByteValue.java) | 保存协议字节，读取时交付独立副本 | [binary/ByteValue.java](../../util/data_object/binary/ByteValue.java) |
| [LuaValue](LuaValue.java) | 保存 Lua 快照，交付隔离的 Cobalt 数据 | [lua/LuaValue.java](../../util/data_object/lua/LuaValue.java) |

同一字段已生成的表示组成[双向环](Value.java)。`get(key)` 和 `values()` 返回读取时的当前节点。直接访问邻居不会生成新节点。用 `==` 检查节点身份，同一环内的节点在业务上相等。

- 单节点的 `forward()` 和 `backward()` 都指向自己。
- 两个节点的两个方向都指向对方。
- 读取时先检查当前入口，类型不符再沿环查找。命中已有节点只移动入口，前后顺序不变。
- 环里没有所需表示时才转换。成功后将新节点插入当前入口和它的后继之间，再把入口移到新节点。前后顺序由插入过程决定，与类型无关。

下面使用 `util.data_object.DataObject` 和同一份 `codec`。转换命中缓存时直接切换当前节点。Java 和 Lua 互转时用过的中转字节可以复用，第一次实际请求字节时才挂接二进制节点。

```java
var data = new DataObject();
data.put(Map.of("name", "drone"));
var java = data.get("name").orElseThrow();
assert java.forward() == java && java.backward() == java;

codec.toLua(java);
var lua = data.get("name").orElseThrow();
assert java.forward() == lua && java.backward() == lua;

codec.toBytes(lua);
var bytes = data.get("name").orElseThrow();
assert java.forward() == lua && lua.forward() == bytes && bytes.forward() == java;
assert java.backward() == bytes && bytes.backward() == lua && lua.backward() == java;
assert data.get("name", codec, String.class).equals("drone");
assert data.get("name").orElseThrow() == java;
assert java.forward() == lua && java.backward() == bytes;

data.put(Map.of("name", "base"));
var fresh = data.get("name").orElseThrow();
assert fresh != java && fresh.forward() == fresh;
assert codec.toJava(java, String.class).equals("drone");
```

转换失败不会把失败的目标挂入环。另一份独立编解码器不能借用先前注册表的解码结果。可安全复制的解码结果可以缓存。不提供复制能力的 Java 转换器仍需从字节独立解码，以免调用方改动后续读取的结果。

## 写入和断链

`put(key, value)` 和 `put(map)` 都使被写入的键脱离旧环，包括同类型替换。已经开始的旧转换只能更新旧环。其他键或调用方持有的旧节点仍可用，最后一个外部引用释放后，整个旧环可由 JVM 回收。字段不保存版本戳。

两个结构化对象合并时，保留原有子对象，只递归写入传入的键。例如把 `{nested: {y: 20}}` 写入 `{x: 1, nested: {y: 2, z: 3}}`，只替换被写入的字段，`x` 和 `z` 保留原值和缓存。列表与标量整体替换。子字段可以独立更新，所以重新导出容器时会组合当前子字段，复用仍有效的叶子数据。

`new DataObject(data.values())` 浅复制映射，共享节点及其表示切换。`DataObject.copyOf(data)` 隔离受管字段和子对象，原始 Java 引用仍指向原对象。`with`、`without`、`withLocal` 用于派生另一份数据。

## 自动转换和传输

`put(map)` 保留显式传入的 Value，其余非空对象按引用包装成 JavaValue。直接写入可用 `new JavaValue<>(reference)`。**直接修改原始可变对象后，必须重新 put 才能丢弃旧的转换缓存。**

`@RegisterDataCodec(id = "commandsystem:string", javaType = String.class)` 显式允许把原始字符串写入二进制。按原始对象的实际类精确匹配。省略 `javaType` 时不参与这项自动转换。按协议键和格式版本完成选版后，同一个 Java 类只能有一个自动写出格式。

- 网络、JSON 和 NBT 使用相同的字段规则。未登记的原始 Java 引用整项跳过，列表内的子对象保持下标。已登记的转换失败会报错。直接请求未登记引用的字节或 Lua 数据也会报错。
- `put(Map.of("n", 8))` 存入原始 Integer，内置 Long 注册不会匹配它。需要按长整数传输时可传 `8L`，或显式写入 `codec.fromJava(8)`。显式批量导入使用 `codec.fromMap(map)`。Java null 的协议空值用 `codec.fromJava(null)` 表示。
- **JavaValue 和 withLocal 不保证数据只留在本地**。组包前必须排除不允许交付的字段。原始引用不能作为授权依据，转换也不增加权限。
- 保留格式 1 的协议布局。只写字段键、协议类型、格式版本和内容，不写节点链接。未知类型可以保留原始字节并转发。

## 数据有效期

读取结果不保证一直有效。需要持续更新时，由[读取桥](../database/bridge/README.md#监听与关闭)登记 `DirtyMarkTransfer`。收到通知后重新调用桥，重新按键读取所需字段。修改已交付的 DataObject 不会自动提交数据库事务或发出通知。数据库缓存与指令帧的戳独立管理。
