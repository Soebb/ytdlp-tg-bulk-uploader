# In-app yt-dlp updates

The bulk uploader checks the installed yt-dlp version against the latest stable release published on PyPI after the Python engine initializes. Development and pre-release versions are ignored. If a newer release is available, the app displays an update notice at the top of the main screen.

Selecting **Install update** downloads the universal `py3-none-any` wheel directly from PyPI. Before installation, the app verifies the wheel against the SHA-256 digest published in PyPI's release metadata. The wheel is extracted into the app's private files directory and loaded through `yt_dlp_runtime.py` before the bulk downloader imports yt-dlp; no storage permission or APK reinstall is required.

The updater activates the new package in the running Chaquopy interpreter and persists the selected version. On later launches, the saved package is activated before the bulk downloader module is imported, so the updated version remains active across app restarts and APK upgrades.

Updates are refused while an upload is active. Network or update-check failures do not prevent the app or the currently installed yt-dlp version from working. If the update fails, the APK-bundled version remains the fallback.

The updater uses the official PyPI project metadata and wheel URL:

- https://pypi.org/pypi/yt-dlp/json

## APK distribution

The `native-arm64-probe.yml` workflow publishes the debug APK as a GitHub pre-release after a successful build. Each run uses a unique tag containing its run number and attempt. The workflow does not upload Actions artifacts; the GitHub Release is the only APK distribution route. The workflow requires `contents: write` permission.
