# Ytdlp TG Bulk Uploader

![YTDLP TG Uploader cover](docs/cover.jpg)

An Android app that accepts media URLs, downloads media through **yt-dlp**, and uploads the results to a Telegram channel through the official Local Bot API server.

## URL support

- Accepts HTTP and HTTPS URLs from any domain; there is no hard-coded site allowlist.
- Uses yt-dlp's installed extractors, including its generic extractor, to determine whether a URL contains downloadable media.
- Supports individual media links and playlists/collections when yt-dlp returns downloadable entries.
- Supports video, photo, audio, and other downloadable files. Telegram albums are used for compatible photo/video groups; audio and other file types are sent individually.
- A URL being accepted into the queue does not guarantee that the remote page contains downloadable media. Login requirements, geo restrictions, expired links, site changes, and extractor limitations can still cause a download to fail.

The upstream extractor catalogue is maintained by [yt-dlp](https://github.com/yt-dlp/yt-dlp/blob/master/supportedsites.md). The generic extractor can also discover media on some pages that are not listed there.

## Import and upload

1. Paste one or more HTTP(S) URLs (one per line), or import a TXT file.
2. Each import creates a separate SQLite queue; duplicate URLs within that import are ignored.
3. Start the Local Bot API server and configure the bot token and destination channel.
4. Select a queue and start uploading. Failed downloads are retried automatically.

## Build

The GitHub Actions workflow `.github/workflows/native-arm64-probe.yml` builds the Android ARM64 native server components and the debug APK. After a successful APK build, it publishes the APK to a GitHub **pre-release** with a unique tag. The workflow does not upload Actions artifacts; the APK is distributed only through the GitHub pre-release.

## Notes

- yt-dlp decides what is extractable. The app intentionally does not try to maintain its own list of supported domains.
- Some services require authentication or cookies; no browser-cookie import UI is currently provided.
