package org.blackhuhu.commandsystem.api.database;

import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

import java.util.List;
import java.util.concurrent.CompletionStage;

/**
 * 数据库存储范围内的只读文件根视图。通过 {@link DatabaseRegistry#fileRoot} 取得。
 * 不公开物理路径或切换权限。内容读取、烘焙和监听始终使用数据库的完整文件键。
 * 每个视图只枚举所属系统的文件。普通磁盘来源的枚举包含各级子目录，不按处理方法模板过滤。
 *
 * <p>同一绑定下的视图跟随选包。切换账号、断连或关闭后，旧视图失效。
 * 控制包与普通配置分别拥有自己的根，选包变化不改变普通配置的根。客户端控制包根为
 * 服务端选包的 client/ 公开视图，服务端本地业务根为同一包的 server/。路径均省略这层目录。
 * 详情预览不属于此视图。打开、切换或关闭预览不改变此根的可用性、版本戳、文件列表或监听。
 * 根切换使旧请求、文件身份和监听失效，并置脏受影响的标记。调用方负责重新读取和确认。
 */
public interface FileRoot {
    /** 当前是否已绑定一个文件根。控制包根在未选包时为 false，不用于判断某个磁盘文件是否存在。 */
    boolean available();

    /**
     * 当前根目录的不可变版本戳，同一包切走再切回也会改变。
     * 目录内文件变更只改变各自的文件戳。跨启动缓存不能使用此戳作身份。
     */
    Stamp stamp();

    /**
     * 后台枚举该根内的普通文件，返回排序后的规范相对键只读快照。
     * 客户端控制包通过数据库异步取得服务端允许枚举的文件名，不传正文或私有条目。
     * 未选包时仅控制包根返回空列表。目录尚不存在时为空。枚举期间切换根或失去授权时异常完成。
     */
    CompletionStage<List<String>> files();
}
