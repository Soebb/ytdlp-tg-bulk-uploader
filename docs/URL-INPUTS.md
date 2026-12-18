# URL input and media handling

## Input policy

The app accepts unique HTTP(S) URLs without checking the domain against a fixed allowlist. It extracts URLs from pasted text or an imported TXT file, then passes each queued URL directly to yt-dlp.

This is intentional: yt-dlp's extractor registry and generic extractor are the source of truth. A URL may enter the queue even when the target page is not downloadable; yt-dlp determines the result when the item is processed. A successful extraction still depends on the exact page URL, availability, authentication, and current upstream extractor behavior.

## Supported media delivery

- Photos and videos can be grouped into Telegram media albums.
- Audio is sent with Telegram's audio method.
- Other downloadable file types are sent as documents.
- Playlist/collection entries returned by yt-dlp are processed as media entries.

## Caption formatting

Each uploaded post uses a two-line caption: the source URL on the first line, followed by the optional caption override when provided; otherwise, the description extracted by yt-dlp is used when available. The separator is a real newline character, not the literal `\\n` text.

## APK release workflow

The `native-arm64-probe.yml` workflow publishes the debug APK to GitHub Releases after `:app:assembleDebug` succeeds. Each run uses a unique `debug-<run number>-<attempt>` tag and creates a pre-release, so repeated runs do not overwrite an earlier build. The workflow does not upload an Actions artifact; GitHub Releases is the only APK download route. The workflow requires `contents: write` permission for the release upload.

## Verification checklist

- [x] Remove domain-specific URL filtering from the input parser.
- [x] Accept HTTP and HTTPS URLs from arbitrary hosts.
- [x] Keep duplicate removal within each imported batch.
- [x] Route extraction and downloading through yt-dlp
- [x] Add automated tests for cross-domain URL extraction and duplicate removal.
- [x] Add Telegram delivery paths for audio and other file types.
- [ ] Verify representative URLs from multiple extractor families on a device.
- [ ] Verify authenticated and geo-restricted URLs after an authentication flow is added.

Upstream references:
- [yt-dlp supported extractors](https://github.com/yt-dlp/yt-dlp/blob/master/supportedsites.md)
- [yt-dlp FAQ: URL support detection](https://github.com/yt-dlp/yt-dlp/wiki/FAQ#how-can-i-detect-whether-a-given-url-is-supported-by-yt-dlp)
