package launcher;

import org.spongepowered.asm.launch.MixinBootstrap;
import org.spongepowered.asm.mixin.Mixins;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.service.MixinService;

import java.io.IOException;
import java.util.Arrays;
import java.util.Set;

/** 在独立 JVM 内加载生产 Mixin。模组和 Cobalt 共用这个加载器，启动器及 FML 仍由父加载器提供。 */
public final class ProbeLoader extends ClassLoader {
    private static final Set<String> TARGETS = Set.of("org.squiddev.cobalt.LuaState",
            "org.squiddev.cobalt.LuaThread", "org.squiddev.cobalt.function.LuaInterpreter");
    private final IMixinTransformer transformer;

    private ProbeLoader(IMixinTransformer transformer) {
        super(ProbeLoader.class.getClassLoader());
        this.transformer = transformer;
    }

    @Override
    protected synchronized Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (!name.startsWith("org.squiddev.cobalt.") && !name.startsWith("cc.tweaked.cobalt.")
                && !name.startsWith("org.blackhuhu.commandsystem.")) return super.loadClass(name, resolve);
        Class<?> type = findLoadedClass(name);
        if (type == null) {
            var url = getParent().getResource(name.replace('.', '/') + ".class");
            if (url == null) throw new ClassNotFoundException(name);
            try (var stream = url.openStream()) {
                byte[] bytes = stream.readAllBytes();
                if (TARGETS.contains(name)) {
                    if (!url.toString().contains("cobalt-0.9.9.jar!/")) throw new AssertionError(url);
                    byte[] mixed = transformer.transformClassBytes(name, name, bytes);
                    if (Arrays.equals(bytes, mixed)) throw new AssertionError("No Mixin applied to " + name);
                    bytes = mixed;
                    System.out.println("MIXIN: cobalt-0.9.9.jar -> " + name);
                }
                type = defineClass(name, bytes, 0, bytes.length);
            } catch (IOException failure) {
                throw new ClassNotFoundException(name, failure);
            }
        }
        if (resolve) resolveClass(type);
        return type;
    }

    public static void main(String[] args) throws Exception {
        MixinBootstrap.init();
        Mixins.addConfiguration("commandsystem.mixins.json");
        var loader = new ProbeLoader(((ProbeService) MixinService.getService()).create());
        var thread = Thread.currentThread();
        var previous = thread.getContextClassLoader();
        thread.setContextClassLoader(loader);
        try {
            // 在测试代码启动任何工作线程之前，强制三个目标都完成转换。
            for (String name : TARGETS) loader.loadClass(name);
            var entry = loader.loadClass(args[0]).getMethod("main", String[].class);
            entry.invoke(null, (Object) Arrays.copyOfRange(args, 1, args.length));
        } finally {
            thread.setContextClassLoader(previous);
        }
    }
}
