# DataObject 的字段与转换

[DataObject](../DataObject.java) 保存有序字段表和整体生产戳。[DataValue](DataValue.java) 保存字段生产戳，Java 和二进制两个容器各有一个消费戳。调用 `stamp()` 得到当时的只读戳。只在同一运行期用 `same` 比对，跨端基线沿用 `revision()` 的 UUID。

## 本地数据如何提交

普通 Java 对象按引用持有，无需注册转换器。结构修改继续走 `with / without / merge`，不改旧表的键和顺序。嵌套对象和未替换的字段可以共享，已共享的引用会看到同一提交。Map、List 的容器结构和字节数组在写入时复制。

```java
var unitData = objects.builder().put("position", position).build();
var player = objects.builder().put("unit", unitData).build();
var before = player.baseline();

position.setHeight(120);
unitData.markChanged("position");
var delta = before.diff(player);
```

上例的 `objects` 是 [DataObjectCodec](codec/DataObjectCodec.java)。`position` 可以是未注册的本地可变对象。提供者自行判断内容有无变化，并协调修改和读取。原地修改能通过引用看到，提交后才使旧转换结果过期。一次提交多个路径时先整批校验，重复路径按字段身份去重。

本次通知沿 `position 字段 → unitData → unit 字段 → player` 传播。共享子对象应通知全部父级，单批次中每个父对象只更新一次。拒绝成环，父级监听不能阻止旧表回收。移除字段后，新表不再收到该字段的通知。

`baseline()` 只留存修订标识、键顺序和字段版本，适合原地变更前留存比较依据。差量仍沿用 `set / remove / order`，嵌套内容变化时按顶层字段替换。保留旧值、跨线程异步交付或发布账号和清单时，数据提供者须隔离可变内容。只读发布的字段和嵌套内容拒绝提交。普通 `diff(target)` 比较双方当前状态，无法从同一引用恢复过去的值。

## Java 值与二进制转换

| 提交来源 | 新建字段 | 向已有字段提交 | 读取 |
|---|---|---|---|
| Java | `registry.fromJava(value)` | `field.commitJava(value)` | `registry.toJava(field, type)` |
| 二进制 | `registry.fromBytes(type, bytes)` | `field.commitBytes(type, bytes)` | `field.bytes()` |

`objects.registry()` 返回本端的 [DataCodecRegistry](codec/DataCodecRegistry.java)。表中二进制输入的 `type` 为完整 [DataType](DataType.java)，Java 读取的类型为 `Class<T>`。写入或显式提交时，来源容器采纳新生产戳，其他容器延迟刷新。

- [JavaDataCodec](codec/JavaDataCodec.java) 在 Java 对象与二进制之间转换。[RegisterDataCodec](codec/RegisterDataCodec.java) 的 `version` 表示数据格式版本，`@Version` 用于选择实现。
- 目标容器已是当前版本就复用，否则优先从同版容器一步转换。每步只在成功时更新该容器的结果和消费戳，过期任务不得覆盖新版本。转换不改变业务戳、修订标识或父级。
- 只有需要转换时才查找实现，缺少路径时报告字段、源类型和目标形态。未识别的二进制仍可按原协议转发。未注册的本地对象可以参与本地差量计算，跨端发送该字段仍需匹配的编码器。
