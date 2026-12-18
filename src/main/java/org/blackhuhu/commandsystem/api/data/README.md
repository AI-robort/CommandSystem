# 存字段与解码

业务调用使用两个入口。

- [DataObject](../DataObject.java) 保存有序的 `Map<String, Value>`。空构造和复制现有字段表都不需要编解码器、注册表或 UUID。
- [DataObjectCodec](codec/DataObjectCodec.java) 把 Java、Lua 和二进制转换成字段，按调用方要求解码字段，也负责整份快照的传输和存档。它按 `DataType` 自动查找已注册的转换器。

## 读取结果的有效期

**拿到的 `DataObject`、`Value` 和已解码的 Java 值都不保证始终是最新数据。** 同类型写入可以改变已持有的字段，类型切换会换掉字段实例，数据源也可以发布另一份结果。旧字段的戳即使没有变化，也不能证明它仍是这个键的当前值。

需要持续使用最新数据时，调用方通过[可监听的读取桥](../database/bridge/README.md#监听与关闭)登记 `DirtyMarkTransfer`。由桥和数据源判断何时置脏。收到通知后，调用方重新调用原桥，替换缓存的结果，再按键取字段并解码。`DataObject` 本身不检查脏状态。

## 直接写入已发布的数据

`DataObject` 和 `LocalValue` 在以下示例中指 `util.data_object` 下的实现。调用方传入完整的 `Value`，由 `put` 根据已有字段决定保存哪个实例。写入时不调用编解码器。

```java
var data = new DataObject();
var reader = data;
data.put("speed", codec.fromJava(8));
var held = reader.get("speed").orElseThrow();
var before = held.stamp();

data.put("speed", codec.fromJava(12));
assert reader.get("speed").orElseThrow() == held;
assert !before.same(held.stamp());
assert codec.toJava(held, Long.class) == 12L;

var local = new LocalValue<>(12);
data.put(Map.of("speed", local, "name", codec.fromJava("drone")));
assert reader.get("speed").orElseThrow() == local;
assert reader.get("speed", codec, Integer.class) == 12;
```

| 当前字段与传入字段 | 写入结果 |
|---|---|
| 缺少该键 | 保存传入实例 |
| 同类型的结构化 DataObject 字段 | 保留字段和原有子对象的引用，逐层写入传入的键并更新对应的戳 |
| 同类型的列表或标量字段 | 保留字段实例，整体换内容和戳 |
| 两个 LocalValue 所指对象的 Java 运行时类相同 | 保留旧实例，换引用和戳 |
| 其余情况，包括两类字段互换 | 直接换成传入实例 |

两个键显式保存同一个字段实例时，原地改动对两者可见。用 `new DataObject(data.values())` 只复制键到字段的映射。需要独立字段时使用 `DataObject.copyOf(data)`。本地字段始终保留原始 Java 引用。

`ProducerStamp.createSnapshot()` 只给字段分配不可变戳。同类型写入把内容和新戳一起发布。换实例时沿用传入字段的戳。字段戳不写入网络或存档，不向父级传播。

批量写入预先校验整批并固定待写入内容。原有键保留原位置，新增键按 Map 顺序追加。Java null 不能直接作为字段，显式空值用 `codec.fromJava(null)` 创建。`with`、`withLocal` 和 `without` 继续用于派生独立数据。

`get(key)` 读取实际的字段实例，缺失时返回空。`get(key, codec, type)` 仅在本次读取时委托编解码器。键名按原文匹配。只有显式写入才更换字段内容，读取不自动将 DataValue 和 LocalValue 互转。

## 批量放入 Java 引用

```java
Map<String, Object> fields = Map.of("speed", 8, "name", "drone", "ref", ref);
data.put(fields);
assert data.get("speed", codec, Integer.class) == 8;
assert data.get("ref", codec, Object.class) == ref;
```

这些字段全部保存为 `LocalValue`，不会进入网络、存档或 Lua 数据。混合输入时逐项处理，显式传入的 `Value` 保留类别。原始 Map 作为某个键的值时按引用保存。需要传输的数据由调用方显式使用 `codec.fromJava(...)` 或 `codec.fromMap(...)` 转换。

## 只更新传入的子字段

假设 `child` 原有 `{x: 1, nested: {y: 2, z: 3}}`，写入 `{nested: {y: 20}}` 后，结果为 `{x: 1, nested: {y: 20, z: 3}}`。

单键和批量写入遵守同一规则。原来持有的 `child`、`nested` 和同类型的 `y` 字段都能读到这次修改，三者的戳更新。`x` 和 `z` 的值、引用和戳都保持原样。只要多个键显式共用同一个字段实例，对该实例的原地修改就会对所有持有者可见。

## 字段与传输

[DataValue](DataValue.java) 保存类型和数据内容。[LocalValue](LocalValue.java) 只保存本端引用。两者都不查询注册表。可变数组和 Lua 表通过编解码器隔离，引用对象的内部状态由所属模块管理。

```java
var packet = data.withLocal("ref", ref);
assert packet.get("ref", codec, Object.class) == ref;
var received = codec.decode(codec.encode(packet));
assert received.get("ref").isEmpty();
```

客户端和服务端使用相同的对象格式、类型键和选版规则。同一游戏进程只发布一份冻结的注册表和一个共享编解码器。编解码器与注册表不保存会话、业务对象或 Lua 核心。各连接独立管理分段状态。

保留格式 1 的二进制布局以便读取现有存档。原快照 UUID 所在的 16 字节由编解码器作为兼容字段处理，旧修订号不进入数据对象，也不保证重新编码时保留。账号 UUID、指令版本和连接分段编号仍由原模块维护。

## 业务写入

`put` 修改当前对象。要更新数据库，请通过授权写桥提交。桥单独保存受管数据、授权范围、事务基线和订阅键，避免调用方的本地修改影响业务提交。
