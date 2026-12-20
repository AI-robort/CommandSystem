"""用临时项目验证真实钩子输入输出。不会在用户指定的保护目录里写文件。"""
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

PLUGIN = Path(__file__).resolve().parents[1]
HOOKS = json.loads((PLUGIN / "hooks/hooks.json").read_text(encoding="utf8"))["hooks"]
RULES = '''[permissions.commandsystem.filesystem.":workspace_roots"]
"src/handle/readonly" = "read"
"src/表/我的 接口" = "read"
"one.txt" = "read"
'''


class GuardTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve()
        self.config = self.root / ".codex/config.toml"
        self.config.parent.mkdir()
        self.config.write_text(RULES, encoding="utf8")
        self.protected = self.root / "src/handle/readonly"
        self.protected.mkdir(parents=True)
        self.original = self.protected / "old.txt"
        self.original.write_text("original", encoding="utf8")
        (self.root / "src/表/我的 接口").mkdir(parents=True)
        (self.root / "ok").mkdir()

    def tool(self, name, args, *, cwd=None, allow=False, kind="PreToolUse"):
        event = dict(cwd=str(cwd or self.root), hook_event_name=kind, tool_name=name, tool_input=args)
        rule, = HOOKS[kind]
        self.assertRegex(name, rule["matcher"])
        handler, = rule["hooks"]
        command = handler["commandWindows" if os.name == "nt" else "command"]
        program = (["powershell.exe", "-NoProfile", "-NonInteractive", "-Command", command]
                   if os.name == "nt" else ["/bin/sh", "-c", command])
        response = subprocess.run(program, input=json.dumps(event).encode(), capture_output=True,
                                  env=dict(os.environ, PLUGIN_ROOT=str(PLUGIN)), cwd=event["cwd"], timeout=10)
        self.assertEqual(response.returncode, 0, response.stderr)
        if allow:
            self.assertEqual(response.stdout.strip(), b"", (name, args, response.stdout))
        else:
            self.assertTrue(response.stdout.strip(), f"漏拦截 {name} {args}")
            output = json.loads(response.stdout)["hookSpecificOutput"]
            self.assertEqual(output["hookEventName"], kind)
            if kind == "PreToolUse":
                self.assertEqual(output["permissionDecision"], "deny")
                self.assertIn("拦截", output["permissionDecisionReason"])
            else:
                self.assertEqual(output["decision"]["behavior"], "deny")
        self.assertEqual(self.original.read_text(encoding="utf8"), "original")

    def patch(self, headers, **kw):
        text = "*** Begin Patch\n" + headers + "\n*** End Patch"
        self.tool("apply_patch", {"command": text}, **kw)

    def test_patch(self):
        for header in [
            "*** Update File: src/handle/readonly/old.txt",
            "*** Delete File: " + str(self.original),
            r"*** Add File: src\handle\readonly\future\fresh.java",
            "*** Update File: ok/file.txt\n*** Move to: src/表/我的 接口/New.java",
            "*** Update File: src/handle/readonly/old.txt\n*** Move to: ok/out.txt",
            "*** Add File: ok/file.txt\n+allowed\n*** Delete File: one.txt",
            "*** Delete File: ./ok/../src/handle",
        ]:
            with self.subTest(header=header):
                self.patch(header)
        self.patch("*** Update File: ../src/handle/readonly/old.txt", cwd=self.root / "ok")
        self.patch("*** Add File: src/handle/readonly_extra/new.java\n+ok", allow=True)
        self.patch("*** Add File: elsewhere/readonly/test.java", allow=True)
        self.patch("*** Add File: ok/readme.md\n+see src/handle/readonly/old.txt", allow=True)
        if os.name == "nt":
            self.patch("*** Update File: SRC/HANDLE/READONLY/Old.TXT")
            self.patch("*** Update File: one.txt:stream")

    def test_shell(self):
        for command in [
            "Set-Content -LiteralPath src/handle/readonly/old.txt -Value bad",
            "Add-Content 'src/表/我的 接口/new.txt' bad",
            "echo text > src/handle/readonly/new.txt",
            "Move-Item -LiteralPath ok/file.txt -Destination src/handle/readonly/new.txt",
            "Rename-Item -LiteralPath src -NewName other",
            "[IO.Directory]::Move('src', 'moved')",
            "[IO.Directory]::Delete('src', $true)",
            "Remove-Item -Recurse -Force src/handle",
            "Remove-Item -Recurse src/*",
            "git restore -- src/handle",
            "git reset --hard HEAD",
            """python -c "open('src/handle/readonly/old.txt','w').write('bad')" """,
            "[System.IO.File]::WriteAllText('src/handle/readonly/old.txt','bad')",
            "$p = 'src/handle/readonly/old.txt'; Set-Content $p bad",
            "$p = 'src/表/我的 接口'; Remove-Item $p -Recurse",
            "Set-Location src/handle; Remove-Item readonly -Recurse",
            "cd src/handle && echo x > readonly/file",
            "git -C src/handle restore -- readonly",
        ]:
            with self.subTest(command=command):
                self.tool("Bash", {"command": command})
        self.tool("Bash", {"workdir": "src/handle", "command": "del readonly/old.txt"})
        self.tool("Bash", {"command": "rm old.txt"}, cwd=self.protected)
        self.tool("Bash", {"command": "mv src renamed"}, kind="PermissionRequest")

    def test_allowed(self):
        for command in [
            "Get-Content -LiteralPath src/handle/readonly/old.txt",
            "Get-FileHash 'src/表/我的 接口/F.java'",
            "$p = 'src/handle/readonly/old.txt'; Get-Content $p",
            "rg --files src/handle/readonly",
            "git diff -- src/handle/readonly",
            "git stash list",
            "git clean -fd -- ok",
            "git status --short",
            "gradle --offline test",
            "Set-Content src/handle/readonly_extra/x.txt ok",
            "Move-Item -LiteralPath ok/file -Destination ok/new",
            "$base = 'src/handle'; Remove-Item $base/unprotected.txt",
            "Get-Content src/handle/readonly/old.txt | Set-Content ok/copy.txt",
            "git restore -- ok/file.txt",
        ]:
            with self.subTest(command=command):
                self.tool("Bash", {"command": command}, allow=True)

    def test_structured_tools_and_config(self):
        self.tool("mcp__filesystem__write_file", {"path": "one.txt", "content": "changed"})
        self.tool("mcp__ide__move", {"source": "ok/file.txt", "target": self.original.as_uri()})
        self.tool("mcp__filesystem__write_file", {"path": "ok/one.txt", "content": "one.txt"}, allow=True)
        self.patch("*** Add File: ok/new.txt", allow=True)
        self.config.write_text(RULES + '"ok" = "read"\n', encoding="utf8")
        self.patch("*** Add File: ok/new.txt")
        self.config.write_text("[invalid", encoding="utf8")
        self.patch("*** Add File: other/file")
        self.tool("Bash", {"command": "del one.txt"}, kind="PermissionRequest")

    def test_aliases(self):
        alias = self.root / "ok/alias.txt"
        os.link(self.original, alias)
        self.patch("*** Update File: ok/alias.txt")
        if os.name == "nt":
            directory = self.root / "ok/junction"
            subprocess.run(["cmd.exe", "/d", "/c", "mklink", "/J", str(directory), str(self.protected)],
                           check=True, capture_output=True)
        else:
            directory = self.root / "ok/junction"
            directory.symlink_to(self.protected, target_is_directory=True)
        self.patch("*** Add File: ok/junction/new.java")


if __name__ == "__main__":
    unittest.main(verbosity=2)
