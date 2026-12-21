from pathlib import Path
import re
r = Path(__file__).resolve().parents[1]
k = r / 'app/src/main/kotlin/fr/makoff/music'
assert 'fr.makoff.music' in (r/'app/build.gradle.kts').read_text()
assert 'includeBuild("vendor/innertubex")' in (r/'settings.gradle.kts').read_text()
assert (r/'vendor/innertubex/LICENSE').exists()
assert 'override val enabled: Boolean = false' in (k/'utils/InnerTubeXPlayer.kt').read_text()
for p in (r/'app/src').rglob('*'):
    if p.suffix not in ('.kt', '.xml') or 'test' in str(p).lower(): continue
    text = p.read_text()
    assert not re.search(r'https?://[^"\s<]*(?:MetrolistGroup|metrolist\.cc|meowery\.eu|t\.me/metrolist)', text), p
    assert 'com.metrolist.music' not in text, p
print('PASS: application identity, vendored library, disabled remote cipher config, no upstream application endpoints')

for p in (r/'app').rglob('*'):
    if p.suffix in ('.kt', '.xml', '.kts', '.pro') and not any(part in ('test', 'androidTest') for part in p.parts):
        assert 'discord' not in p.read_text().lower(), p
assert 'audioQuality = AudioQuality.HIGH' in (k/'playback/DownloadUtil.kt').read_text()
assert 'context.selectedDownloadFormat()' in (k/'playback/DownloadUtil.kt').read_text()
assert 'context.selectedDownloadFormat()' in (k/'downloads/FolderAudioDownload.kt').read_text()
assert 'else -> M4A' in (k/'downloads/DownloadAudioFormat.kt').read_text()
assert 'val portableChoices: List<DownloadAudioFormat> = listOf(M4A, OPUS)' in (k/'downloads/DownloadAudioFormat.kt').read_text()
assert 'defaultValue = AudioQuality.HIGH' in (k/'ui/screens/settings/PlayerSettings.kt').read_text()
print('PASS: Discord absent from application; high-quality defaults for player and downloads')

import xml.etree.ElementTree as ET
for p in (r/'app/src/main/res').rglob('*.xml'):
    root = ET.parse(p).getroot()
    if root.tag == 'resources':
        for item in root:
            if item.tag in ('string', 'plurals', 'string-array'):
                visible = ''.join(item.itertext())
                assert not re.search(r'meowery|mostafaalagamy', visible, re.I), p
assert (r/'app/src/main/assets/legal/GPL-3.0.txt').read_text() == (r/'LICENSE').read_text()
assert not (k/'listentogether').exists()
assert not (r/'services/listen-together').exists()
for p in (r/'app/src/main').rglob('*'):
    if p.suffix in ('.kt', '.java', '.xml'):
        assert not re.search(r'ListenTogether|listen_together|LyricsTranslationHelper|OpenRouter|DeepLService|AiSettings|R\.string\.ai_', p.read_text()), p
assert '?: "Apple Music"' in (r/'app/build.gradle.kts').read_text()
print('PASS: removed shared-listening and AI code/resources absent; requested app name; GPL preserved')

# Keep the requested original icon local and byte-identical to the pinned source.
import hashlib
for entry in (r/'assets/logo-origine.sha256').read_text().splitlines():
    expected, path = entry.split('  ', 1)
    assert hashlib.sha256((r/path).read_bytes()).hexdigest() == expected, path
assert 'fr.makoff.music:innertubex' in (r/'gradle/libs.versions.toml').read_text()
assert 'GROUP=fr.makoff.music' in (r/'vendor/innertubex/gradle.properties').read_text()
for path in ('settings.gradle.kts', 'gradle/libs.versions.toml', 'vendor/innertubex/gradle.properties', 'vendor/innertubex/build.gradle.kts'):
    assert 'com.github.MetrolistGroup' not in (r/path).read_text(), path
print('PASS: pinned local icon assets verified; own library coordinates and local substitution')

for path in (r/'vendor/innertubex/src').rglob('*.kt'):
    assert 'MetrolistGroup/faraday' not in path.read_text(), path
print('PASS: upstream Faraday URLs removed from engine source and tests')

