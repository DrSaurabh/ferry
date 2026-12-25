"""Ferry 2.2: where the PC program keeps its data (plan §2.2, CP246 [E204]).

data_dir(): an installed copy (Ph26c layout: <install>\\app-<ver>\\ferry.py next to <install>\\current.json) keeps
its data in %LOCALAPPDATA%\\Ferry\\data; every other copy keeps it beside ferry.py, as in 2.1. The hidden
--data-dir flag (test harnesses) wins over both.
"""
from __future__ import annotations

import os
from typing import Optional

HERE = os.path.dirname(os.path.abspath(__file__))
IS_WIN = os.name == "nt"
CURRENT_JSON = "current.json"

_override: Optional[str] = None


def set_data_dir(path: Optional[str]) -> None:
    """--data-dir: used exactly as given (absolute)."""
    global _override
    _override = os.path.abspath(path) if path else None


def installed(folder: str = HERE) -> bool:
    """True when this ferry.py runs from an installed layout (<install>\\app-*\\ with <install>\\current.json)."""
    return (os.path.basename(os.path.normpath(folder)).startswith("app-")
            and os.path.isfile(os.path.join(os.path.dirname(os.path.normpath(folder)), CURRENT_JSON)))


def data_dir(folder: str = HERE, env=None, is_win: bool = IS_WIN) -> str:
    if _override:
        return _override
    env = os.environ if env is None else env
    if is_win and installed(folder) and env.get("LOCALAPPDATA"):
        return os.path.join(env["LOCALAPPDATA"], "Ferry", "data")
    return folder
