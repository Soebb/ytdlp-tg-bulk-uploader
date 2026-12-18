"""Loads the app-private yt-dlp package before the downloader imports it."""
import importlib.util
import sys
from pathlib import Path


def activate_ytdlp_package(package_directory):
    """Load yt-dlp directly from a verified wheel extraction directory."""
    package_root = Path(package_directory).resolve() / "yt_dlp"
    init_file = package_root / "__init__.py"
    if not init_file.is_file():
        raise ImportError("yt-dlp package initializer is missing")

    previous = {
        name: module for name, module in list(sys.modules.items())
        if name == "yt_dlp" or name.startswith("yt_dlp.")
    }
    for name in previous:
        sys.modules.pop(name, None)

    try:
        spec = importlib.util.spec_from_file_location(
            "yt_dlp",
            str(init_file),
            submodule_search_locations=[str(package_root)],
        )
        if spec is None or spec.loader is None:
            raise ImportError("Could not create yt-dlp package loader")
        module = importlib.util.module_from_spec(spec)
        sys.modules["yt_dlp"] = module
        spec.loader.exec_module(module)
        return module.version.__version__
    except Exception:
        for name in list(sys.modules):
            if name == "yt_dlp" or name.startswith("yt_dlp."):
                sys.modules.pop(name, None)
        sys.modules.update(previous)
        raise
