#!/usr/bin/env bash
# Touches the controls of every screen (ButtonCrawlInstrumentedTest) and prints
# what each one did. Arguments: names of the tests to run.
set -uo pipefail
package=${SMOKE_PACKAGE:-fr.makoff.music.debug}
mkdir -p crawl-results
adb() { command timeout --kill-after=5s 90s adb "$@"; }
adb install "$(find apk-gms -name '*.apk' -print -quit)" || exit 1
adb install "$(find apk-tests -name '*.apk' -print -quit)" || exit 1
for permission in POST_NOTIFICATIONS RECORD_AUDIO READ_MEDIA_AUDIO; do
  adb shell pm grant "$package" "android.permission.$permission" || true
done
adb logcat -G 16M || true
failed=0
for name in "$@"; do
  adb shell pm clear "$package" || true
  adb shell pm grant "$package" android.permission.POST_NOTIFICATIONS || true
  adb shell pm grant "$package" android.permission.RECORD_AUDIO || true
  adb logcat -c || true
  command timeout 640s adb shell am instrument -w -r -e class "fr.makoff.music.ButtonCrawlInstrumentedTest#$name" \
    "$package.test/androidx.test.runner.AndroidJUnitRunner" > "crawl-results/$name.txt" 2>&1
  adb logcat -d > "crawl-results/$name-logcat.txt" || true
  echo "=== $name"
  adb pull "/sdcard/Android/data/$package/files/screens" crawl-results/ 2>/dev/null
  # TEMPORARY visual review, removed before merging.
  for shot in crawl-results/screens/*.webp; do [ -f "$shot" ] && { echo "SHOT_BEGIN $shot"; base64 -w 3000 "$shot"; echo "SHOT_END"; }; done
  grep -F ' ButtonCrawl' "crawl-results/$name-logcat.txt" | sed 's/^.* ButtonCrawl *: //'
  grep -F 'home() ' "crawl-results/$name-logcat.txt" | cut -c1-200 | head -20
  if ! grep -Eq 'OK \(1 test\)' "crawl-results/$name.txt"; then
    failed=1
    echo "::error::$name a échoué"
    grep -vE 'INSTRUMENTATION_STATUS: (class|id|numtests|test|current)' "crawl-results/$name.txt" | head -60
    grep -A 40 -E 'FATAL EXCEPTION|ANR in' "crawl-results/$name-logcat.txt" | cut -c1-260 | head -120
    adb exec-out screencap -p > "crawl-results/$name.png" || true
  fi
done
exit "$failed"
