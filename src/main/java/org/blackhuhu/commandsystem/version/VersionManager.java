package org.blackhuhu.commandsystem.version;

import org.apache.maven.artifact.versioning.DefaultArtifactVersion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 由核心或注册处理器直接构造。每张表传入自己的声明 Map，扫描完成后仍从原表读取工厂。
 * 注册阶段对该表的写入统一经过此入口，构造和桥接绑定由所属模块负责。
 */
public final class VersionManager<K, T> {
    /**
     * 注册类的实现版本、来源模组、完整类名和声明。
     * 按需构造时直接登记 {@code Entry<Lazy<T>>}，传入 NeoForge 的 {@code Lazy.of(...)}。
     * 比较和替换不触发构造，使用方在扫描结束后按键调用 {@code entry.declaration().get()}。
     */
    public record Entry<T>(String implementationVersion, String provider, String member, T declaration) {}

    /** 只有 INSERTED 和 REPLACED 会改动目标表。 */
    public enum Result {
        INSERTED, REPLACED, SKIPPED_LOWER, SKIPPED_EQUAL
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(VersionManager.class);
    private final String registryPath;
    private final Map<K, Entry<T>> entries;

    /** registryPath 包含逻辑端及表路径，例如 server/backend。 */
    public VersionManager(String registryPath, Map<K, Entry<T>> entries) {
        this.registryPath = requireText(registryPath, "注册表路径");
        this.entries = Objects.requireNonNull(entries, "注册声明表");
    }

    /** 自动扫描分发前和内置编解码器独立装配时检查类级版本。正式登记仍严格校验完整条目。 */
    public static boolean hasVersion(String version, String provider, String member) {
        if (version != null && !version.isBlank()) return true;
        LOGGER.warn("跳过缺少有效 @Version 的注册类 {} ({})", member, provider);
        return false;
    }

    /** 只查询原表，不创建业务实例。 */
    public Optional<String> currentVersion(K key) {
        synchronized (entries) {
            return Optional.ofNullable(entries.get(key)).map(Entry::implementationVersion);
        }
    }

    /** 与 FML 一致，按 Maven 规则比较，例如 1.10 高于 1.9，1.0 与 1.0.0 等价。 */
    public int compare(String left, String right) {
        return new DefaultArtifactVersion(requireText(left, "版本"))
                .compareTo(new DefaultArtifactVersion(requireText(right, "版本")));
    }

    /** 原子比较并登记。低版本跳过，等价版本记录冲突并保留先登记的类，不中断扫描。 */
    public Result register(K key, Entry<T> incoming) {
        if (key == null || key instanceof String text && text.isBlank()) {
            throw new IllegalArgumentException("注册键不能为空");
        }
        if (incoming == null || incoming.declaration() == null) {
            throw new IllegalArgumentException("注册声明不能为空");
        }
        requireText(incoming.provider(), "来源模组");
        requireText(incoming.member(), "注册类");
        requireText(incoming.implementationVersion(), "实现版本");

        synchronized (entries) {
            Entry<T> current = entries.get(key);
            if (current != null) {
                int order = compare(incoming.implementationVersion(), current.implementationVersion());
                if (order < 0) {
                    return Result.SKIPPED_LOWER;
                }
                if (order == 0) {
                    LOGGER.error("注册版本冲突 [{}] key={}，保留 {} / {} @ {}，跳过 {} / {} @ {}",
                            registryPath, key, current.provider(), current.member(), current.implementationVersion(),
                            incoming.provider(), incoming.member(), incoming.implementationVersion());
                    return Result.SKIPPED_EQUAL;
                }
            }
            entries.put(key, incoming);
            return current == null ? Result.INSERTED : Result.REPLACED;
        }
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + "不能为空");
        }
        return value.strip();
    }
}
