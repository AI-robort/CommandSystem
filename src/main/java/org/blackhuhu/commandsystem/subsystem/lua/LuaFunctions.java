package org.blackhuhu.commandsystem.subsystem.lua;

import net.neoforged.neoforge.common.util.Lazy;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.LuaFunction;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.register_list.LuaFunctionRegister;
import org.blackhuhu.commandsystem.util.Side;
import org.jetbrains.annotations.ApiStatus;

import java.lang.invoke.MethodHandle;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/** 本端运行期的函数绑定。组内方法共用一个宿主实例，解析函数时不执行方法体。 */
@ApiStatus.Internal
public final class LuaFunctions {
    private final Map<String, Lazy<LuaFunction>> functions = new HashMap<>();

    public LuaFunctions(Side side) {
        var groups = new IdentityHashMap<Supplier<?>, Lazy<?>>();
        LuaFunctionRegister.selected(side).forEach((key, entry) -> {
            var group = groups.computeIfAbsent(entry.factory(), factory -> Lazy.of(factory::get));
            functions.put(key, Lazy.of(() -> bind(entry.method().bindTo(group.get()))));
        });
    }

    public boolean has(String name) { return functions.containsKey(name); }

    Map<String, Supplier<LuaFunction>> bindings() { return Map.copyOf(functions); }

    public Optional<LuaFunction> resolve(String name) {
        var function = functions.get(name);
        return function == null ? Optional.empty() : Optional.of(function.get());
    }

    @SuppressWarnings("unchecked")
    private static LuaFunction bind(MethodHandle target) {
        return args -> {
            try {
                return (CompletionStage<List<ValueContainer>>) target.invoke(List.copyOf(args));
            } catch (RuntimeException | Error failure) {
                throw failure;
            } catch (Throwable failure) {
                return CompletableFuture.failedStage(failure);
            }
        };
    }
}
