# Database 与文件系统

**业务句柄**　[数据句柄与桥协议](bridge/README.md) 使用数据库键和请求申请句柄，宿主自动传入当前帧。桥接收和返回 `DataObject`。HTML 页面数据使用 `html:page` 句柄。文件、缓存及已有快照读取继续使用下文的独立入口。

[RegisterDatabase](RegisterDatabase.java) 只声明 `key`、`side`。地形、无人机状态、HTML 数据和 Lua 引用索引仍是普通数据库存储。地形只驻留服务端内存。文件系统 [CommandSystemFiles](command_system/CommandSystemFiles.java) 是 Database 的直属模块，注册键为 `command_system`。

## 启动与作用域

1. 注册桥按端和版本选择 [RegisterFileMethod](RegisterFileMethod.java) 声明，解析父子关系。业务类保持延迟加载。
2. 数据库初始化文件系统。文件系统从父到子调用 [FileRegistration](command_system/FileRegistration.java)，先校验整个目录树，再建立 `config/command_system/` 和固定目录。缺失上级、循环、越界、链接、跨根占用、模板冲突都应在发布前拒绝。
3. 客户端在目录就绪后安装默认页面，服务端在目录就绪后扫描控制包。无需提前登录或选包。重复初始化只补缺失目录，已有文件保留。
4. 首次业务访问按父链初始化处理项。异步工作完成前整条链保持占用，释放从叶到根。单机的两个逻辑端独立装配，服务端按账号隔离业务实例、缓存和监听。

## Build 入口注册

项目和每个控制包各有一份 `build.json`，初始化时读成只读 `DataObject`。[分区配置](command_system/build_config/README.md) 用 `client_build`、`server_build`、`common_build` 声明入口。Build 只回答本端与公共入口的声明。各后端通过 [BuildModule](../backend/BuildModule.java) 自选入口和读取方式，渲染数据交给 [RenderCache](cache/RenderCache.java)。控制包内不按文件夹名称判断归属，直接读取和枚举同样需要当前文件图授权。

## 访问文件

[DatabaseRegistry](DatabaseRegistry.java) 保留文件读取、枚举、烘焙、进度、监听和退订入口，内部委托给本次绑定的文件系统。调用方只有在需要业务接口时才逐级取模块。

```java
database.readFile("CustomGuiSetting:main.html", dirty);
database.readFile("CustomGuiSetting:pages/detail/theme.css", dirty);
database.fileRoot("CustomGuiSetting").files();

var files = database.get(CommandSystemFiles.KEY, CommandSystemFiles.class).orElseThrow();
var selected = files.get(ControlPack.KEY, ControlPack.class).orElseThrow().currentKey();
```

`readFile` 返回 [FileSource.Snapshot](FileSource.java)。合法相对路径下的普通文件无需逐个注册。`read` 只执行匹配的 [DataGetter](DataGetter.java) 并返回 [DataObject](../DataObject.java)。读取键区分大小写，未知来源、越界、无权限、文件缺失一律失败。没有 `command_system:` 或 `cache:` 总入口。文件间的 import 由[文件网](../sub_system/file_web/README.md)判断。

| 文件项 | 前缀或用途 | 固定目录与实际来源 |
|---|---|---|
| `CustomGuiSetting` | `CustomGuiSetting:main.html` | 客户端 `custom_gui_setting/` |
| `shared`、`common`、`components` | 各自的键加冒号 | 本端同名目录 |
| `controlPack` | `controlPack:drone_selector/pages/main.html` | 准备 `custom/` 与 `builtin/`，只读服务端授权的包内来源 |
| `resource`、`builtin` | 各自的键加命名空间和路径 | 资源栈、模组原件。磁盘展示副本不参与读取 |
| `build` | 仅在文件系统下按模块键取得，无读取前缀 | 本地项目或当前包根下的 `build.json` |
| `cache` | 仅供通用缓存读写成品 | `cache/local/`、`cache/client/`、`cache/server/` |

## 注册文件根和处理项

文件根挂到 `CommandSystemFiles.KEY`。需要目录时，在注册类内放一个公开的静态目录声明类。它仅提供 [RegistrationPath](RegistrationPath.java)，便于在不构造业务实例的情况下准备目录。下面的示例只声明一个普通文件根。

```java
@Version("1")
@RegisterFileMethod(parent = CommandSystemFiles.KEY, key = "CustomGuiSetting", side = Side.CLIENT)
public final class CustomGuiSettingFiles extends FileDatabase {
    public static final class Layout implements FileRegistration {
        @Override public RegistrationPath directory(RegistrationPath parent) {
            return new RegistrationPath(parent, "custom_gui_setting");
        }
    }
}
```

- 复用 [FileModule](FileModule.java) 及通用基类 `FileDatabase`。磁盘根必须声明独立目录。固定附属目录由该节点的 `directories()` 提供，不新增前缀。特殊起点可通过 `rootPath()` 调整，子项始终受所属根约束。
- 直属处理项填写 `parent = "controlPack"`。更深层填写 `parent = "controlPack:html"`，其中 `html` 是直属上级的注册键。每根内的处理项键唯一，不同根可同名。省略目录声明时继承上级。目录名只影响文件模板，普通业务键保持原样。
- 例如 `html` 声明 `pages`，它的子项声明 `themes`，模板 `<name>.css` 匹配 `controlPack:pages/themes/blue.css`。包内路径只参与匹配，不会向 ZIP、资源、已选包或展示副本写入文件。
- 接入 Build 后，[RegisterBuild](command_system/build_config/RegisterBuild.java) 的 `side`、`required` 和指定入口键控制[控制包资格](../sub_system/control_pack/selection/README.md#注册项与使用资格)。独立服只读取客户端注册元数据，不能执行客户端业务类。换包只使原包的实例、请求和监听失效。

## 缓存分工

业务通过 `database.cache()` 共用 [Cache](cache/Cache.java)。它负责内存命中、在途合并、成品标识、版本校验与烘焙调度。只有可持久化的来源与烘焙器配对时，才向文件系统下同名的 [CacheFiles](command_system/CacheFiles.java) 请求磁盘内容。

文件模块绑定实际存储范围，按成品摘要读写并校验完整性。临时文件替换前复核授权和版本。读取失败按未命中处理，保存失败仍可用内存结果。该模块不经普通文件读取路径，避免查询缓存时再次进入缓存。