assert hashlib.sha256((r/'app/src/main/res/raw/ytdlp').read_bytes()).hexdigest() == '1fa6733c37ea6fb51c99ad8fe785e7b7e5f3246c9b980230329d4fb72ed8d4d6'
print('PASS: official yt-dlp 2026.08.19 bundled and checksum verified')

# Inspect every production module, including bundled providers and the engine.
for module in ('app', 'innertube', 'vendor/innertubex'):
    for p in (r/module/'src').rglob('*'):
        if p.suffix not in ('.kt', '.xml', '.java') or any('test' in part.lower() for part in p.parts):
            continue
        assert not re.search(r'(?:https?|wss?)://[^"\s<]*(?:metrolistgroup|metrolist\.cc|meowery\.eu|lyricsplus\.atomix\.one|t\.me/metrolist)', p.read_text(), re.I), p
print('PASS: all production modules checked for known upstream service addresses')

for module in ('app', 'innertube', 'vendor/innertubex'):
    for p in (r/module/'src').rglob('*.kt'):
        assert 'com/metrolist/' not in p.as_posix(), p
        assert 'com.metrolist.' not in p.read_text(), p
print('PASS: application and vendored source namespaces use the independent identity')


# Permanent isolation guard: also cover build configuration, locally bundled
# non-Kotlin resources, the update channel and Git tree structure.
# SPDX and provenance documents are deliberately excluded: acknowledging
# upstream authorship does not create a runtime or build dependency.
import subprocess

build_inputs = (
    "settings.gradle.kts",
    "build.gradle.kts",
    "app/build.gradle.kts",
    "innertube/build.gradle.kts",
    "gradle/libs.versions.toml",
    "vendor/innertubex/settings.gradle.kts",
    "vendor/innertubex/build.gradle.kts",
    "vendor/innertubex/gradle/libs.versions.toml",
    "vendor/innertubex/gradle.properties",
)
for rel in build_inputs:
    source = (r / rel).read_text(encoding="utf-8")
    assert not re.search(
        r"(?:https?://[^\s\"']*(?:MetrolistGroup|metrolist\.cc|meowery\.eu)"
        r"|com\.github\.MetrolistGroup|com\.metrolist\.music)",
        source,
        flags=re.I,
    ), f"Upstream dependency reintroduced in {rel}"

settings = (r / "settings.gradle.kts").read_text()
catalog = (r / "gradle/libs.versions.toml").read_text()
assert 'include(":innertube")' in settings
assert 'includeBuild("vendor/innertubex")' in settings
assert 'substitute(module("fr.makoff.music:innertubex")).using(project(":"))' in settings
assert 'module = "fr.makoff.music:innertubex"' in catalog
assert 'applicationId = applicationIdOverride ?: baseApplicationId' in (r / "app/build.gradle.kts").read_text()
print("PASS: all build roots use the local engine and own Android identity")

for module in ("app", "innertube", "vendor/innertubex"):
    src_dir = r / module / "src"
    for path in src_dir.rglob("*"):
        if not path.is_file() or path.suffix.lower() not in (".kt", ".java", ".xml", ".js", ".json", ".html", ".properties"):
            continue
        parts = {p.lower() for p in path.relative_to(src_dir).parts}
        if parts.intersection(("test", "androidtest", "commontest", "desktoptest", "nativetest", "jvmtest")):
            continue
        source = path.read_text(encoding="utf-8")
        assert not re.search(
            r"(?:https?|wss?)://[^\s\"'<>()]*(?:metrolistgroup|metrolist\.cc|meowery\.eu|t\.me/metrolist)",
            source,
            flags=re.I,
        ), f"Upstream endpoint reintroduced in {path.relative_to(r)}"
print("PASS: production Kotlin, XML, JS, JSON and resources contain no upstream URLs")

