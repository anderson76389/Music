#!/usr/bin/env bash
set -euo pipefail
package=fr.makoff.music
mkdir -p smoke-results
adb uninstall "$package" >/dev/null 2>&1 || true
if [[ -f previous-apk/Apple.Music-x86_64.apk ]]; then
  adb install previous-apk/Apple.Music-x86_64.apk
  adb install -r dist/Metrolist.apk
  adb shell dumpsys package "$package" > smoke-results/compact-to-universal.txt
  adb uninstall "$package"
fi
adb install "$PREVIOUS_APK"
adb shell dumpsys package "$package" > smoke-results/upgrade-before.txt
# Stage the actual older package in the updater-owned directory, as on a phone.
# Provision this fixture from the emulator's backing storage. The shell user's
# /sdcard view on API 30 cannot see another package's private directories.
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
echo "Preparing upgrade fixture on CI emulator only"
adb root
timeout 45s adb wait-for-device
test "$(adb shell id -u | tr -d '\r')" = 0
update_dir="/data/media/0/Android/data/$package/files/Download/updates"
adb shell mkdir -p "$update_dir"
adb push "$PREVIOUS_APK" "$update_dir/previous.apk"
package_dir="/data/media/0/Android/data/$package"
adb shell "touch '$update_dir/keep.txt' && chown -R media_rw:media_rw '$package_dir' && restorecon -R '$package_dir'"
adb shell "test -s '$update_dir/previous.apk' && test -f '$update_dir/keep.txt'"
echo "UPGRADE_FIXTURE_OK: old APK and unrelated sentinel exist before replacement"
adb install -r dist/Metrolist.apk
adb shell dumpsys package "$package" > smoke-results/upgrade-after.txt
# The universal APK must be replaceable by the compact APK with exactly the
# same package ID, version code and signing certificate. This also exercises
# upgrading from an older universal installation to a per-ABI installation.
adb install -r dist/Apple.Music-x86_64.apk
adb shell dumpsys package "$package" > smoke-results/upgrade-compact-x86_64.txt
adb install -r dist/Metrolist.apk
compat_work=$(mktemp -d)
mkdir -p "$compat_work/classes" "$compat_work/dex"
javac -cp "$ANDROID_HOME/platforms/android-37.0/android.jar" -d "$compat_work/classes" scripts/compat/QueueFormatProbe.java scripts/compat/DownloadEngineProbe.java
jar cf "$compat_work/probe.jar" -C "$compat_work/classes" .
"$ANDROID_HOME/build-tools/36.0.0/d8" --lib "$ANDROID_HOME/platforms/android-37.0/android.jar" --min-api 26 --output "$compat_work/dex" "$compat_work/probe.jar"
adb push "$compat_work/dex/classes.dex" /data/local/tmp/music-queue-compat.dex
adb push "$PREVIOUS_APK" /data/local/tmp/music-queue-previous.apk
adb push dist/Metrolist.apk /data/local/tmp/music-queue-current.apk
adb shell CLASSPATH=/data/local/tmp/music-queue-compat.dex app_process /system/bin fr.makoff.music.compat.QueueFormatProbe /data/local/tmp/music-queue-previous.apk /data/local/tmp/music-queue-current.apk | tee smoke-results/queue-upgrade.txt
grep -q QUEUE_UPGRADE_OK smoke-results/queue-upgrade.txt
# Diagnose the old APK separately; only a working current release may be published.
adb shell CLASSPATH=/data/local/tmp/music-queue-compat.dex app_process /system/bin fr.makoff.music.compat.DownloadEngineProbe /data/local/tmp/music-queue-previous.apk diagnose | tee smoke-results/engine-previous.txt
adb shell CLASSPATH=/data/local/tmp/music-queue-compat.dex app_process /system/bin fr.makoff.music.compat.DownloadEngineProbe /data/local/tmp/music-queue-current.apk | tee smoke-results/engine-current.txt
grep -q RELEASE_ENGINE_ZIP_OK smoke-results/engine-current.txt
rm -rf "$compat_work"
python3 - <<'PY'
from pathlib import Path
import os
import re
before = Path('smoke-results/upgrade-before.txt').read_text()
after = Path('smoke-results/upgrade-after.txt').read_text()
compact = Path('smoke-results/upgrade-compact-x86_64.txt').read_text()
def value(text, key):
    return re.search(rf'{key}=([^\s]+)', text).group(1)
assert int(value(after, 'versionCode')) == int(os.environ['MUSIC_VERSION_CODE'])
assert int(value(after, 'versionCode')) > int(value(before, 'versionCode'))
assert value(compact, 'versionCode') == value(after, 'versionCode')
assert re.search(r'firstInstallTime=(.*)', before).group(1) == re.search(r'firstInstallTime=(.*)', after).group(1)
print('UPGRADE_OK: même installation, même signature acceptée, versionCode supérieur')
PY
adb logcat -c
adb shell am start -W -n "$package/fr.makoff.music.MainActivity"
sleep 10
adb shell pidof "$package"
for attempt in {1..30}; do
    if adb shell "test ! -e '$update_dir/previous.apk' && test -f '$update_dir/keep.txt'"; then break; fi
    sleep 1
done
if ! adb shell "test ! -e '$update_dir/previous.apk' && test -f '$update_dir/keep.txt'"; then
    adb shell ls -la "$update_dir" || true
    adb logcat -d -s MusicUpdater:V > smoke-results/upgrade-cleanup-diagnostics.txt || true
    echo "::error::Upgrade did not reclaim the obsolete installer while preserving the unrelated file"
    exit 1
fi
echo "UPDATE_STORAGE_OK: old APK reclaimed, unrelated file preserved"
adb logcat -d > smoke-results/upgrade-logcat.txt
! grep -Fq "Process: $package," smoke-results/upgrade-logcat.txt
