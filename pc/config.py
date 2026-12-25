"""Ferry 2.2: the settings file data\\ferry-config.json (design §9.2, plan §2.2, CP233, M244(2)).

Read leniently: unknown keys are kept, a bad value falls back to its default and becomes one plain-words problem
("ferry-config.json has a mistake in 'port' - using 8765"); the file is never rewritten by Ferry on its own (only
when the person saves a setting in the Ferry window, and never while the file isn't valid JSON). Written atomically
(tmp + os.replace). The inbox/outbox values go through the destination rule (fsguard.dest_rule) when they are read.
Python standard library only.
"""
from __future__ import annotations

import copy
import json
import os
from typing import Callable, Dict, List, Optional, Tuple

import names

CONFIG_NAME = "ferry-config.json"
MAX_BYTES = 64 << 10
LOG_DETAILS = ("detailed", "normal")
DEFAULTS = {"schema": 1, "inbox": None, "outbox": None, "start_with_windows": True, "log_detail": "detailed",
            "updates": {"check": True, "auto_install": False}, "port": 8765, "per_phone_folders": False,
            "name": None}                         # 2.3 (B2): this PC's name in Ferry; None = the computer's name


def defaults() -> dict:
    return copy.deepcopy(DEFAULTS)


def _mistake(key: str, using) -> str:
    if using is None:
        shown = "the default folder"
    elif isinstance(using, bool):
        shown = "on" if using else "off"
    else:
        shown = str(using)
    return "ferry-config.json has a mistake in '%s' - using %s" % (key, shown)


def _is_bool(v) -> bool:
    return isinstance(v, bool)


def _is_port(v) -> bool:
    return isinstance(v, int) and not isinstance(v, bool) and 1 <= v <= 65535


def load_config(path: str, dest_check: Optional[Callable[[str], Optional[str]]] = None) -> Tuple[dict, List[str]]:
    """(config, problems). A missing file = defaults, no problem. ``config["_file"]`` says "missing", "ok" or
    "invalid" (not JSON / not an object: nothing is read from it and Ferry won't overwrite it)."""
    cfg = defaults()
    problems: List[str] = []
    try:
        with open(path, "rb") as f:
            raw = f.read(MAX_BYTES + 1)
    except FileNotFoundError:
        cfg["_file"] = "missing"
        return cfg, problems
    except OSError as e:
        cfg["_file"] = "invalid"
        return cfg, ["Ferry can't read ferry-config.json (%s) - using the defaults" % (e.strerror or e)]
    try:
        if len(raw) > MAX_BYTES:
            raise ValueError("too large")
        data = json.loads(raw.decode("utf-8-sig"))
        if not isinstance(data, dict):
            raise ValueError("not an object")
    except (ValueError, UnicodeDecodeError):
        cfg["_file"] = "invalid"
        return cfg, ["ferry-config.json has a mistake - using the defaults"]
    cfg["_file"] = "ok"
    for k, v in data.items():                       # unknown keys are kept as they are
        if k not in DEFAULTS:
            cfg[k] = v
    checks = {
        "schema": lambda v: isinstance(v, int) and not isinstance(v, bool) and v >= 1,
        "start_with_windows": _is_bool, "per_phone_folders": _is_bool,
        "log_detail": lambda v: v in LOG_DETAILS, "port": _is_port,
    }
    for k, ok in checks.items():
        if k in data:
            if ok(data[k]):
                cfg[k] = data[k]
            else:
                problems.append(_mistake(k, DEFAULTS[k]))
    if "updates" in data:
        u = data["updates"]
        if not isinstance(u, dict):
            problems.append(_mistake("updates", "the defaults"))
        else:
            for k in ("check", "auto_install"):
                if k in u:
                    if _is_bool(u[k]):
                        cfg["updates"][k] = u[k]
                    else:
                        problems.append(_mistake("updates." + k, DEFAULTS["updates"][k]))
            for k, v in u.items():
                if k not in DEFAULTS["updates"]:
                    cfg["updates"][k] = v
    if data.get("name") is not None:                # "" is the same as not set
        cfg["name"] = names.clean_name(data["name"]) or None
        if not isinstance(data["name"], str):
            problems.append(_mistake("name", "the computer's name"))
    for k in ("inbox", "outbox"):
        if k not in data or data[k] is None:
            continue
        v = data[k]
        if not isinstance(v, str) or not v.strip() or not os.path.isabs(v):
            problems.append(_mistake(k, None))
            continue
        why = dest_check(v) if dest_check is not None else None
        if why:                                     # CP233 / M244(2): refused folder -> default + plain words
            problems.append("ferry-config.json: Ferry can't use %s as the %s (%s) - using the default folder"
                            % (v, k, why.rstrip(".")))
            continue
        cfg[k] = v
    return cfg, problems


def save_config(path: str, cfg: dict) -> None:
    """Atomic write (tmp + os.replace). Keys starting with "_" are Ferry's own notes and are not written."""
    out = {k: v for k, v in cfg.items() if not k.startswith("_")}
    tmp = path + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(out, f, indent=2, ensure_ascii=False)
        f.write("\n")
        f.flush()
        os.fsync(f.fileno())
    os.replace(tmp, path)


def file_mtime(path: str) -> Optional[float]:
    try:
        return os.stat(path).st_mtime
    except OSError:
        return None


def apply_settings(cfg: dict, body: Dict) -> Tuple[dict, List[str]]:
    """The window's simple settings (start_with_windows, log_detail, updates.check/auto_install, port,
    per_phone_folders, name) applied to a copy of ``cfg``; folders are changed elsewhere (they need the chooser and the
    destination rule). Returns (new config, changed keys); raises ValueError(plain words) for a bad value."""
    new = copy.deepcopy(cfg)
    changed: List[str] = []
    for k in ("start_with_windows", "per_phone_folders"):
        if k in body:
            if not _is_bool(body[k]):
                raise ValueError("That setting needs on or off.")
            if new.get(k) != body[k]:
                new[k] = body[k]
                changed.append(k)
    if "log_detail" in body:
        if body["log_detail"] not in LOG_DETAILS:
            raise ValueError("Log detail is Detailed or Normal.")
        if new.get("log_detail") != body["log_detail"]:
            new["log_detail"] = body["log_detail"]
            changed.append("log_detail")
    if "name" in body:                              # 2.3 (B2)
        if not isinstance(body["name"], str):
            raise ValueError("The name is a text of up to %d characters." % names.NAME_MAX)
        name = names.clean_name(body["name"]) or None
        if new.get("name") != name:
            new["name"] = name
            changed.append("name")
    if "port" in body:
        p = body["port"]
        if isinstance(p, str) and p.strip().isdigit():
            p = int(p.strip())
        if not _is_port(p) or p < 1024:
            raise ValueError("The port is a number from 1024 to 65535 (normally 8765).")
        if new.get("port") != p:
            new["port"] = p
            changed.append("port")
    if "updates" in body:
        u = body["updates"]
        if not isinstance(u, dict):
            raise ValueError("That setting needs on or off.")
        new["updates"] = dict(new.get("updates") or {})
        for k in ("check", "auto_install"):
            if k in u:
                if not _is_bool(u[k]):
                    raise ValueError("That setting needs on or off.")
                if new["updates"].get(k) != u[k]:
                    new["updates"][k] = u[k]
                    changed.append("updates." + k)
    return new, changed
