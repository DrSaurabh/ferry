"""2.2 Ph25a (S3, design §12): nothing reachable from the /api/v1/fs/* handlers can write, rename, delete, run or
shell-open anything. Static check of fsguard.py and fsapi.py, plus the route table (GET/HEAD only).
Ph25b (X3, deliberate extension): the ONE writer is fsapi.mkdir, which may call os.mkdir (one new folder) and
nothing else from the forbidden list; POST /api/v1/fs/mkdir is the only fs route that is not GET/HEAD."""
import ast
import os

import pytest

import ferry
from helpers import ROOT

FS_MODULES = ["fsguard.py", "fsapi.py", "lnk.py"]
FORBIDDEN_CALLS = {"remove", "unlink", "rename", "renames", "replace", "rmdir", "removedirs", "rmtree", "move",
                   "mkdir", "makedirs", "copy", "copy2", "copyfile", "copytree", "chmod", "chown", "utime", "truncate",
                   "ftruncate", "link", "symlink", "startfile", "system", "popen", "spawnl", "spawnv", "execv",
                   "execl", "write", "writelines", "mkstemp", "mkdtemp", "NamedTemporaryFile", "ShellExecuteW",
                   "Popen", "run", "call", "check_call", "check_output", "SetFileAttributesW", "DeleteFileW",
                   "MoveFileW", "MoveFileExW", "CreateFileW"}
FORBIDDEN_NAMES = {"O_WRONLY", "O_RDWR", "O_CREAT", "O_TRUNC", "O_APPEND", "subprocess", "shell"}


def tree(name):
    with open(os.path.join(ROOT, name), encoding="utf-8") as f:
        return ast.parse(f.read())


def mkdir_calls_allowed(t):
    """Line numbers of os.mkdir calls inside fsapi.mkdir (the only allowed writer)."""
    fn = [n for n in t.body if isinstance(n, ast.FunctionDef) and n.name == "mkdir"]
    return {c.lineno for f in fn for c in ast.walk(f) if isinstance(c, ast.Call) and isinstance(c.func, ast.Attribute)
            and c.func.attr == "mkdir" and isinstance(c.func.value, ast.Name) and c.func.value.id == "os"}


def test_mkdir_is_the_one_writer():
    assert len(mkdir_calls_allowed(tree("fsapi.py"))) == 1
    assert not mkdir_calls_allowed(tree("fsguard.py"))


@pytest.mark.parametrize("name", FS_MODULES)
def test_no_write_calls(name):
    bad = []
    t = tree(name)
    allowed = mkdir_calls_allowed(t) if name == "fsapi.py" else set()
    for node in ast.walk(t):
        if isinstance(node, ast.Call):
            f = node.func
            called = f.attr if isinstance(f, ast.Attribute) else (f.id if isinstance(f, ast.Name) else "")
            if called in FORBIDDEN_CALLS and not (called == "mkdir" and node.lineno in allowed):
                bad.append((node.lineno, called))
            if called == "open" and isinstance(f, ast.Name):           # builtin open: read modes only
                mode = node.args[1] if len(node.args) > 1 else next(
                    (k.value for k in node.keywords if k.arg == "mode"), None)
                if mode is not None and not (isinstance(mode, ast.Constant) and set(str(mode.value)) <= set("rb")):
                    bad.append((node.lineno, "open mode"))
            if called == "fdopen":
                mode = node.args[1] if len(node.args) > 1 else None
                if not (isinstance(mode, ast.Constant) and mode.value == "rb"):
                    bad.append((node.lineno, "fdopen mode"))
        elif isinstance(node, (ast.Attribute, ast.Name)):
            n = node.attr if isinstance(node, ast.Attribute) else node.id
            if n in FORBIDDEN_NAMES:
                bad.append((node.lineno, n))
        elif isinstance(node, (ast.Import, ast.ImportFrom)):
            mods = [a.name for a in node.names] + ([node.module] if isinstance(node, ast.ImportFrom) else [])
            if any(m and m.split(".")[0] in ("subprocess", "shutil", "tempfile") and m != "shutil" for m in mods):
                bad.append((node.lineno, "import"))
    assert not bad, bad


def test_shutil_only_for_disk_usage():
    uses = {n.attr for n in ast.walk(tree("fsapi.py"))
            if isinstance(n, ast.Attribute) and isinstance(n.value, ast.Name) and n.value.id == "shutil"}
    assert uses <= {"disk_usage"}


def test_fs_routes_are_read_only():
    fs = {p: n for p, n in ferry.ROUTES_EXACT.items() if p.startswith("/api/v1/fs/")}
    assert set(fs) == {"/api/v1/fs/roots", "/api/v1/fs/list", "/api/v1/fs/file", "/api/v1/fs/hash",
                       "/api/v1/fs/thumb", "/api/v1/fs/search", "/api/v1/fs/mkdir",
                       "/api/v1/fs/shortcut"}                                       # 2.3 Ph42
    assert set(fs.values()) & ferry.POST_ROUTES == {"fs_mkdir"}


def test_fs_handlers_only_call_fsapi():
    src = ast.parse(open(os.path.join(ROOT, "ferry.py"), encoding="utf-8").read())
    handler = next(n for n in src.body if isinstance(n, ast.ClassDef) and n.name == "FerryHandler")
    for fn in handler.body:
        if isinstance(fn, ast.FunctionDef) and fn.name.startswith("fs_"):
            calls = [c.func for c in ast.walk(fn) if isinstance(c, ast.Call)]
            assert calls and all(isinstance(c, ast.Attribute) and isinstance(c.value, ast.Name)
                                 and c.value.id == "fsapi" for c in calls), fn.name
