package org.blackhuhu.commandsystem.register_list;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.modscan.ModAnnotation;
import net.neoforged.neoforge.common.util.Lazy;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.api.AutoRegistry;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.command.CommandFrame;
import org.blackhuhu.commandsystem.api.database.bridge.DataHandle;
import org.blackhuhu.commandsystem.api.database.bridge.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.RegisterFileMethod;
import org.blackhuhu.commandsystem.api.database.RegistrationPath;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.database.command_system.CacheFiles;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemFiles;
import org.blackhuhu.commandsystem.api.database.command_system.FileRegistration;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ControlPackCatalog;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ServerControlPackCatalog.Registration;
import org.blackhuhu.commandsystem.subsystem.database.DatabasePaths;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.FileSystemModule;
import org.blackhuhu.commandsystem.subsystem.database.file_source.BuildDocument;
import org.blackhuhu.commandsystem.subsystem.database.file_source.FileDatabase;
import org.blackhuhu.commandsystem.subsystem.database.file_source.GameResources;
import org.blackhuhu.commandsystem.subsystem.database.file_source.RootFiles;
import org.blackhuhu.commandsystem.subsystem.database.path.PathTree;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.version.VersionManager;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.IOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;

import static org.objectweb.asm.Opcodes.ACC_ABSTRACT;
import static org.objectweb.asm.Opcodes.ACC_BRIDGE;
import static org.objectweb.asm.Opcodes.ACC_STATIC;
import static org.objectweb.asm.Opcodes.ACC_SYNTHETIC;

/** 按端选择版本，只检查胜出类的字节码。存储类型和读取函数在首次使用时解析。 */
public final class DatabaseMethodRegister implements AutoRegistry.VersionedRegistryHandler {
    private static final String HANDLE = Type.getDescriptor(RegisterDataHandle.class);
    private static final MethodType HANDLE_TYPE = MethodType.methodType(DataHandle.class, CommandFrame.class, DataObject.class);
    private static final String GETTER = Type.getDescriptor(DataGetter.class);
    private static final String BAKE = Type.getDescriptor(Bake.class);
    private static final MethodType BAKE_TYPE = MethodType.methodType(CompletionStage.class, Cache.class);
    private static final MethodType FILE_TYPE = MethodType.methodType(DataObject.class, FileSource.Snapshot.class);
    private static final Type CHILD = Type.getType(RegisterFileMethod.class);

    private record Declaration(Side side, String parent, boolean fileRoot, boolean required) {}

    private static final class Declarations {
        final Map<String, VersionManager.Entry<Declaration>> entries = new LinkedHashMap<>();
        final VersionManager<String, Declaration> versions;

        Declarations(String path) {
            versions = new VersionManager<>(path, entries);
        }
    }

    /** 同一端的父存储和各个文件根下的子项分别选版，扫描时无需父模块先出现。 */
    private static final class Tables {
        final Declarations stores, sources;
        final Map<String, Declarations> children = new LinkedHashMap<>();
        Map<String, List<Plan>> plans;
        final String path;

        Tables(String path) {
            this.path = path;
            stores = new Declarations(path);
            sources = new Declarations(path + "/" + CommandSystemFiles.KEY);
        }

        void register(String root, String key, VersionManager.Entry<Declaration> entry) {
            var table = root == null ? (entry.declaration().fileRoot ? sources : stores)
                    : children.computeIfAbsent(root, name -> new Declarations(path + "/" + name));
            table.versions.register(key, entry);
            plans = null;
        }
    }

    private final Tables client = new Tables("client/database");
    private final Tables server = new Tables("server/database");
    // 独立服保留客户端控制包的声明，绝不把这张表装配进数据库或用于建目录。
    private final Tables clientMetadata = new Tables("client/database");

