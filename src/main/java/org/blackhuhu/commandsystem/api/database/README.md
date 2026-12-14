# 注册目录和文件路径

普通模块在注册注解里用 `folder` 声明本层的单个目录名。上级已经声明的目录不用重复写。留空会沿用上级目录，无文件的业务模块也无需额外配置。

## 两级配置目录

上级通过 [RegisterCommandSystemMethod](../sub_system/command_system/RegisterCommandSystemMethod.java) 登记到 `command_system`，子项用 `parent` 引用上级的注册键。同一文件根、同一逻辑端的注册键用于选版和查找，注册顺序不影响父子关系。

```java
@Version("1")
@RegisterCommandSystemMethod(key = "ui", folder = "panels", side = Side.CLIENT)
public final class Ui implements Module {
    // 模块生命周期方法省略
}

@Version("1")
@RegisterCommandSystemMethod(key = "skin", parent = "ui", folder = "themes", side = Side.CLIENT)
public final class Skin implements Module {
    @DataGetter(key = "<name>.css", side = Side.CLIENT)
    DataObject read(FileSource.Snapshot file) { /* 处理文件快照 */ }
    // 模块生命周期方法省略
}
```

启动时会创建 `config/command_system/panels/themes/`。文件模板会匹配 `command_system:panels/themes/blue.css`。普通接收 `DataObject` 的业务方法沿用原有业务键。首次访问子项会先初始化上级，释放时从子项开始。

生成页面等本地文件时，可以通过 `AutoRegistryHandler.databaseDirectory(Side.CLIENT, CommandSystem.KEY, "skin")` 查询同一份声明。`directory()` 返回完整逻辑目录，`DatabasePaths.relative(directory, CommandSystem.KEY)` 返回相对于项目根的目录。安装示例见 [CustomGuiSettingFiles](../../auto_register/command_system/CustomGuiSettingFiles.java) 和 [GuiOpenHandler](../../dashboard/GuiOpenHandler.java)。

## 改写起点

只有需要调整继承起点的模块才需要额外声明。在注册类内部放置一个直接继承 [RegistrationPath](RegistrationPath.java) 的公开静态类，保留下面的构造器签名。注册桥只构造目录声明，业务实例继续按需加载。

```java
public static final class Directories extends RegistrationPath {
    public Directories(RegistrationPath parent, String folder) {
        super(parent, folder);
    }

    @Override public String rootPath() {
        return CommandSystem.KEY + ":shared/";
    }
}
```

在上面的 `Skin` 里加入这段声明后，目录变为 `command_system:shared/themes/`。重写只改变起点，当前项的 `folder` 仍由注册表追加。没有独立业务类的固定子目录可由所属系统的 `directories()` 声明，见 [CommandSystemImpl](../../auto_register/command_system/CommandSystemImpl.java)。

## 控制包

[ControlPackImpl](../../auto_register/control_pack/ControlPackImpl.java) 和普通配置在数据库中平级。它把文件起点重写为 `controlPack:`，仍在项目根下管理安装目录 `custom/` 和展示副本 `builtin/`。其子系统声明 `folder = "drone_selector"` 后，模板 `pages/main.html` 对应 `controlPack:drone_selector/pages/main.html`。选包时由数据库解析实际来源。启动建目录不会写入控制包、ZIP 或模组资源。
