"""A0 Lite entry point: `a0lite [command [args]]`."""

import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))  # `core`, `extensions` and `plugins` are imported from this folder

from core.kernel import main  # noqa: E402

if __name__ == "__main__":
    main()