    @Override
    public void register(ModFileScanData.AnnotationData data, Dist dist, String modId, String version) {
        var values = data.annotationData();
        String key = (String) values.get("key");
        Side side = Side.valueOf(((ModAnnotation.EnumHolder) values.get("side")).value());
        String root = null;
        String parent = "";
        if (CHILD.equals(data.annotationType())) {
            String owner = (String) values.get("parent");
            if (owner == null || owner.isBlank()) throw new IllegalArgumentException("缺少文件根 " + key);
            int colon = owner.indexOf(':');
            root = colon < 0 ? owner : owner.substring(0, colon);
            if (colon >= 0) {
                parent = owner.substring(colon + 1);
                if (root.isBlank() || parent.isBlank() || parent.contains(":"))
                    throw new IllegalArgumentException("上级应为根键或根键:子项键 " + owner);
            }
        }
        boolean source = CommandSystemFiles.KEY.equals(root);
        if (source) {
            if (!parent.isEmpty() || CommandSystemFiles.KEY.equals(key))
                throw new IllegalArgumentException("非法文件系统直属键 " + key);
            root = null;
        }
        var declaration = new Declaration(side, parent, source, Boolean.TRUE.equals(values.get("required")));
        var entry = new VersionManager.Entry<>(version, modId, data.clazz().getClassName(), declaration);
        if (side != Side.SERVER) {
            if (dist == Dist.CLIENT) client.register(root, key, entry);
            else if (ControlPack.KEY.equals(root == null ? key : root)) clientMetadata.register(root, key, entry);
        }
        if (side != Side.CLIENT) server.register(root, key, entry);
    }

    /** 使用与本地读取相同的选版、父路径、签名和冲突检查。仅导出元数据，不解析模块类型。 */
    public List<Registration> controlPackRegistrations() {
        var result = new ArrayList<Registration>();
        collectControlPack(clientMetadata.sources.entries.isEmpty() && clientMetadata.children.isEmpty()
                ? client : clientMetadata, Side.CLIENT, result);
        collectControlPack(server, Side.SERVER, result);
        return List.copyOf(result);
    }

    private void collectControlPack(Tables tables, Side side, List<Registration> result) {
        var paths = new HashMap<List<String>, String>();
        for (Plan item : plans(tables).getOrDefault(ControlPack.KEY, List.of())) {
            var plan = item.select(side, paths);
            if (plan.child == null) continue;
            var templates = plan.getters.values().stream().filter(g -> FILE_TYPE.equals(g.type))
                    .map(g -> g.key.substring(ControlPack.KEY.length() + 1)).toList();
            boolean required = plan.entry.declaration().required;
            if (!templates.isEmpty()) result.add(new Registration(plan.child, side, required, templates));
            else if (required) throw new IllegalArgumentException(
                    "控制包必需项缺少文件处理模板 " + side + " / " + plan.child);
        }
    }

    public void install(Side side, DatabaseRegistryImpl registry) {
        Objects.requireNonNull(registry);
        if (Objects.requireNonNull(side) == Side.COMMON) throw new IllegalArgumentException("需要具体的运行端");
        var occupied = new HashMap<String, Map<List<String>, String>>();
        install(registry, side == Side.CLIENT ? client : server, side, occupied);
        if (side == Side.CLIENT) {
            install(registry, server, Side.COMMON, occupied);
            // 客户端在标题页也要准备集成服务端的固定目录。不会装配它的业务实例。
            for (var group : plans(server).values()) for (var plan : group)
                plan.physical.forEach(registry::registerDirectory);
        }
    }

    /** 只从选版结果生成目录，注册顺序不决定层级。两端共享的物理路径由 DatabasePaths 去重。 */
    public List<RegistrationPath> directories() {
        var result = new ArrayList<RegistrationPath>();
        for (var tables : List.of(client, server)) {
            for (var group : plans(tables).values()) for (var plan : group) result.addAll(plan.physical);
        }
        return List.copyOf(result);
    }

