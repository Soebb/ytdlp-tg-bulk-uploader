"""Tests for domain-agnostic HTTP(S) URL ingestion."""
import sys
import types
import unittest
from pathlib import Path

# URL parsing does not need yt-dlp itself; stub the runtime dependency so these
# focused tests can run on a clean CI Python environment.
sys.modules.setdefault("yt_dlp", types.ModuleType("yt_dlp"))
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "app" / "src" / "main" / "python"))

from bulk_downloader import extract_links


class ExtractLinksTests(unittest.TestCase):
    def test_accepts_urls_from_different_hosts(self):
        text = (
            "https://www.youtube.com/watch?v=abc123\n"
            "https://vimeo.com/123456, "
            "https://media.example.org/watch/xyz?token=abc&quality=720."
        )
        self.assertEqual(
            extract_links(text),
            [
                "https://www.youtube.com/watch?v=abc123",
                "https://vimeo.com/123456",
                "https://media.example.org/watch/xyz?token=abc&quality=720",
            ],
        )

    def test_deduplicates_and_trims_markdown_punctuation(self):
        url = "https://example.net/video/42"
        self.assertEqual(extract_links(f"[video]({url}), {url}."), [url])

    def test_rejects_non_http_schemes_and_malformed_urls(self):
        self.assertEqual(extract_links("ftp://example.com/file.mp4 file://media.mp4 https:///missing-host"), [])


if __name__ == "__main__":
    unittest.main()
