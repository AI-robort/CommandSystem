package launcher;

import java.io.*;
import java.net.URL;
import java.util.*;
import org.spongepowered.asm.launch.MixinBootstrap;
import org.spongepowered.asm.mixin.Mixins;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.service.MixinService;

/** 仅隔离测试对象。目标的原始字节必须来自 Cobalt JAR，全部变换交给 Mixin。 */
public final class ProbeLoader extends ClassLoader {
    private final IMixinTransformer transformer;
    private final Set<String> targets = new HashSet<>(Set.of("org.squiddev.cobalt.LuaState", "org.squiddev.cobalt.LuaThread"));
    private final Set<String> transformed = new HashSet<>();

    private ProbeLoader(IMixinTransformer transformer) {
        super(ProbeLoader.class.getClassLoader());
        this.transformer = transformer;
    }
    @Override protected synchronized Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (!(name.startsWith("org.squiddev.cobalt.") || name.startsWith("cc.tweaked.cobalt.")
                || name.startsWith("org.blackhuhu.commandsystem."))) return super.loadClass(name, resolve);
        Class<?> type = findLoadedClass(name);
        if (type == null) {
            URL url = getParent().getResource(name.replace('.', '/') + ".class");
            if (url == null) throw new ClassNotFoundException(name);
            try (var stream = url.openStream()) {
                byte[] bytes = stream.readAllBytes();
                if (targets.contains(name)) {
                    if (!url.toString().contains("cobalt-0.9.9.jar!/")) throw new AssertionError(url);
                    byte[] mixed = transformer.transformClassBytes(name, name, bytes);
                    if (Arrays.equals(bytes, mixed)) throw new AssertionError("No Mixin applied to " + name);
                    bytes = mixed;
                    transformed.add(name);
                    System.out.println("MIXIN: cobalt-0.9.9.jar -> " + name);
                }
                type = defineClass(name, bytes, 0, bytes.length);
            } catch (IOException e) { throw new ClassNotFoundException(name, e); }
        }
        if (resolve) resolveClass(type);
        return type;
    }
    public static void main(String[] args) throws Exception {
        MixinBootstrap.init();
        Mixins.addConfiguration("commandsystem.mixins.json");
        var loader = new ProbeLoader(((ProbeService) MixinService.getService()).create());
        loader.targets.add("org.squiddev.cobalt.function.LuaInterpreter");
        Thread.currentThread().setContextClassLoader(loader);
        loader.loadClass("org.blackhuhu.commandsystem.subsystem.backend.lua.LuaRuntimeCheck").getMethod("main", String[].class).invoke(null, (Object) args);
        if (!loader.transformed.equals(loader.targets)) throw new AssertionError(loader.transformed);
    }
}