    /** 文件生成端与读取端使用同一个胜出项。空子键表示存储本身。 */
    public RegistrationPath directory(Side side, String root, String child) {
        if (Objects.requireNonNull(side) == Side.COMMON) throw new IllegalArgumentException("需要具体的运行端");
        var group = plans(side == Side.CLIENT ? client : server).get(root);
        if (group != null) {
            if (child.isEmpty()) return group.getFirst().directory;
            for (Plan plan : group) if (child.equals(plan.child)) return plan.directory;
        }
        throw new IllegalArgumentException("未登记的目录 " + root + " / " + child);
    }

    /** 按父到子的顺序生成同一份目录和文件模板，供启动建目录和后续装配共用。 */
    private synchronized Map<String, List<Plan>> plans(Tables tables) {
        if (tables.plans != null) return tables.plans;
        var entries = new LinkedHashMap<>(tables.stores.entries);
        tables.sources.entries.forEach((key, entry) -> {
            if (entries.putIfAbsent(key, entry) != null)
                throw new IllegalArgumentException("数据库和文件来源前缀冲突 " + key);
        });
        for (String root : tables.children.keySet()) {
            if (!tables.sources.entries.containsKey(root)) throw new IllegalArgumentException("未登记的文件根 " + root);
        }
        var result = new LinkedHashMap<String, List<Plan>>();
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        entries.forEach((root, entry) -> {
            var children = tables.children.get(root);
            var group = new ArrayList<Plan>();
            Plan first = scan(loader, tables == server, root, null, entry, children == null ? null : FileDatabase.class, null, "");
            group.add(first);
            String base = DatabasePaths.relative(first.directory);
            if (children != null) {
                var branches = new LinkedHashMap<String, List<String>>();
                children.entries.forEach((key, child) -> {
                    String parent = child.declaration().parent;
                    if (!parent.isEmpty() && !children.entries.containsKey(parent))
                        throw new IllegalArgumentException("找不到上级注册项 " + root + ":" + parent + " / " + key);
                    branches.computeIfAbsent(parent, ignored -> new ArrayList<>()).add(key);
                });
                for (int i = 0; i < group.size(); i++) {
                    Plan parent = group.get(i);
                    for (String key : branches.getOrDefault(parent.child == null ? "" : parent.child, List.of())) {
                        group.add(scan(loader, tables == server, root, key, children.entries.get(key), Module.class, parent.directory, base));
                    }
                }
                if (group.size() != children.entries.size() + 1)
                    throw new IllegalArgumentException("文件模块注册关系成环 " + root);
            }
            result.put(root, List.copyOf(group));
        });
        validateOwners(result);
        return tables.plans = result;
    }

