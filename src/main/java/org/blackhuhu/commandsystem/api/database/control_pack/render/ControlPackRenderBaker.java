package org.blackhuhu.commandsystem.api.database.control_pack.render;

import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackBaker;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;

/**
 * 服务端生成、客户端装载的静态渲染资源。两端通过 {@link RegisterControlPackRender}
 * 声明类型和格式版本。一个类型可以从同一包生成多份独立成品。
 * 控制包模块在包就绪及输入变化时主动提交任务，每个服务端复用独立的后台烘焙队列，
 * 同一包来源、生成器、格式、条目和输入版本只烘焙一次。服务器停止后，迟到的任务不得发布。
 *
 * <p>服务端主线程复核来源版本与接收者权限后，向获准的连接发送成品引用。
 * 客户端命中缓存时直接复用，未命中才分块补传。请求只能引用该连接获准的成品，
 * 不能通过哈希任意下载资源。重连、撤销和失去可见性均须使原授权失效。
 * 资源缓存命中本身不授予显示权限。生成器和读取器均须支持不同任务并发调用。
 */
public interface ControlPackRenderBaker {
    /** 稳定类型名与正整数格式版本。同一类型的读写双方使用同一格式。 */
    record Format(String type, int version) {}

    /**
     * 成品内容身份，由宿主生成。sha256 是完整成品字节的 SHA-256 小写十六进制摘要。
     * 查询和校验同时使用格式、摘要及字节数，包内条目名不能作为跨包缓存键。
     */
    record Asset(Format format, String sha256, long sizeBytes) {}

    /**
     * 在服务端烘焙线程发现当前包中本类型的条目。例如从
     * {@code input.data("buildings")} 枚举有外观的建筑键。没有本类内容时返回空列表。
     * 宿主单独跟踪枚举依赖，清单变化后重算增删项。条目内容依赖须在 {@link #bake} 中读取，
     * 不得把枚举结果保存在实例字段中供后续任务使用。枚举失败保留上次成功的清单。
     *
     * @param input 本次枚举的包内文件及业务快照入口
     * @return 本类型内唯一、非空白、区分大小写的条目名列表，重复或非法名称使整次枚举失败
     * @throws IOException 无法读取或校验入口
     */
    List<String> entries(ControlPackBaker.Input input) throws IOException;

    /**
     * 在服务端烘焙线程，用条目所属包的固定输入写出一份独立成品。只处理文件与只读数据，
     * 不访问实时世界、客户端渲染器或网络连接。输出流由宿主限额、校验和关闭。
     * 每个条目独立记录依赖，发布前复核清单和输入版本。失败时只丢弃该条目的临时输出，
     * 保留先前的有效版本。已移除的条目不再接受新请求，已有引用仍可取得对应的旧版本。
     *
     * <p>建筑外观只输出用于复原外表的局部坐标和方块状态等渲染信息。
     * 不下发原始结构 NBT、方块实体私有数据、脚本或整个控制包。位置、朝向和工期属于工地。
     *
     * @param entry 本次 {@link #entries} 声明的包内逻辑条目，调用方不指定包键
     * @param input 本次任务的包内文件及业务快照入口，访问记录参与失效检查
     * @param output 当前任务的临时输出，不得保留
     * @throws IOException 必要输入无效或无法生成完整成品
     */
    void bake(String entry, ControlPackBaker.Input input, OutputStream output) throws IOException;

    /** 客户端后台装载。缓存命中与网络补传完成后走同一读取方法。 */
    @FunctionalInterface
    interface Reader<T> {
        /**
         * 解码已通过传输长度与摘要校验的成品，仍需校验内容、坐标和展开规模。
         * 返回不可变的 CPU 数据，绘制资源由客户端渲染线程在帧边界创建。
         * 通过哈希校验的内容可缓存，只有仍有效的授权引用可以接收结果。
         *
         * @param asset 与当前成品流对应的已校验引用，格式必须匹配本读取器
         * @param input 由宿主负责关闭的完整成品流
         * @return 可供多个引用共享的非空只读外观
         * @throws IOException 成品格式不兼容、数据非法或超出限制
         */
        T load(Asset asset, InputStream input) throws IOException;
    }
}
