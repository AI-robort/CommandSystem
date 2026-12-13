package org.blackhuhu.commandsystem.auto_register.lua;

import org.blackhuhu.commandsystem.api.sub_system.lua.LuaModule;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaEvent;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_host.FlowLuaHostRegistration;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaApiHost;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaFunctionContainer;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_value.LuaValues;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.backend.lua.LuaWaitFunction;
import org.squiddev.cobalt.LuaNumber;
import org.squiddev.cobalt.LuaString;

import java.util.LinkedHashSet;
import java.util.UUID;

@Version("1.0.0")
@LuaApiHost(key = FlowLuaHostRegistration.KEY)
public final class FlowLuaHost implements FlowLuaHostRegistration {
    @Override public LuaFunctionContainer sleep(LuaModule module) {
        return new LuaWaitFunction(module, "sleep", (executor, frame, args) -> {
            if (args.count() > 2 || !(args.first() instanceof LuaNumber number)) {
                throw LuaValues.utf8Error("flow.sleep 需要非负整数和可选的时间单位");
            }
            double value = number.toDouble();
            if (value < 0 || value >= 0x1p53 || value != Math.rint(value)) {
                throw LuaValues.utf8Error("flow.sleep 时长必须为非负安全整数");
            }
            long duration = (long) value;
            if (args.count() == 1) {
                executor.schedule(frame, duration);
                return;
            }
            if (!(args.arg(2) instanceof LuaString unit) || !"ticks".equals(LuaValues.decodeUtf8(unit))) {
                throw LuaValues.utf8Error("flow.sleep 默认使用毫秒，游戏刻请指定 ticks");
            }
            // 先创建定时器，再登记唯一等待键，最后订阅完成事件。提前到期也能由原帧接收。
            var delay = executor.delay(duration);
            String key = UUID.randomUUID().toString();
            executor.suspend(frame, key);
            delay.thenRun(() -> executor.onEvent(LuaEvent.of(key, 0)));
        });
    }

    @Override public LuaFunctionContainer await(LuaModule module) {
        return new LuaWaitFunction(module, "await", (executor, frame, args) -> {
            if (args.count() == 0) throw LuaValues.utf8Error("flow.await 至少需要一个事件键");
            var keys = new LinkedHashSet<String>();
            for (int i = 1; i <= args.count(); i++) {
                if (!(args.arg(i) instanceof LuaString text)) throw LuaValues.utf8Error("事件键必须是字符串");
                String key = LuaValues.decodeUtf8(text);
                if (key.isBlank()) throw LuaValues.utf8Error("事件键不能为空白");
                keys.add(key);
            }
            executor.suspend(frame, keys.toArray(String[]::new));
        });
    }
}