    /** 不同系统不能通过重写起点共享同一文件夹或嵌套占用对方的目录。 */
    private static void validateOwners(Map<String, List<Plan>> result) {
        var owners = new TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER);
        result.forEach((key, group) -> {
            for (var plan : group) for (var directory : plan.physical) {
                String path = DatabasePaths.relative(directory);
                if (path.isEmpty()) continue;
                var previous = owners.putIfAbsent(path, key);
                if (previous != null && !previous.equals(key)) throw conflict(previous, key, path);
            }
        });
        owners.forEach((path, key) -> {
            for (int i = path.indexOf('/'); i < path.length() - 1; i = path.indexOf('/', i + 1)) {
                String other = owners.get(path.substring(0, i + 1));
                if (other != null && !other.equals(key)) throw conflict(other, key, path);
            }
        });
    }

    private static IllegalArgumentException conflict(String a, String b, String path) {
        return new IllegalArgumentException("注册目录冲突 " + a + " / " + b + " / " + path);
    }

    /** 每个根先合并检查父子声明，再发布整组。请求桩只使用 COMMON 方法。 */
    private void install(DatabaseRegistryImpl registry, Tables tables, Side target,
                         Map<String, Map<List<String>, String>> occupied) {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        plans(tables).forEach((root, group) -> {
            var paths = occupied.computeIfAbsent(root, ignored -> new HashMap<>());
            var selected = group.stream().map(plan -> plan.select(target, paths)).toList();
            for (Plan plan : selected) plan.publish(registry, loader, root, target);
        });
    }

    private Plan scan(ClassLoader loader, boolean serverTable, String root, String child, VersionManager.Entry<Declaration> entry,
                      Class<?> required, RegistrationPath parent, String base) {
        String path = entry.member().replace('.', '/') + ".class";
        try (var stream = loader.getResourceAsStream(path)) {
            if (root.isBlank() || root.indexOf(':') >= 0 || child != null && (child.isBlank() || child.indexOf(':') >= 0)) {
                throw new IllegalArgumentException("存储键和子模块键不能含冒号");
            }
            if (stream == null) throw new IOException("找不到存储类 " + path);
            var node = new ClassNode();
            new ClassReader(stream).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            var declaration = entry.declaration();
            var directory = child != null || declaration.fileRoot
                    ? directory(loader, node, parent == null ? new RegistrationPath(null, "") : parent)
                    : new RegistrationPath(null, "");
            boolean virtual = ControlPack.KEY.equals(root) || GameResources.source(root);
            boolean fileDatabase = child == null && implementsType(loader, Type.getInternalName(FileDatabase.class),
                    node.superName, new HashSet<>());
            if (child == null && CommandSystemFiles.KEY.equals(root)) {
                required = FileSystemModule.class;
            } else if (child == null && !declaration.fileRoot &&
                    implementsType(loader, Type.getInternalName(FileSource.class), node.interfaces, node.superName, new HashSet<>())) {
                throw new IllegalArgumentException("文件来源须使用 RegisterFileMethod " + root);
            }
            boolean cache = declaration.fileRoot && CacheFiles.KEY.equals(root);
            if (declaration.fileRoot && !fileDatabase) required = cache ? CacheFiles.class : FileSource.class;
            boolean build = declaration.fileRoot && Build.KEY.equals(root)
                    || ControlPack.KEY.equals(root) && Build.KEY.equals(child);
            if (build) {
                if (fileDatabase || !declaration.parent.isEmpty() || !directory.directory().isEmpty()
                        || !directory.directories().isEmpty() || declaration.required
                        || implementsType(loader, Type.getInternalName(FileSource.class),
                        node.interfaces, node.superName, new HashSet<>())) {
                    throw new IllegalArgumentException("构建配置只属于当前根，不能声明目录、选包要求或读取前缀");
                }
                required = BuildDocument.class;
            }
            if (cache && implementsType(loader, Type.getInternalName(FileSource.class),
                    node.interfaces, node.superName, new HashSet<>())) {
                throw new IllegalArgumentException("缓存不能作为文件来源");
            }
            boolean diskRoot = fileDatabase && !virtual;
            String location = DatabasePaths.relative(directory);
            if (diskRoot && location.isEmpty())
                throw new IllegalArgumentException("磁盘文件来源必须声明独立目录 " + root);
            if (child == null && virtual && !location.isEmpty())
                throw new IllegalArgumentException("动态文件根不接受固定目录 " + root);
            if (child != null && !location.startsWith(base)) {
                throw new IllegalArgumentException("下属目录越出文件根 " + root + " / " + location);
            }
            // 磁盘根自身的目录只参与定位。子项的文件模板只需要根内相对路径。
            String relative = child == null ? "" : location.substring(base.length());
            var physical = physicalDirectories(root, child, directory, location, virtual, cache);
            var getters = declarations(node, root, declaration.side, relative, serverTable);
            if ((build || cache) && !getters.isEmpty()) throw new IllegalArgumentException("内部文件项不能导出读取入口");
            // 子模块只接收快照，文件能力由父根提供。独立存储仍需自行实现 FileSource。
            if (required == null && getters.values().stream().anyMatch(getter -> FILE_TYPE.equals(getter.type))) {
                required = FileSource.class;
            }
            if (required != null && !fileDatabase && !implementsType(loader, Type.getInternalName(required),
                    node.interfaces, node.superName, new HashSet<>())) {
                throw new IllegalArgumentException("注册类须实现 " + required.getSimpleName());
            }
            var handles = handleMethods(node);
            if (!handles.isEmpty() && (child != null || declaration.fileRoot || CommandSystemFiles.KEY.equals(root)
                    || !implementsType(loader, Type.getInternalName(Module.class), node.interfaces, node.superName, new HashSet<>()))) {
                throw new IllegalArgumentException("句柄签发方法需要普通数据库存储 " + root);
            }
            return new Plan(child, entry, directory, physical, diskRoot, getters, handles);
        } catch (IOException | ReflectiveOperationException | RuntimeException failure) {
            throw new IllegalArgumentException("装配数据库模块失败 " + root + " / " + entry.member(), failure);
        }
    }

    private static List<RegistrationPath> physicalDirectories(String root, String child, RegistrationPath directory,
                                                               String location, boolean virtual, boolean cache) {
        if (virtual && child != null && !directory.directories().isEmpty())
            throw new IllegalArgumentException("动态文件根的子项不能创建目录 " + root + ":" + child);
        if (cache && !location.equals(CacheFiles.KEY + "/")) throw new IllegalArgumentException("缓存目录无效");
        var pending = new java.util.ArrayDeque<RegistrationPath>();
        if (!virtual && !location.isEmpty()) pending.add(directory);
        else pending.addAll(directory.directories());
        var physical = new ArrayList<RegistrationPath>();
        var visited = new HashSet<RegistrationPath>();
        while (!pending.isEmpty()) {
            var disk = pending.removeFirst();
            if (!visited.add(disk)) throw new IllegalArgumentException("目录声明重复或成环 " + root);
            String path = DatabasePaths.relative(disk);
            if (path.isEmpty() || !path.startsWith(location)) throw new IllegalArgumentException("附属目录越界 " + root);
            String first = path.substring(0, path.indexOf('/'));
            boolean packFolder = ControlPack.KEY.equals(root) &&
                    (first.equals(ControlPackCatalog.CUSTOM_ROOT) || first.equals(ControlPackCatalog.BUILTIN_ROOT));
            if (first.equalsIgnoreCase(CommandSystemFiles.KEY) || RootFiles.reservedFolder(first) && !packFolder && !cache)
                throw new IllegalArgumentException("模块目录与项目根或保留目录冲突 " + path);
            physical.add(disk);
            for (var nested : disk.directories()) {
                String sub = DatabasePaths.relative(nested);
                if (!sub.startsWith(path) || sub.equals(path))
                    throw new IllegalArgumentException("附属目录越出父级 " + path);
                pending.add(nested);
            }
        }
        return List.copyOf(physical);
    }

    /** 只加载独立的目录声明。独立服核对包结构时无需解析客户端业务类。 */
    private static RegistrationPath directory(ClassLoader loader, ClassNode owner, RegistrationPath parent)
            throws IOException, ReflectiveOperationException {
        String provider = null;
        for (var inner : owner.innerClasses) {
            if (!owner.name.equals(inner.outerName) || (inner.access & ACC_STATIC) == 0) continue;
            if (!implementsType(loader, Type.getInternalName(FileRegistration.class), inner.name, new HashSet<>())) continue;
            if (provider != null) throw new IllegalArgumentException("一个注册类只能有一份目录声明");
            provider = inner.name.replace('/', '.');
        }
        if (provider == null) return new RegistrationPath(parent, "");
        return Objects.requireNonNull(Class.forName(provider, false, loader).asSubclass(FileRegistration.class)
                .getConstructor().newInstance().directory(parent), "目录声明为空");
    }

    private static Map<String, String> handleMethods(ClassNode node) {
        Map<String, String> methods = new LinkedHashMap<>();
        for (var method : node.methods) {
            if (method.visibleAnnotations == null || (method.access & (ACC_SYNTHETIC | ACC_BRIDGE)) != 0) continue;
            for (var annotation : method.visibleAnnotations) {
                if (!HANDLE.equals(annotation.desc)) continue;
                if (!matches(method, HANDLE_TYPE, DataHandle.class) || annotation.values == null
                        || annotation.values.size() != 2 || !"key".equals(annotation.values.getFirst())
                        || !(annotation.values.getLast() instanceof String key) || key.isBlank() || key.contains(":")
                        || methods.putIfAbsent(key, method.name) != null) {
                    throw new IllegalArgumentException("句柄键重复或签发方法无效 " + node.name + "." + method.name);
                }
            }
        }
        return methods;
    }

    private static void bindHandle(DatabaseRegistryImpl registry, Lazy<Class<? extends Module>> owner,
                                   String key, String name) {
        var method = Lazy.of(() -> {
            var type = owner.get();
            try {
                return MethodHandles.privateLookupIn(type, MethodHandles.lookup()).findVirtual(type, name, HANDLE_TYPE);
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("无法解析句柄签发方法 " + key, failure);
            }
        });
        registry.registerDataHandle(key, (storage, frame, request) -> {
            try {
                return (DataHandle) method.get().invoke(storage, frame, request);
            } catch (RuntimeException | Error failure) {
                throw failure;
            } catch (Throwable failure) {
                throw new CompletionException(failure);
            }
        });
    }

    private record Plan(String child, VersionManager.Entry<Declaration> entry, RegistrationPath directory,
                        List<RegistrationPath> physical, boolean diskRoot, Map<List<String>, Getter> getters,
                        Map<String, String> handles) {
        Plan select(Side target, Map<List<String>, String> paths) {
            var selected = new LinkedHashMap<List<String>, Getter>();
            getters.forEach((shape, getter) -> {
                if (getter.side != target && !(target == Side.SERVER && getter.side == Side.COMMON)) return;
                String owner = entry.member() + " / " + getter.key;
                String previous = paths.putIfAbsent(shape, owner);
                if (previous != null) throw new IllegalArgumentException("读取路径冲突 " + previous + " / " + owner);
                selected.put(shape, getter);
            });
            return new Plan(child, entry, directory, physical, diskRoot, selected, handles);
        }

        void publish(DatabaseRegistryImpl registry, ClassLoader loader, String root, Side target) {
            // 客户端只登记远端请求桩，不能留下服务端类型提供方或方法句柄。
            if (target == Side.COMMON) {
                for (Getter getter : getters.values()) registry.registerProxy(getter.key, getter.watch);
                return;
            }
            String member = entry.member();
            physical.forEach(registry::registerDirectory);
            Lazy<Class<? extends Module>> type = Lazy.of(() -> resolve(member, loader));
            if (child == null) {
                if (entry.declaration().fileRoot) registry.registerFileSource(root, type::get);
                else registry.registerDatabaseMethod(root, type::get);
                if (diskRoot) registry.registerFileRoot(root, directory);
            } else {
                registry.registerFileModule(root, child, entry.declaration().parent, type::get,
                        getters.values().stream().map(Getter::key).toList());
            }
            handles.forEach((key, name) -> bindHandle(registry, type, root + ":" + key, name));
            String provider = entry.provider() + "@" + entry.implementationVersion() + "/" + member;
            for (Getter getter : getters.values()) {
                getter.bind(registry, type, provider);
                if (getter.side == Side.COMMON) registry.exposeCommon(getter.key);
            }
        }
    }

    /** 只读类型层次的类头，支持间接实现，不解析或初始化实现类。 */
    private static boolean implementsType(ClassLoader loader, String required, Iterable<String> interfaces,
                                          String parent, Set<String> seen) throws IOException {
        for (String type : interfaces) {
            if (implementsType(loader, required, type, seen)) return true;
        }
        return implementsType(loader, required, parent, seen);
    }

    private static boolean implementsType(ClassLoader loader, String required, String type, Set<String> seen)
            throws IOException {
        if (type == null || type.startsWith("java/") || !seen.add(type)) return false;
        if (type.equals(required)) return true;
        try (var stream = loader.getResourceAsStream(type + ".class")) {
            if (stream == null) return false;
            var header = new ClassReader(stream);
            return implementsType(loader, required, List.of(header.getInterfaces()), header.getSuperName(), seen);
        }
    }

    private static Class<? extends Module> resolve(String name, ClassLoader loader) {
        try {
            return Class.forName(name, false, loader).asSubclass(Module.class);
        } catch (ClassNotFoundException | ClassCastException failure) {
            throw new IllegalStateException("无法解析数据库存储类型 " + name, failure);
        }
    }

    /** 先完成整类校验，再登记存储和入口，避免无效方法留下半套声明。 */
    private Map<List<String>, Getter> declarations(ClassNode node, String moduleKey, Side storageSide, String folder, boolean serverTable) {
        if ((node.access & ACC_ABSTRACT) != 0 || node.methods.stream()
                .noneMatch(method -> method.name.equals("<init>") && method.desc.equals("()V"))) {
            throw new IllegalArgumentException("存储须为具有无参构造器的具体类");
        }
        Map<List<String>, Getter> getters = new LinkedHashMap<>();
        for (MethodNode method : node.methods) {
            if (method.visibleAnnotations == null || (method.access & (ACC_SYNTHETIC | ACC_BRIDGE)) != 0) continue;
            AnnotationNode declaration = null;
            Baking bake = Baking.NONE;
            for (var annotation : method.visibleAnnotations) {
                if (GETTER.equals(annotation.desc)) declaration = annotation;
                if (BAKE.equals(annotation.desc)) bake = Baking.parse(annotation, method.name);
            }
            if (declaration == null) {
                if (bake.enabled && !matches(method, BAKE_TYPE, Void.class)) {
                    throw new IllegalArgumentException("无效的烘焙声明 " + method.name + method.desc);
                }
                continue;
            }
            Getter getter = Getter.parse(moduleKey, method, declaration, bake, folder);
            if (!getter.allowedOn(storageSide)) {
                throw new IllegalArgumentException("读取方法与存储类归属端不兼容 " + method.name);
            }
            if (serverTable != (getter.side != Side.CLIENT)) continue;
            var shape = PathTree.shape(getter.key.substring(moduleKey.length() + 1));
            Getter previous = getters.putIfAbsent(shape, getter);
            if (previous != null) {
                throw new IllegalArgumentException("读取路径冲突 " + previous.key + " / " + getter.key);
            }
        }
        return getters;
    }

    /** 仅比对擦除后的描述符无法拒绝原始 CompletionStage 或错误的泛型实参。 */
    private static boolean matches(MethodNode method, MethodType type, Class<?> result) {
        String descriptor = type.descriptorString();
        if ((method.access & (ACC_STATIC | ACC_ABSTRACT)) != 0 || !descriptor.equals(method.desc)) return false;
        if (type.returnType() != CompletionStage.class) {
            return method.signature == null || descriptor.equals(method.signature);
        }
        String signature = descriptor.substring(0, descriptor.length() - 1) + "<" + result.descriptorString() + ">;";
        return signature.equals(method.signature);
    }

    /** ASM 只提供显式填写的属性，省略的值沿用 Bake 的默认值。 */
    private record Baking(boolean enabled, boolean preload, boolean persistent, int version) {
        static final Baking NONE = new Baking(false, false, false, 1);

        static Baking parse(AnnotationNode annotation, String method) {
            boolean preload = true;
            boolean persistent = true;
            int version = 1;
            for (int i = 0; annotation.values != null && i < annotation.values.size(); i += 2) {
                Object value = annotation.values.get(i + 1);
                switch ((String) annotation.values.get(i)) {
                    case "preload" -> preload = (boolean) value;
                    case "persistent" -> persistent = (boolean) value;
                    case "version" -> version = (int) value;
                }
            }
            if (version <= 0) throw new IllegalArgumentException("烘焙版本须为正整数 " + method);
            return new Baking(true, preload, persistent, version);
        }
    }

    private record Getter(String key, String name, Side side, boolean watch, MethodType type, Baking bake) {
        static Getter parse(String moduleKey, MethodNode method, AnnotationNode annotation, Baking bake, String folder) {
            String key = null;
            Side side = null;
            for (int i = 0; i < annotation.values.size(); i += 2) {
                Object value = annotation.values.get(i + 1);
                switch ((String) annotation.values.get(i)) {
                    case "key" -> key = (String) value;
                    case "side" -> side = Side.valueOf(((String[]) value)[1]);
                    default -> throw new IllegalArgumentException("未知的读取声明属性 " + annotation.values.get(i));
                }
            }
            if (key == null || key.isBlank() || side == null) {
                throw new IllegalArgumentException("缺少读取键或归属端 " + method.name);
            }
            if (matches(method, FILE_TYPE, DataObject.class)) {
                if (side == Side.COMMON) {
                    throw new IllegalArgumentException("文件处理方法只能在本端读取 " + method.name);
                }
                return new Getter(moduleKey + ":" + folder + key, method.name, side, false, FILE_TYPE, bake);
            }
            if (bake.enabled) throw new IllegalArgumentException("普通读取方法不能声明烘焙 " + method.name);
            boolean watch = Type.getArgumentCount(method.desc) == 2;
            boolean async = Type.getReturnType(method.desc).equals(Type.getType(CompletionStage.class));
            var type = MethodType.methodType(async ? CompletionStage.class : DataObject.class, DataObject.class);
            if (watch) type = type.appendParameterTypes(DirtyMarkTransfer.class);
            if (!matches(method, type, DataObject.class)) {
                throw new IllegalArgumentException("无效的数据获取声明 " + method.name + method.desc);
            }
            return new Getter(moduleKey + ":" + key, method.name, side, watch, type, bake);
        }

        boolean allowedOn(Side storageSide) {
            return switch (storageSide) {
                case CLIENT -> side == Side.CLIENT;
                case SERVER -> side != Side.CLIENT;
                case COMMON -> true;
            };
        }

        void bind(DatabaseRegistryImpl registry, Lazy<Class<? extends Module>> owner, String provider) {
            Lazy<MethodHandle> method = Lazy.of(() -> {
                var storage = owner.get();
                try {
                    return MethodHandles.privateLookupIn(storage, MethodHandles.lookup()).findVirtual(storage, name, type);
                } catch (ReflectiveOperationException failure) {
                    throw new IllegalStateException("无法解析数据库读取方法 " + key + " / " + name, failure);
                }
            });
            if (FILE_TYPE.equals(type)) {
                registry.registerFileProcessor(key, bake.enabled, bake.preload, bake.persistent,
                        bake.version, provider, (storage, file) -> call(method.get(), storage, file, null));
            } else if (type.returnType() == CompletionStage.class) {
                if (watch) registry.registerAsyncDataGetter(key, (s, a, d) -> call(method.get(), s, a, d));
                else registry.registerAsyncDataGetter(key, (s, a) -> call(method.get(), s, a, null));
            } else {
                if (watch) registry.registerDataGetter(key, (s, a, d) -> call(method.get(), s, a, d));
                else registry.registerDataGetter(key, (s, a) -> call(method.get(), s, a, null));
            }
        }

        /** 只捕获未绑定的方法句柄。接收实例由注册表在每次读取时选择。 */
        @SuppressWarnings("unchecked")
        private <R> R call(MethodHandle method, Module storage, Object args, DirtyMarkTransfer dirty) {
            try {
                return (R) (watch ? method.invoke(storage, args, dirty) : method.invoke(storage, args));
            } catch (RuntimeException | Error failure) {
                throw failure;
            } catch (Throwable failure) {
                throw new CompletionException(failure);
            }
        }
    }
}
