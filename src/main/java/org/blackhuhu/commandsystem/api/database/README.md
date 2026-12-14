# 文件数据库和目录

Database 启动时建立物理目录 `config/command_system/`，即使没有文件注册项也会创建。每个文件系统用 [RegisterDatabase](RegisterDatabase.java) 的 `key` 提供独立的读取前缀。项目目录本身没有统一的读取或枚举入口。

## 通过所属系统读取文件

例如选包界面注册了 `key = "CustomGuiSetting"` 和 `folder = "custom_gui_setting"`。在这个目录里新增文件或子目录后，直接用系统前缀和相对路径读取。

```java
database.readFile("CustomGuiSetting:main.html", dirty);
database.readFile("CustomGuiSetting:pages/detail/theme.css", dirty);
database.fileRoot("CustomGuiSetting").files();
```

第二个调用读取 `config/command_system/custom_gui_setting/pages/detail/theme.css`。无需注册 `pages`、`detail` 或 CSS 处理方法。`files()` 列出该系统目录内各级普通文件的相对路径。新增下属处理模块时继续沿用同一前缀。

[DatabaseRegistry](DatabaseRegistry.java) 按注册键分派读取、烘焙、监听和退订。缺少前缀、未注册来源、越出所属根或文件缺失时直接失败，不回退到整个项目目录或其他系统。文件所在的磁盘目录名不会自动成为前缀。

控制包清单由[选包系统](../sub_system/control_pack/selection/README.md)提供。页面通过 `control_pack list` 获取各包的 `pack.json` 数据。读取当前包的文件使用 `controlPack:`，绑定和端决定实际来源。

| 系统注册键 | 文件键示例 | 实际来源 |
|---|---|---|
| `CustomGuiSetting` | `CustomGuiSetting:main.html` | 客户端 `custom_gui_setting/main.html` |
| `shared` | `shared:theme.css` | 本端 `shared/theme.css` |
| `common` | `common:util.lua` | 本端 `common/util.lua` |
| `components` | `components:button.html` | 本端 `components/button.html` |
| `controlPack` | `controlPack:pages/main.html` | 当前账号选中的包，按端使用 `client/` 或 `server/` |

## 增加一个文件根

根用 [RegisterDatabase](RegisterDatabase.java) 注册。通用基类 `org.blackhuhu.commandsystem.subsystem.database.file_source.FileDatabase` 实现 [FileModule](FileModule.java)，提供无参构造、目录枚举、文件读取、监听、烘焙和下属查询。只需要原文时，注册类无需再写读取方法。

```java
@Version("1")
@RegisterDatabase(key = "CustomGuiSetting", folder = "custom_gui_setting", side = Side.CLIENT)
public final class CustomGuiSettingFiles extends FileDatabase {}
```

`database.readFile(...)` 返回 [FileSource.Snapshot](FileSource.java)。若还需要 `database.read(...)` 返回 [DataObject](../DataObject.java)，在根或下属类声明接收文件快照的 [DataGetter](DataGetter.java)。选包页保留现有的 `**/<file>` 处理方法。

- `folder` 只写本层的目录名。磁盘文件根必须拥有自己的目录，根的目录名只用于定位磁盘文件。普通业务模块可以不声明目录。
- `folders` 只在本层下面预建额外目录。控制包用 `folders = {"custom", "builtin"}` 在项目根下准备安装目录和展示副本。建目录不会产生新前缀。

以上声明决定前缀、文件位置和模块归属。只有遇到文件之间的 import 时，[文件网](../sub_system/file_web/README.md)才判断能否引用。数据库直接读文件时不检查 import 权限。

## 增加下属处理方法

同一套 [RegisterFileMethod](RegisterFileMethod.java) 用于所有文件数据库。直属项的 `parent` 填根键。孙级及以下填 `根键:直属上级键`，注册表按根内唯一的键查找上级。这个值只指定归属，不用填写文件路径。

```java
@Version("1")
@RegisterFileMethod(parent = "controlPack", key = "html", folder = "pages", side = Side.CLIENT)
public final class Html implements Module {
    // 省略 Module 生命周期方法
}

@Version("1")
@RegisterFileMethod(parent = "controlPack:html", key = "skin", folder = "themes", side = Side.CLIENT)
public final class Skin implements Module {
    @DataGetter(key = "<name>.css", side = Side.CLIENT)
    DataObject read(FileSource.Snapshot file) { /* 从快照构造数据 */ }
    // 省略 Module 生命周期方法
}
```

读取 `controlPack:pages/themes/blue.css` 时，按 `controlPack → html → skin` 初始化。目录名进入相对文件键，注册键用于选版、查找和释放。普通业务键保持原样。异步工作结束前整条调用链保持占用，空闲释放从叶到根执行。换包只使旧包的子项、文件请求和监听失效。

### 控制包的必需项

在已有的 `@RegisterFileMethod` 上加 `required = true` 即可将注册项列为所属端的必需项。默认值为 `false`。所属端直接沿用 `side`，文件入口沿用目录继承和文件类型的 `@DataGetter` 模板。父子项的必需性互不继承。这个标记不影响普通文件数据库的目录创建和读取。

服务端按各端胜出的注册声明计算[控制包使用资格](../sub_system/control_pack/selection/README.md#注册项与使用资格)。独立服也需要客户端的路径声明，但不构造客户端业务实例。

## 启动和改写目录

注册桥先按逻辑端、根键和下属键选版，再按父子关系解析 [RegistrationPath](RegistrationPath.java)。上级可以晚于下级登记。父项缺失、父项成环、目录越界、同一根内的读取模板冲突都会拒绝装配。创建目录前验证整组声明，不实例化业务类。重复初始化只补齐缺失目录，不覆盖已有内容。

普通声明继承上级的完整目录。需要改写时，在注册类内声明直接继承 `RegistrationPath` 的公开静态类，保留公开构造器 `(RegistrationPath parent, String folder)`。顶层 `rootPath()` 默认从空相对路径开始，`directory()` 在起点后追加本层 `folder`。本地目录以项目根为基准，子项改写后仍须位于其数据库目录内。动态根的子项只计算来源内的相对路径。声明中不含前缀、包名或账号。

读取、枚举、预热、监听和页面安装使用相同的胜出声明。控制包不会在 ZIP、模组资源、已选包或展示副本中按下属注解生成目录。扫描包与读取包的规则见[控制包选包契约](../sub_system/control_pack/selection/README.md)。

## 迁移已有调用

- 取消旧的 `command_system:` 前缀，不保留别名。选包页面改用 `CustomGuiSetting:main.html`，同目录下的相对 import 继续有效，磁盘文件无需移动。
- 控制包导入本地共享文件时使用 `shared:a.lua`、`common:a.lua` 和 `components:a.html`。本地能读某个文件不会自动允许控制包引用它。
- 独立 HTML 入口使用完整文件键，不自动补前缀。不会自动改写用户页面、脚本或已保存的 Lua Ref。
- 原来的两种专用下属注册注解合并为 `@RegisterFileMethod`。原配置根下需要独立前缀的模块直接注册为文件数据库。原控制包下属项使用 `parent = "controlPack"`，其包内相对路径不变。
