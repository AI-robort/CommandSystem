# Database 与文件系统

**业务句柄**　[数据句柄与桥协议](bridge/README.md) 使用数据库键和请求申请句柄，宿主自动传入当前帧。桥接收和返回 `DataObject`。

[RegisterDatabase](RegisterDatabase.java) 声明存储键和适用端。文件系统 [CommandSystemFiles](command_system/CommandSystemFiles.java) 是 Database 的直属模块，注册键为 `command_system`。

## 启动与作用域

1. 注册桥按端和版本选择 [RegisterFileMethod](RegisterFileMethod.java) 声明，解析父子关系。业务类保持延迟加载。
2. 数据库初始化文件系统。文件系统从父到子调用 [FileRegistration](command_system/FileRegistration.java)，先校验整个目录树，再建立 `config/command_system/` 和固定目录。缺失上级、循环、越界、链接、跨根占用、模板冲突都应在发布前拒绝。
3. 目录准备独立于世界或账号。重复初始化只补缺失目录，保留已有文件。
4. 首次业务访问按父链初始化处理项。异步工作完成前整条链保持占用，释放从叶到根。单机的两个逻辑端独立装配，服务端按账号隔离业务实例、缓存和监听。

## 访问文件

[DatabaseRegistry](DatabaseRegistry.java) 保留文件读取、枚举、烘焙、进度、监听和退订入口，内部委托给本次绑定的文件系统。调用方只有在需要业务接口时才逐级取模块。

下面的示例假设已注册名为 `docs` 的磁盘来源。

```java
database.readFile("docs:pages/main.txt", dirty);
database.fileRoot("docs").files();
```

`readFile` 返回 [FileSource.Snapshot](FileSource.java)。合法相对路径下的普通文件无需逐个注册。`read` 只执行匹配的 [DataGetter](DataGetter.java) 并返回 [DataObject](../DataObject.java)。读取键区分大小写，未知来源、越界、无权限、文件缺失一律失败。没有 `command_system:` 或 `cache:` 总入口。

## 注册文件根和处理项

文件根挂到 `CommandSystemFiles.KEY`。需要目录时，在注册类内放一个公开的静态目录声明类。它仅提供 [RegistrationPath](RegistrationPath.java)，便于在不构造业务实例的情况下准备目录。下面的示例只声明一个普通文件根。

```java
@Version("1")
@RegisterFileMethod(parent = CommandSystemFiles.KEY, key = "docs", side = Side.CLIENT)
public final class DocsFiles extends FileDatabase {
    public static final class Layout implements FileRegistration {
        @Override public RegistrationPath directory(RegistrationPath parent) {
            return new RegistrationPath(parent, "docs");
        }
    }
}
```

- 复用 [FileModule](FileModule.java) 及通用基类 `FileDatabase`。磁盘根必须声明独立目录。固定附属目录由该节点的 `directories()` 提供，不新增前缀。特殊起点可通过 `rootPath()` 调整，子项始终受所属根约束。
- 直属处理项填写 `parent = "docs"`。更深层填写 `parent = "docs:section"`，其中 `section` 是上级的注册键。每根内的处理项键唯一，省略目录声明时继承上级目录。
- 例如 `section` 声明目录 `pages`，下属项声明目录 `themes`，模板 `<name>.txt` 匹配 `docs:pages/themes/blue.txt`。

## 缓存分工

业务通过 `database.cache()` 共用 [Cache](cache/Cache.java)。它负责内存命中、在途合并、成品标识、版本校验与烘焙调度。只有可持久化的来源与烘焙器配对时，才向文件系统下同名的 [CacheFiles](command_system/CacheFiles.java) 请求磁盘内容。

文件模块绑定实际存储范围，按成品摘要读写并校验完整性。临时文件替换前复核授权和版本。读取失败按未命中处理，保存失败仍可用内存结果。该模块不经普通文件读取路径，避免查询缓存时再次进入缓存。
