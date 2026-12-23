package org.blackhuhu.commandsystem.api.database.storage;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.module.Module;

import java.util.List;

/** 当前逻辑端和注册路径下的直属子模块。每次查询返回按登记顺序排列的只读列表。 */
public interface ModuleChildren {
    /** 获取所有按类登记的直属子模块。 */
    default List<Module> children() {
        return children(Module.class);
    }

    /**
     * 先按注册类筛选，再加载匹配项。主接口决定列表元素类型，附加接口只用于筛选。
     * 同一个类须实现全部接口，包含继承的接口。未命中返回空列表，初始化失败向调用者报告。
     * 返回的实例只在所属端和当前绑定有效期间使用，不跨存档缓存。
     *
     * @throws NullPointerException 参数、数组或元素为 null
     * @throws IllegalArgumentException 任一类型不是接口
     */
    <T> List<T> children(Class<T> type, Class<?>... required);
}
