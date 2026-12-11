package launcher;

import java.io.*;
import java.net.URL;
import java.util.*;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.launch.platform.container.*;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.transformer.*;
import org.spongepowered.asm.service.*;

/** 只给独立 JVM 提供 Mixin 的字节码来源和启动环境。正式模组由加载器提供。 */
public final class ProbeService extends MixinServiceAbstract implements IClassProvider, IClassBytecodeProvider {
    public String getName() { return "Standalone Cobalt probe"; }
    public boolean isValid() { return true; }
    public MixinEnvironment.Phase getInitialPhase() { return MixinEnvironment.Phase.DEFAULT; }
    public IClassProvider getClassProvider() { return this; }
    public IClassBytecodeProvider getBytecodeProvider() { return this; }
    public ITransformerProvider getTransformerProvider() { return null; }
    public IClassTracker getClassTracker() { return null; }
    public IMixinAuditTrail getAuditTrail() { return null; }
    public Collection<String> getPlatformAgents() { return List.of(); }
    public IContainerHandle getPrimaryContainer() { return new ContainerHandleVirtual("probe"); }
    public InputStream getResourceAsStream(String path) { return getClass().getClassLoader().getResourceAsStream(path); }
    public URL[] getClassPath() { return new URL[0]; }
    public Class<?> findClass(String name) throws ClassNotFoundException { return findClass(name, false); }
    public Class<?> findClass(String name, boolean init) throws ClassNotFoundException {
        return Class.forName(name, init, getClass().getClassLoader());
    }
    public Class<?> findAgentClass(String name, boolean init) throws ClassNotFoundException {
        return findClass(name, init);
    }
    public ClassNode getClassNode(String name) throws IOException, ClassNotFoundException {
        return getClassNode(name, false, 0);
    }
    public ClassNode getClassNode(String name, boolean transform) throws IOException, ClassNotFoundException {
        return getClassNode(name, transform, 0);
    }
    public ClassNode getClassNode(String name, boolean transform, int flags) throws IOException, ClassNotFoundException {
        try (InputStream stream = getResourceAsStream(name.replace('.', '/') + ".class")) {
            if (stream == null) throw new ClassNotFoundException(name);
            var node = new ClassNode();
            new ClassReader(stream).accept(node, flags);
            return node;
        }
    }
    IMixinTransformer create() {
        return getInternal(IMixinTransformerFactory.class).createTransformer();
    }
}
