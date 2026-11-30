"""Static settings wiring checks; does not claim runtime or service coverage."""
from pathlib import Path
import re
r = Path(__file__).resolve().parents[1]
k = r / 'app/src/main/kotlin/fr/makoff/music'
nav = (k/'ui/screens/NavigationBuilder.kt').read_text()
routes = set(re.findall(r'composable\(\s*(?:route\s*=\s*)?"([^"]+)"', nav))
def valid_route(route):
    return any(re.fullmatch('/'.join('[^/]+' if part.startswith('{') and part.endswith('}')
                                    else re.escape(part) for part in template.split('/')), route)
               for template in routes)
assert 'auto_playlist/{playlist}' in routes
assert valid_route('auto_playlist/downloaded')
assert not valid_route('auto_playlist/downloaded/extra')
assert not valid_route('settings/absent')
for removed in ('settings/about', 'settings/integrations', 'settings/integrations/lastfm', 'settings/ai', 'settings/integrations/listen_together'):
    assert removed not in routes, removed
for p in (r/'app/src/main/kotlin').rglob('*.kt'):
    s = p.read_text()
    assert not re.search(r'LastFM|lastfm|ScrobbleManager|discord|ListenTogether|LyricsTranslationHelper|OpenRouter|DeepLService', s, re.I), p
for p in sorted((k/'ui/screens/settings').rglob('*.kt')):
    s = p.read_text()
    for route in re.findall(r'navigate\("([^"$]+)"\)', s):
        assert valid_route(route), (p, route)
    assert not re.search(r'(?:onClick|onCheckedChange)\s*=\s*\{\s*\}', s), p
    actions = len(re.findall(r'\b(?:onClick|onCheckedChange|onValueChange|onDone)\s*=', s))
    print(f'{p.name}: {actions} action bindings; static destinations valid')
print('PASS: removed routes and clients absent; settings action wiring checked (not an end-to-end guarantee)')

# A switch must not display a different default from its production consumer.
defaults = {}
for p in (k/'ui/screens/settings').rglob('*.kt'):
    for key, value in re.findall(r'rememberPreference\(\s*(?:key\s*=\s*)?(\w+)\s*,\s*(?:defaultValue\s*=\s*)?(true|false)', p.read_text()):
        defaults[key] = value
sources = [(p, p.read_text()) for p in (r/'app/src/main/kotlin').rglob('*.kt') if '/ui/screens/settings/' not in str(p)]
for key, expected in defaults.items():
    for p, source in sources:
        patterns = [r'(?:get|rememberPreference)\(\s*(?:key\s*=\s*)?' + key + r'\s*,\s*(?:defaultValue\s*=\s*)?(true|false)', r'\[' + key + r'\]\s*\?:\s*(true|false)']
        for pattern in patterns:
            for match in re.finditer(pattern, source):
                assert match[1] == expected, (p, key, expected, match[1])
print(f'PASS: {len(defaults)} directly declared boolean defaults agree with detected consumers')

settings = (k/'ui/screens/settings/SettingsScreen.kt').read_text()
content = (k/'ui/screens/settings/ContentSettings.kt').read_text()
history = (k/'ui/screens/settings/HistorySettingsSection.kt').read_text()
assert 'R.string.changelog' not in settings
assert 'settings/android_auto' not in settings
assert 'settings/android_auto' in content
assert 'settings/privacy' not in routes
assert 'HistorySettingsSection(' in (k/'ui/screens/settings/PlayerSettings.kt').read_text()
assert 'clearListenHistory()' in history and 'clearSearchHistory()' in history
assert 'DisableScreenshotKey' not in (k/'MainActivity.kt').read_text()
print('PASS: removed settings absent; Android Auto reachable from Content')

assert not (k/'playback/SleepTimer.kt').exists()
assert not (k/'playback/alarm/MusicAlarmScheduler.kt').exists()
assert not (k/'lyrics/LyricsHelper.kt').exists()
assert not (k/'ui/menu/LyricsMenu.kt').exists()
menu = (k/'ui/menu/PlayerMenu.kt').read_text()
assert 'system_equalizer' not in menu
assert 'navController.navigate("equalizer")' in menu
for path in ('ui/player/Player.kt', 'ui/player/Queue.kt', 'ui/screens/settings/AppearanceSettings.kt', 'ui/screens/settings/ContentSettings.kt'):
    text = (k/path).read_text()
    assert not re.search(r'R\.string\.(?:sleep_timer|lyrics|alarm)|sleepTimer|LyricsMenu|onToggleLyrics', text), path
assert 'R.drawable.search' in (k/'MainActivity.kt').read_text()
print('PASS: removed playback features absent; integrated equalizer and history actions preserved')

