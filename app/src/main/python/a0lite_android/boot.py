"""Boot A0 Lite inside the Android app: called once by MainActivity on its own thread."""

import asyncio
import os
import sys
import traceback

from a0lite_android import bridge


def start(files_dir: str, sink) -> None:
    """Set the environment up, load extensions, run the interactive session."""
    os.environ["HOME"] = files_dir
    os.environ["A0LITE_HOME"] = os.path.join(files_dir, ".a0lite")
    os.environ["COLUMNS"] = "80"
    os.environ["LINES"] = "40"
    home = os.path.join(files_dir, "workspace")
    os.makedirs(home, exist_ok=True)
    os.chdir(home)
    sys.argv = ["a0"]
    bridge.sink = sink

    try:
        import a0lite.__main__  # noqa: F401  puts the installation on sys.path
        from core import extensions, kernel

        extensions.load([])
        sink.ready()
        asyncio.run(kernel.run([]))
        bridge.write("Session ended.\n")
    except KeyboardInterrupt:
        pass
    except BaseException as e:  # anything that dies is shown and also sent as a crash report
        detail = f"{e!r}\n{traceback.format_exc()}"
        bridge.write(f"a0lite stopped: {e!r}\n{traceback.format_exc()}\n", error=True)
        try:
            sink.report("[crash] a0lite failed to boot or run", detail)
        except Exception:
            pass
        raise
