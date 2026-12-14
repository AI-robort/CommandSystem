package org.blackhuhu.commandsystem.subsystem.database.file_source;

import org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ServerControlPackCatalog.Eligibility;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ServerControlPackCatalog.Registration;
import org.blackhuhu.commandsystem.subsystem.database.path.PathTree;
import org.blackhuhu.commandsystem.util.Side;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 每轮扫描只编译一次声明。使用数据库实际匹配顺序，一个文件只能满足一个注册项。 */
final class PackRules {
    private static final class Entries {
        final PathTree<String> paths = new PathTree<>();
        final Set<String> keys = new HashSet<>();
        final Set<String> required = new HashSet<>();

        void add(Registration registration) {
            if (!keys.add(registration.key()) || registration.templates().isEmpty())
                throw new IllegalArgumentException("控制包注册项重复或缺少模板 " + registration.key());
            if (registration.required()) required.add(registration.key());
            for (String template : registration.templates()) paths.register(template, registration.key(), false);
        }

        Result check(List<String> files) {
            var missing = new HashSet<>(required);
            boolean found = false;
            for (String file : files) {
                var match = paths.find(file);
                if (match == null) continue;
                found = true;
                missing.remove(match.value());
                if (missing.isEmpty()) break;
            }
            return new Result(found, Set.copyOf(missing));
        }
    }

    private record Result(boolean found, Set<String> missing) {
        boolean complete() { return found && missing.isEmpty(); }
    }

    private final Entries client = new Entries();
    private final Entries server = new Entries();

    PackRules(List<Registration> registrations) {
        for (var registration : registrations) {
            if (registration.side() == Side.COMMON) throw new IllegalArgumentException("共用项须按端展开");
            (registration.side() == Side.CLIENT ? client : server).add(registration);
        }
    }

    Eligibility check(List<String> clientFiles, List<String> serverFiles) {
        var front = client.check(clientFiles);
        var back = server.check(serverFiles);
        return new Eligibility(front.found, back.found, front.missing, back.missing,
                front.complete() && back.complete(), back.complete());
    }
}