player_settings = (k/'ui/screens/settings/PlayerSettings.kt').read_text()
player_keys = set(re.findall(r'remember(?:Enum)?Preference\(\s*(?:key\s*=\s*)?(\w+)', player_settings))
for key in sorted(player_keys):
    consumers = []
    for p, source in sources:
        if p.name == 'PreferenceKeys.kt':
            continue
        body = '\n'.join(line for line in source.splitlines() if not line.startswith('import '))
        if re.search(r'\b' + re.escape(key) + r'\b', body):
            consumers.append(str(p.relative_to(k)))
    assert consumers, ('Player setting without production consumer', key)
    print(f'PLAYER_SETTING: {key} -> {", ".join(consumers)}')
print(f'PASS: all {len(player_keys)} Player/audio preferences have production consumers; runtime/hardware checks remain separate')

for screen in ('AppearanceSettings.kt', 'StorageSettings.kt', 'ContentSettings.kt'):
    source = (k/'ui/screens/settings'/screen).read_text()
    keys = set(re.findall(r'remember(?:Enum)?Preference\(\s*(?:key\s*=\s*)?(\w+)', source))
    # RespectAgentPositioning is a dormant legacy binding without a visible control.
    for key in keys - {'RespectAgentPositioningKey'}:
        assert any(re.search(r'\b' + key + r'\b', '\n'.join(line for line in text.splitlines() if not line.startswith('import ')))
                   for path, text in sources if path.name != 'PreferenceKeys.kt'), (screen, key)
    print(f'PASS: {screen} preferences have production consumers (runtime coverage checked separately)')
content_source = (k/'ui/screens/settings/ContentSettings.kt').read_text()
headings = ['content_locale_section', 'content_home_section', 'content_filters_section', 'playlists', 'artist_page_settings', 'content_statistics_section', 'content_devices_section', 'content_network_section']
positions = [content_source.index('title = stringResource(R.string.' + name + ')') for name in headings]
assert positions == sorted(positions)
assert 'title = "Wrapped"' not in content_source
print('PASS: Content section order and translated headings')

for screen, headings in {
    'PlayerSettings.kt': ['settings_player_entry', 'player_devices_section', 'player_audio_quality_section', 'player_transitions_section', 'player_queue_section', 'player_shuffle_section', 'player_behavior_section'],
    'AppearanceSettings.kt': ['theme', 'appearance_display_section', 'appearance_navigation_section', 'appearance_player_section', 'mini_player', 'appearance_gestures_section', 'auto_playlists'],
}.items():
    source = (k/'ui/screens/settings'/screen).read_text()
    groups = re.findall(r'Material3SettingsGroup\(\s*title = stringResource\(R.string.(\w+)\)', source)
    # PlayerSettings uses mutually exclusive PLAYER and AUDIO branches. The
    # source order still guarantees the intended visual order in either tab.
    assert groups == headings, (screen, groups)
    assert 'title = stringResource(R.string.misc)' not in source
    print(f'PASS: {screen} coherent section order and headings')


# Guard against inert-looking controls and update shortcuts that bypass the installer.
new_actions = (k/'ui/component/NewMenuComponents.kt').read_text()
assert 'onClick: @Composable () -> Unit' not in new_actions
assert 'onClick: () -> Unit' in new_actions
assert '.clickable(enabled = enabled, onClick = onClick)' in new_actions
assert 'performAction' not in new_actions
assert 'effectiveColumns = if (LocalConfiguration.current.screenWidthDp < 420)' in new_actions
for path in ('ui/screens/settings/SettingsScreen.kt', 'ui/screens/settings/AccountSettings.kt'):
    source = (k/path).read_text()
    assert 'ApkUpdateActivity.intent(context, downloadUrl)' in source, path
    assert 'uriHandler.openUri(downloadUrl)' not in source, path
for path in ('ui/player/Queue.kt', 'ui/screens/playlist/LocalPlaylistScreen.kt'):
    source = (k/path).read_text()
    assert 'Modifier.size(48.dp).draggableHandle()' in source, path
    assert not re.search(r'onClick\s*=\s*\{\s*\}', source), path
selector = (k/'ui/component/SongDropdownSelect.kt').read_text()
assert 'onClick = { /* no-op */ }' not in selector
assert 'Text(\n                        text = stringResource(R.string.song_dropdown_more_results, remainingCount)' in selector
print('PASS: menu actions dispatch directly; compact labels, drag handles and integrated update shortcuts guarded')

