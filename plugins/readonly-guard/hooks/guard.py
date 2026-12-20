"""Codex 写入前检查。路径与项目沙箱共用 .codex/config.toml。"""
from fnmatch import fnmatch
import json
from itertools import chain
import os
from pathlib import Path
import re
import sys
from urllib.parse import unquote, urlsplit

PROFILE = "commandsystem"
HEADER = re.compile(r"^\*\*\* (?:Add File|Update File|Delete File|Move to):\s*(.+)$")
SHELL = {"bash", "exec_command", "shell_command", "shell", "powershell"}
READ = re.compile(
    r"(?ix)^\s*(?:get-content|get-item|get-childitem|get-filehash|get-acl|test-path|"
    r"resolve-path|select-string|select-object|where-object|sort-object|measure-object|"
    r"write-output|cat|type|ls|dir|pwd|head|tail|stat|wc|grep|rg|"
    r"git\s+(?:diff|status|log|show|ls-files|blame|grep))(?=\s|$)"
)
TREE_CHANGE = re.compile(
    r"(?i)\b(?:remove-item|move-item|rename-item|clear-content|del|erase|rm|rmdir|rd|mv|move|ren|"
    r"rename|renames|replace|delete|remove|unlink|rmtree|robocopy|rsync|git\s+(?:restore|checkout|clean|reset|rm|mv))\b"
)
GIT_TREE = re.compile(
    r"(?i)\bgit(?:\.exe)?\s+(?:reset\s+--hard|switch|pull|merge|rebase|revert|cherry-pick|"
    r"stash(?!\s+(?:list|show)\b)|clean\s+-[a-z]*f[a-z]*d[a-z]*\s*$|checkout(?![^\n;]*\s--\s))\b"
)
TOKENS = re.compile(r"""'([^'\n]+)'|"([^"\n]+)"|([^\s'"=,;|&<>(){}\[\]]+)""")
ASSIGN = re.compile(r"""\s*\$?(\w+)\s*=\s*(?:'([^']*)'|"([^"]*)"|([^\s;]+))\s*""")
VARIABLE = re.compile(r"\$\{(\w+)\}|\$(\w+)|%(\w+)%")
CHANGE_DIR = re.compile(r"(?i)^\s*(?:cd|chdir|set-location|push-location|pushd)\s+(?:-(?:literal)?path\s+)?")
GIT_DIR = re.compile(r"(?i)^\s*git(?:\.exe)?\s+-C\s+")


def configuration(cwd):
    import tomllib
    for root in (cwd, *cwd.parents):
        config = root / ".codex" / "config.toml"
        if not config.is_file():
            if (root / ".git").exists():
                return
            continue
        with config.open("rb") as src:
            profile = tomllib.load(src).get("permissions", {}).get(PROFILE)
        if profile is None:
            continue
        entries = profile["filesystem"][":workspace_roots"]
        for value, mode in entries.items():
            if mode not in ("read", "deny"):
                continue
            name = value.replace("\\", "/")
            if Path(name).is_absolute() or ".." in name.split("/") or re.search(r"[*?\[\]]", name):
                raise ValueError("只读目录必须使用项目内的明确相对路径")
            yield root / name
        if (root / ".git").exists():
            return


def native(value):
    value = value.strip().strip("'\"").replace("\\", "/")
    value = re.sub(r"(?i)^(?:Microsoft\.PowerShell\.Core/)?FileSystem::", "", value)
    if value.lower().startswith("file://"):
        value = unquote(urlsplit(value).path)
        if re.match(r"^/[A-Za-z]:", value):
            value = value[1:]
    if value.startswith("//?/"):
        value = value[4:]
    if os.name == "nt":
        if value.startswith("//"):
            raise ValueError("不能核验远程共享路径")
        # 保留盘符，NTFS 备用数据流与宿主文件受同一条规则保护。
        drive, tail = os.path.splitdrive(value)
        value = drive + tail.split(":", 1)[0]
        value = "/".join(p if p in (".", "..") else p.rstrip(" .") for p in value.split("/"))
    return value


def variants(path):
    absolute = Path(os.path.abspath(path))
    yield absolute
    resolved = absolute.resolve(strict=False)
    if resolved != absolute:
        yield resolved


def paths_in(value):
    if isinstance(value, str):
        yield value
    elif isinstance(value, list):
        for item in value:
            yield from paths_in(item)
    elif isinstance(value, dict):
        for field, item in value.items():
            if field.lower() not in ("content", "text", "newtext", "oldtext", "description"):
                yield from paths_in(item)


