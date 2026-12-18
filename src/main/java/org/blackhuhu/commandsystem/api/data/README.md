# DataObject 的字段与转换

[DataObject](../DataObject.java) 保存有序的 `Map<String, Value>`。同端调用和跨端调用都使用 [DataBridge](../database/bridge/DataBridge.java) 的 `DataObject` 入参和返回值。

| [Value](Value.java) 的类别 | 写入方式 | 同端读取 | 序列化和跨端差量 |
|---|---|---|---|
| [DataValue](DataValue.java) | `put`、`set`、`with` | 按类型读取数据，或通过 `getDataValue` 取得字段 | 保留类型、格式版本、内容及相对顺序 |
| [LocalValue](LocalValue.java) | `putLocal`、`setLocal`、`withLocal` | 校验类型后返回原始引用 | 递归跳过整个字段，包括键名 |

## 同端传递引用

下面的 `objects` 是本端的 [DataObjectCodec](codec/DataObjectCodec.java)，`ref` 是调用者已有的实例。

```java
var result = objects.builder()
        .put("name", "drone")
        .putLocal("runtime", ref)
        .build();

assert result.get("runtime", Object.class) == ref;
var received = objects.decode(objects.encode(result));
assert received.getString("name").equals("drone");
assert received.get("runtime").isEmpty();
```

本地字段即使装入字符串、数组或已经注册编解码器的类，也保留原始引用。普通写入无法确定类型或编码失败时会报错，不能把普通数据自动改成本地字段。同端取得的原始引用由所属模块管理，数据容器不负责销毁 Ref，也不能代替调用身份或授权。句柄的授权范围禁止包含本地引用。

## 数据快照

构建完成后，字段表、嵌套对象、列表和数据字段均只读。多个快照可以共用未改变的字段。Lua 与二进制表示可按需缓存，读取和转换不改变字段内容或快照版本。

| 输入 | 创建字段 | 读取 |
|---|---|---|
| Java 数据 | `registry.fromJava(value)` | `registry.toJava(field, type)` |
| Lua 数据 | `registry.fromLua(type, value)` | `registry.toLua(field)` |
| 二进制 | `registry.fromBytes(type, bytes)` | `field.bytes()` |

`registry` 由 `objects.registry()` 取得。[JavaDataCodec](codec/JavaDataCodec.java) 和 [LuaDataCodec](codec/LuaDataCodec.java) 分别与同一协议的二进制格式转换。普通 Java 值在写入时编码，不保留业务对象引用。可变 Lua 表按值隔离，不缓存函数、线程、userdata 或 Ref。转换不创建新 LuaState。

## 构建快照与写回

`with`、`withLocal`、`without`、`merge` 和 `apply` 只产生快照。构建器可以继续使用，已经返回的快照保持原值。

```java
var before = objects.fromMap(Map.of("speed", 5));
var next = before.with("speed", 8);
assert before.getInt("speed") == 5;
assert next.getInt("speed") == 8;
```

数据库中的业务更新由[写桥](../database/bridge/DataBridge.java)校验并暂存，事务提交后才发布新快照并置脏。调用方通过句柄重新读取。已有快照不会自动跟随数据源变化。

`LocalValue` 固定同端 Java 引用，所指对象的内部状态仍由所属模块管理。外部对象的修改不参与快照历史、差量和事务回滚。桥不能通过交付可变引用绕过授权和写事务。

## 差量

- `stamp()` 是快照在本端的固定戳，`revision()` 是可传输内容的修订标识。仅替换本地字段时沿用原修订标识。
- 可直接用 `before.diff(next)` 比较两个快照。只需要保留字段版本和顺序时，可用 `before.baseline()` 避免长期持有原值。
- 二进制、JSON、NBT、分段发送和差量遵守同一过滤规则。先过滤再计数。本地字段解包后缺失，显式空值仍保留。仅含本地字段的嵌套对象写出为空对象。列表元素保持原下标，列表中子对象的本地字段仍被过滤。要传一整组本地引用，可使用 `putLocal("refs", refs)`。
- `diff` 和 `baseline().diff` 只比较可传输内容。若 `name` 从数据变为本地引用，差量的 `remove` 删除对端已有的 `name`。反向切换时由 `set` 写入新数据。只在本地存在的键不进入 `set`、`remove` 或 `order`。应用差量时若与接收端的本地字段直接冲突，整批拒绝。
