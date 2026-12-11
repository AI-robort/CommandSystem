package org.blackhuhu.commandsystem.api;

import org.blackhuhu.commandsystem.api.database.file_web.detail_file.LuaFileDetail;
import org.blackhuhu.commandsystem.auto_register.file_web.LuaFileNodeFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/** 独立检查 Lua 源码快照，不需要启动游戏或编译脚本。 */
public final class LuaFileCheck {
    private static final LuaFileNodeFactory FACTORY = new LuaFileNodeFactory();
    private static final String PATH = "scripts/main.lua";

    public static void main(String[] args) throws IOException {
        String first = "\uFEFF\timport \"z/共享 文件.lua\" as shared; -- 入口";
        String second = "  import 'a.lua' as a";
        String body = """
                -- import ignored.lua as ignored
                --[=[
                import skipped.lua as skipped
                ]=]
                local long = [==[
                import text.lua as text
                ]==]
                local short = "line\\
                import continued.lua as continued\\
                end"
                return shared.run(a, '中文')
                """;
        String input = first + "\r\n" + body + second + "\n";
        LuaFileDetail data = parse(input);
        check(FACTORY.type() == LuaFileDetail.class, "工厂类型");
        check(data.source().equals(" ".repeat(first.length()) + "\r\n" + body + " ".repeat(second.length()) + "\n"),
                "只清除 BOM 和真实导入，保留换行、行号和原文位置");
        check(data.imports().equals(Map.of("z/共享 文件.lua", "shared", "a.lua", "a")), "相对路径与别名");
        check(FACTORY.imports(data).equals(List.of("z/共享 文件.lua", "a.lua")), "按声明顺序取依赖");
        try {
            data.imports().clear();
            throw new AssertionError("别名映射不能修改");
        } catch (UnsupportedOperationException expected) {
            // 共享快照必须只读。
        }
        check(parse(input).equals(data), "内容相同的快照可复用");
        LuaFileDetail plain = parse("return 42");
        check(plain.source().equals("return 42") && FACTORY.imports(plain).isEmpty(), "无 import 的脚本");
        check(parse("import x.lua as x\nimport x.lua as x").imports().equals(Map.of("x.lua", "x")), "声明去重");

        invalid("import a.lua as m\r\nimport b.lua as m", 2);
        invalid("import a.lua as m\nimport a.lua as n", 2);
        invalid("-- 脚本\rimport a.lua as end", 2);
        invalid("import test.css as style", 1);
        invalid("import broken.lua", 1);
        try {
            FACTORY.parse(PATH, new byte[]{(byte) 0xc3, 0x28});
            throw new AssertionError("非法 UTF-8 应拒绝解析");
        } catch (IOException expected) {
            check(expected.getMessage().contains(PATH), "解码失败必须能定位文件");
        }
        System.out.println("LuaFileCheck passed");
    }

    private static LuaFileDetail parse(String source) throws IOException {
        return FACTORY.parse(PATH, source.getBytes(StandardCharsets.UTF_8));
    }

    private static void invalid(String input, int line) {
        try {
            parse(input);
            throw new AssertionError("错误声明应拒绝解析 " + input);
        } catch (IOException expected) {
            check(expected.getMessage().startsWith(PATH + ":" + line + ":"), "导入错误的文件和行号 " + expected);
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