def linked_target(path, rules):
    # 只在目标确有多个硬链接时遍历保护目录。普通检查不扫描目录树。
    if not path.is_file() or path.stat().st_nlink < 2:
        return None
    for rule in rules:
        files = rule.rglob("*") if rule.is_dir() else (rule,)
        if any(item.is_file() and path.samefile(item) for item in files):
            return rule
    return None


def shell_paths(command):
    # 文件系统权限负责动态计算的路径。钩子还检查引号内的参数、重定向和脚本中的字面路径。
    for match in TOKENS.finditer(command):
        arg = next(s for s in match.groups() if s is not None)
        yield arg
        if match[1] or match[2]:
            for part in TOKENS.finditer(arg):
                yield next(s for s in part.groups() if s is not None)


def blocked(event):
    cwd = Path(event["cwd"]).resolve()
    rules = tuple(configuration(cwd))
    if not rules:
        return None
    args = event.get("tool_input", {})
    name = event["tool_name"].lower()
    command = args if isinstance(args, str) else args.get("command", args.get("patch", ""))
    bases = {cwd}
    if isinstance(args, dict):
        for key in ("workdir", "cwd", "working_directory"):
            if args.get(key):
                bases.add(cwd / native(args[key]))
    targets = {form: path for path in rules for form in variants(path)}

    def match(raw, ancestors=True, shell=False, locations=None):
        token = native(raw)
        if not token or (shell and token.startswith("-")):
            return None
        if shell and re.search(r"[$%*?]", token):
            # 例如 "$base/api/read_only_interface/..."。普通路径按完整路径分段比较。
            for rule in rules:
                if rule.name.casefold() in token.casefold().split("/"):
                    return rule
        for base in locations or bases:
            for path in variants(base / token):
                for target, original in targets.items():
                    if path.is_relative_to(target) or (ancestors and target.is_relative_to(path)):
                        return original
                    if shell and re.search(r"[*?\[]", token):
                        if (ancestors or len(path.parts) >= len(target.parts)) and all(
                                fnmatch(part, pattern) for part, pattern in zip(target.parts, path.parts)):
                            return original
                if found := linked_target(path, rules):
                    return found
        return None

    if name == "apply_patch":
        headers = [m[1] for line in command.splitlines() if (m := HEADER.match(line.strip()))]
        if not headers:
            raise ValueError("无法核验补丁目标")
        for path in headers:
            if found := match(path):
                return found
        return None

    if name in SHELL or (name.startswith("mcp__") and command):
        if not isinstance(command, str):
            command = " ".join(paths_in(command))
        variables = {}
        for piece in re.split(r"[;\n|&]+", command):
            if READ.match(piece) and not re.search(r">|\$\(|--(?:output|pre)\b", piece):
                continue
            def expand(m):
                return variables.get(m[m.lastindex].casefold(), m[0])

            # 先按原命令分词，保留变量值中的空格与变量后接的相对路径。
            expanded = [VARIABLE.sub(expand, arg) for arg in shell_paths(piece) if VARIABLE.search(arg)]
            piece = VARIABLE.sub(expand, piece)
            if assignment := ASSIGN.fullmatch(piece):
                variables[assignment[1].casefold()] = assignment[assignment.lastindex]
                continue
            locations = bases
            change = CHANGE_DIR.match(piece)
            if prefix := change or GIT_DIR.match(piece):
                directory = TOKENS.match(piece, prefix.end())
                if directory is None:
                    raise ValueError("缺少工作目录")
                locations = {base / native(directory[0]) for base in bases}
                if change:
                    bases = locations
                    continue
                piece = "git " + piece[directory.end():].lstrip()
            if READ.match(piece) and not re.search(r">|\$\(|--(?:output|pre)\b", piece):
                continue
            if GIT_TREE.search(piece):
                return rules[0]
            tree = bool(TREE_CHANGE.search(piece))
            for token in chain(expanded, shell_paths(piece)):
                if found := match(token, ancestors=tree, shell=True, locations=locations):
                    return found
        return None

    for path in paths_in(args):
        if found := match(path):
            return found
    return None


def main():
    kind = "PreToolUse"
    try:
        event = json.load(sys.stdin.buffer)
        kind = event["hook_event_name"]
        target = blocked(event)
        if target is None:
            return
        reason = f"只读保护已拦截操作。禁止修改、删除或移动 {target} 及其内容，请保留原文件。"
    except Exception as error:
        reason = f"只读保护无法核验本次操作，已拦截。请检查项目配置和路径（{error}）。"
    result = {"hookEventName": kind}
    if kind == "PermissionRequest":
        result["decision"] = {"behavior": "deny", "message": reason}
    else:
        result.update(permissionDecision="deny", permissionDecisionReason=reason)
    print(json.dumps({"hookSpecificOutput": result}))


if __name__ == "__main__":
    main()
