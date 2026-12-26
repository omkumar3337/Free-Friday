"""Entry point for Freefall Desktop (runs directly or via PyInstaller)."""

from __future__ import annotations

import os
import sys
from pathlib import Path

# Ensure freefall package in ../src is importable when running directly from source.
_HERE = Path(__file__).resolve().parent
_SRC = _HERE.parent / "src"
if _SRC.is_dir() and str(_SRC) not in sys.path:
    sys.path.insert(0, str(_SRC))

from freefall_desktop.app import main

if __name__ == "__main__":
    main()