config = (k / "utils/InnerTubeXPlayer.kt").read_text()
assert re.search(r"override val enabled:\s*Boolean\s*=\s*false", config)
assert re.search(r'const val PLAYER_CONFIG_URL\s*=\s*""', config), "Unexpected remote cipher fallback"
updater = (k / "utils/Updater.kt").read_text()
assert 'GITHUB_API_BASE = "https://api.github.com/repos/anderson76389/Music"' in updater
assert '/anderson76389/Music/releases/download/' in updater
assert '/anderson76389/Apple-Music/releases/download/' in updater
assert 'RENAMED_GITHUB_API_BASE = "https://api.github.com/repos/anderson76389/Apple-Music"' in updater
assert 'fetchRepositoryApi(httpClient, "releases/latest")' in updater
assert 'isOwnBuildInfoUrl(url)' in updater
assert "isOwnApkUrl(downloadUrl)" in updater
assert "isOwnApkUrl(url)" in (k / "utils/UpdateNotifications.kt").read_text()
print("PASS: remote cipher disabled; APK updates and update notifications use own repository")

actions = (r / ".github/workflows/music-release.yml").read_text()
assert 'github.event.workflow_run.conclusion == ' in actions
assert 'github.event.workflow_run.head_sha == github.sha' in actions
assert 'apksigner" verify --verbose --print-certs' in actions
assert 'gh release upload "$RELEASE_TAG" dist/*.apk dist/MAKOFF-Music-source.zip --clobber' in actions
assert 'gh release upload "$RELEASE_TAG" dist/* --clobber' not in actions
for report in ('BUILD.txt', 'SIGNATURE.txt', 'SHA256SUMS.txt'):
    assert 'dist/' + report in actions.split('  publish:', 1)[1]
assert '--notes-file notes.txt' in actions.split('  publish:', 1)[1]
git_files = subprocess.run(
    ["git", "ls-files", "--stage"], cwd=r, text=True, capture_output=True, check=True
).stdout
assert not any(line.startswith("160000 ") for line in git_files.splitlines()), "Remote Git submodule found"
assert not (r / ".gitmodules").exists(), "Submodule manifest found"
print("PASS: verified signed release pipeline and no Git submodule")

# Lyrics providers have been intentionally removed, including the former
# YouTube Music lyrics browse endpoint. Keep legacy Room schema intact so
# an existing user database can upgrade without losing saved records.
BANNED_LYRICS_PROVIDERS = re.compile(
    r"\b(?:lrclib|kugou|paxsenix|zemer|lyricsplus|musixmatch)\b"
    r"|lyricsplus\.atomix\.one|\blyricsEndpoint\b|\bsuspend\s+fun\s+lyrics\s*\(",
    re.I,
)
for module in ("app", "innertube"):
    source_root = r / module / "src/main"
    for p in source_root.rglob("*"):
        if p.is_file() and p.suffix.lower() in (".kt", ".java", ".json", ".js", ".html", ".xml"):
            assert not BANNED_LYRICS_PROVIDERS.search(p.read_text(encoding="utf-8")), (
                "Lyrics provider implementation or endpoint is forbidden", p
            )
assert (k / "db/entities/LyricsEntity.kt").is_file()
assert "LyricsEntity::class" in (k / "db/MusicDatabase.kt").read_text()
assert not (k / "ui/menu/LyricsMenu.kt").exists()
assert not (k / "lyrics/LyricsHelper.kt").exists()
assert not (r / "app/src/main/res/drawable/lyrics.xml").exists()

PROVIDER_RESOURCE_KEYS = (
    "enable_lrclib_desc", "enable_kugou_desc", "youtube_music_lyrics_note",
    "enable_zemer", "enable_zemer_desc", "enable_paxsenix", "enable_paxsenix_desc",
    "enable_lyricsplus", "enable_lyricsplus_desc",
    "lyrics_from_provider", "lyrics_provider_selection",
    "lyrics_provider_selection_desc", "lyrics_provider_priority",
    "lyrics_provider_priority_desc", "enable_lrclib", "enable_kugou",
)
for xml in (r / "app/src/main/res").glob("values*/*.xml"):
    content = xml.read_text(encoding="utf-8")
    for key in PROVIDER_RESOURCE_KEYS:
        assert not re.search(r'<string\s+name="' + key + r'"', content), (xml, key)
print("PASS: no lyrics provider endpoints, fetchers, UI, strings or icons; legacy DB preserved")
