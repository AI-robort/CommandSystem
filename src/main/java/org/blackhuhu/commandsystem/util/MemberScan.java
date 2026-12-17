package org.blackhuhu.commandsystem.util;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.objectweb.asm.Opcodes.ACC_BRIDGE;
import static org.objectweb.asm.Opcodes.ACC_SYNTHETIC;

/** 第二阶段只读胜出类的声明。两端及同一模块的多种注解可共用一次字节码读取。 */
public final class MemberScan {
    private final ClassLoader loader = Thread.currentThread().getContextClassLoader();
    private final Map<String, ClassNode> classes = new HashMap<>();

    public ClassNode read(String name) {
        return classes.computeIfAbsent(name, key -> {
            try (var stream = loader.getResourceAsStream(key.replace('.', '/') + ".class")) {
                if (stream == null) throw new IllegalArgumentException("找不到注册类 " + key);
                var node = new ClassNode();
                new ClassReader(stream).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                node.methods.removeIf(m -> (m.access & (ACC_SYNTHETIC | ACC_BRIDGE)) != 0);
                return node;
            } catch (IOException failure) {
                throw new IllegalArgumentException("读取注册类失败 " + key, failure);
            }
        });
    }

    public static AnnotationNode annotation(MethodNode method, String descriptor) {
        if (method.visibleAnnotations != null) {
            for (var annotation : method.visibleAnnotations) {
                if (descriptor.equals(annotation.desc)) return annotation;
            }
        }
        return null;
    }

    /** 沿类型头核对间接实现，避免在独立服务端加载客户端的业务类型。 */
    public boolean implementsType(ClassNode node, Class<?> contract) {
        String required = Type.getInternalName(contract);
        var seen = new HashSet<String>();
        for (String type : node.interfaces) {
            if (subtype(type, required, seen)) return true;
        }
        return subtype(node.superName, required, seen);
    }

    public boolean subtype(Type type, Class<?> contract) {
        return type.getSort() == Type.OBJECT && subtype(type.getInternalName(), Type.getInternalName(contract), new HashSet<>());
    }

    private boolean subtype(String name, String required, Set<String> seen) {
        if (required.equals(name)) return true;
        if (name == null || name.equals("java/lang/Object") || !seen.add(name)) return false;
        try (var stream = loader.getResourceAsStream(name + ".class")) {
            if (stream == null) return false;
            var header = new ClassReader(stream);
            for (var type : header.getInterfaces()) {
                if (subtype(type, required, seen)) return true;
            }
            return subtype(header.getSuperName(), required, seen);
        } catch (IOException failure) {
            throw new IllegalArgumentException("读取类型声明失败 " + name, failure);
        }
    }
}
