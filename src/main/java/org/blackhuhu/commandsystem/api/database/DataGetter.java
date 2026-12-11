package org.blackhuhu.commandsystem.api.database;

import org.blackhuhu.commandsystem.util.Side;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * {@link RegisterDatabase} 类中的只读入口，随所属类选择版本。
 * 实例方法接收 DataObject，返回 DataObject 或 CompletionStage&lt;DataObject&gt;。
 * 服务端账户数据方法使用 {@code (DataObject accountTable, DataObject args)}。
 * 首参由宿主按本次调用的有效绑定从服务端库读取并注入，缺少绑定或账户表时拒绝执行。
 * 客户端只能提交第二个参数。方法仅返回获准读取的字段，禁止将整张账户表自动同步给客户端。
 * 与账户无关的读取仅接收业务参数。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface DataGetter {
    /** 完整的数据获取键，例如 role.health。 */
    String key();

    /**
     * 客户端类只能声明 {@link Side#CLIENT}。服务端类可声明 {@link Side#SERVER} 供本端读取，
     * 或声明 {@link Side#COMMON} 保留服务端实现并在客户端登记只读请求桩。
     * 与所属类归属端不兼容的组合在注册时拒绝。
     */
    Side side();
}