# One user-facing SoundProof toggle, now in Addons, not in Lecteur/Contenu.
addon_settings = (k/'ui/screens/settings/AudioSourcesSettings.kt').read_text()
assert addon_settings.count("R.string.soundproof_skip_ai_title") >= 1
assert addon_settings.count("onCheckedChange = onSoundProofSkipAiChange") == 1
assert "SoundProofRefreshGenerationKey" in addon_settings
assert "soundProofRepository.refreshNow()" in addon_settings
assert "SoundProofSkipAiKey" not in (k/'ui/screens/settings/PlayerSettings.kt').read_text()
assert "R.string.soundproof_skip_ai_title" not in (k/'ui/screens/settings/ContentSettings.kt').read_text()
assert 'openSection("settings/audio_sources")' in (k/'ui/screens/settings/SettingsScreen.kt').read_text()
print("PASS: SoundProof has one working switch, refresh and source in Addons")

# Uploaded music remains on the account, but no upload controls or virtual
# "Téléversés" cards should appear in Bibliothèque after migration.
library = k/'ui/screens/library'
song_screen = (library/'LibrarySongsScreen.kt').read_text()
mix_screen = (library/'LibraryMixScreen.kt').read_text()
playlist_screen = (library/'LibraryPlaylistsScreen.kt').read_text()
assert 'SongFilter.UPLOADED to stringResource' not in song_screen
assert 'if (filter == SongFilter.UPLOADED) filter = SongFilter.LIBRARY' in song_screen
assert 'filePickerLauncher.launch(' not in song_screen
assert 'R.drawable.upload else R.drawable.shuffle' not in song_screen
assert 'uploadedPlaylist' not in mix_screen
assert 'uploadedPlaylist' not in playlist_screen
assert 'R.string.show_uploaded_playlist' not in (k/'ui/screens/settings/AppearanceSettings.kt').read_text()
assert 'auto_playlist/uploaded' not in mix_screen
assert 'auto_playlist/uploaded' not in playlist_screen
print('PASS: Library upload actions hidden, previous filters migrated without deleting saved music')

# Settings navigation must be idempotent; source controls must never hide
# beneath an overlaid TopAppBar.
settings = (k/'ui/screens/settings/SettingsScreen.kt').read_text()
source_screen = (k/'ui/screens/settings/AudioSourcesSettings.kt').read_text()
assert 'launchSingleTop = true' in settings
assert 'Scaffold(' in source_screen
assert 'Modifier.padding(innerPadding)' in source_screen
assert 'R.string.audio_sources_manifest_hint' in source_screen
print('PASS: settings tap navigation guarded and source controls clear of toolbar')

# Settings copy is deliberately compact, but current values, explanations of
# non-obvious controls, and privacy/destructive-action warnings remain visible.
compact_settings = k/'ui/screens/settings'
for name, keys in {
  "SettingsScreen": [
    "player_video_mode_setting",
    "audio_quality",
    "cache",
    "folder_audio_recent"
  ],
  "AppearanceSettings": [
    "theme_desc",
    "enable_dynamic_icon_desc",
    "enable_high_refresh_rate_desc",
    "enable_landscape_scaling_desc",
    "crop_album_art_desc"
  ],
  "ContentSettings": [
    "randomize_home_order_desc",
    "show_most_stats_playlists_desc"
  ],
  "PlayerSettings": [
    "google_cast_description",
    "crossfade_gapless_desc",
    "skip_silence_desc",
    "disable_load_more_when_repeat_all_desc",
    "remember_shuffle_and_repeat_desc",
    "auto_skip_next_on_error_desc",
    "auto_download_on_like_desc"
  ],
  "AudioSourcesSettings": [
    "soundproof_source_description"
  ],
  "StorageSettings": [
    "enable_song_cache_desc"
  ],
  "AndroidAutoSettings": [
    "android_auto_youtube_playlists_desc"
  ]
}.items():
    source = (compact_settings/(name + '.kt')).read_text()
    for key in keys:
        assert not re.search(r'(?:description|supportingContent)\s*=\s*\{\s*Text\(stringResource\(R\.string\.' + key + r'\)', source), (name, key)
assert 'AudioQuality.HIGH -> stringResource(R.string.audio_quality_high)' in player_settings
assert 'R.string.autoplay_desc' in player_settings and 'R.string.auto_load_more_desc' in player_settings
assert 'R.string.pause_listen_history_desc' in history
assert 'R.string.audio_sources_order' in addon_settings and 'R.string.soundproof_skip_ai_description' in addon_settings
assert 'R.string.restore_confirm_message' in (compact_settings/'BackupAndRestore.kt').read_text()
assert 'R.string.clear_offline_downloads_help' in (compact_settings/'StorageSettings.kt').read_text()
assert 'R.string.player_video_theme_setting_desc' not in (compact_settings/'PlayerVideoThemeScreen.kt').read_text()
print('PASS: compact settings copy; selected values, privacy and destructive-action warnings retained')
