"""2.3 Ph44 (plan §2.7): the numbers of core/Limits23.kt against those of pc/*.py. A name that both sides have must have the
same value; a module written later joins by itself as soon as it uses the name."""
import ast
import glob
import operator
import os
import re

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
KOTLIN = os.path.join(ROOT, "android", "core", "src", "main", "kotlin", "app", "ferry", "core", "Limits23.kt")
OPS = {ast.Mult: operator.mul, ast.Add: operator.add, ast.Sub: operator.sub, ast.LShift: operator.lshift}


def number(node):
    """The value of a constant made of whole numbers with * + - <<, else None."""
    if isinstance(node, ast.Constant) and type(node.value) is int:
        return node.value
    if isinstance(node, ast.BinOp) and type(node.op) in OPS:
        a, b = number(node.left), number(node.right)
        return None if a is None or b is None else OPS[type(node.op)](a, b)
    return None


def kotlin_numbers():
    with open(KOTLIN, encoding="utf-8") as fh:
        found = re.findall(r"^\s*const val (\w+) = (.+?)\s*(?://.*)?$", fh.read(), re.M)
    return {n: number(ast.parse(re.sub(r"(\d)L\b", r"\1", v), mode="eval").body) for n, v in found}


def python_numbers():
    out = []
    for path in sorted(glob.glob(os.path.join(ROOT, "pc", "*.py"))):
        with open(path, encoding="utf-8") as fh:
            tree = ast.parse(fh.read())
        for node in tree.body:
            if isinstance(node, ast.Assign) and len(node.targets) == 1 and isinstance(node.targets[0], ast.Name):
                out.append((os.path.basename(path), node.targets[0].id, number(node.value)))
    return out


def test_every_number_can_be_read():
    k = kotlin_numbers()
    assert len(k) >= 18 and all(type(v) is int for v in k.values()), k
    assert k["UPLOAD_STALL_MS"] == 60000 and k["CHOSEN_AWAY_MS"] == 30 * 60000


def test_what_both_sides_have_is_equal():
    k = kotlin_numbers()
    both = [(f, n, v) for f, n, v in python_numbers() if n in k]
    assert {"LIST_LIMIT", "MAX_PARTS", "MAX_PART_UNITS", "MAX_PATH_CHARS", "MAX_NAME_BYTES", "TRAILER_LEN"} <= {n for _f, n, _v in both}
    assert [(f, n, v, k[n]) for f, n, v in both if v != k[n]] == []
