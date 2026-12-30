#!/usr/bin/env bash
# Checks the third-party services used by the app against the real servers.
# Songs are 30-second public previews, degraded like a phone microphone in a noisy room; nothing is kept.
set -uo pipefail
status=0
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
command -v ffmpeg >/dev/null || { sudo apt-get update -qq && sudo apt-get install -y -qq ffmpeg >/dev/null; }

report() { # name, command...
  local name=$1; shift
  if "$@"; then echo "SERVICE_OK $name"; else echo "::warning::$name ne répond pas comme prévu"; status=1; fi
}
fetch() { curl -fsSL --retry 2 --max-time 30 "$@"; }

prepare_song() { # search terms, expected words of the title
  local preview
  preview=$(fetch -G --data-urlencode "term=$1" -d media=music -d entity=song -d limit=1 https://itunes.apple.com/search |
    jq -er '.results[0].previewUrl') && fetch "$preview" -o "$work/preview.m4a" || return 1
  ffmpeg -loglevel error -y -i "$work/preview.m4a" -ac 1 -ar 16000 -t 20 -f s16le "$work/16000_direct_$2.pcm"
  ffmpeg -loglevel error -y -i "$work/preview.m4a" -f lavfi -i "anoisesrc=color=pink:amplitude=0.1" \
    -filter_complex "[0:a]pan=mono|c0=0.5*c0+0.5*c1,highpass=f=200,lowpass=f=7000,volume=0.3[m];[m][1:a]amix=inputs=2:duration=first:normalize=0" \
    -ac 1 -ar 44100 -t 20 -f s16le "$work/44100_micro_$2.pcm"
}
report "iTunes (extrait 1)" prepare_song "Daft Punk Get Lucky" "Get Lucky"
report "iTunes (extrait 2)" prepare_song "Stromae Alors on danse" "Alors on danse"
report "iTunes (extrait 3)" prepare_song "Adele Rolling in the Deep" "Rolling in the Deep"

shazam() {
  SHAZAM_LIVE_DIR="$work" ./gradlew :app:testFossDebugUnitTest --tests '*ShazamLiveTest' --rerun -i > "$work/shazam.log" 2>&1
  local result=$?
  grep -E 'SHAZAM_LIVE|Not identified|No recording' "$work/shazam.log" | sort -u
  return $result
}
report "Shazam" shazam

old_audio() {
  OLD_AUDIO_LIVE=1 ./gradlew :app:testFossDebugUnitTest --tests '*OldAudioLiveTest' --rerun -i > "$work/old-audio.log" 2>&1
  local result=$?
  grep -E 'OLD_AUDIO_LIVE|AssertionError|HttpException' "$work/old-audio.log" | sort -u
  return $result
}
report "Recherche YouTube Music (anciens sons)" old_audio

likes() { fetch 'https://returnyoutubedislikeapi.com/Votes?videoId=kJQP7kiw5Fk' | jq -e '.likes >= 0 and .dislikes >= 0 and .viewCount >= 0'; }
report "Return YouTube Dislike" likes

soundproof() {
  fetch https://raw.githubusercontent.com/NuclearBlox/SoundProof-Dumps/main/data/artists.json -o "$work/artists.json" &&
    jq -e 'length > 100 and (.[0] | has("name") and has("human_votes") and has("ai_votes"))' "$work/artists.json" &&
    [ "$(stat -c %s "$work/artists.json")" -lt $((32 * 1024 * 1024)) ]
}
report "SoundProof" soundproof

autoeq() {
  fetch https://api.github.com/repos/jaakkopasanen/AutoEq/git/trees/master |
    jq -e '.truncated == false and any(.tree[]; .path == "results" and .type == "tree")'
}
report "AutoEQ" autoeq
exit $status
