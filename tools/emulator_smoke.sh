#!/usr/bin/env bash
# Runs AirScope on an Android emulator the way a person would use it, takes screenshots, and fails
# if the app crashes, freezes (ANR) or its scan service dies. Used by CI before a build is released,
# so a broken build never auto-installs on the phone.
#
# usage: emulator_smoke.sh <AirScope.apk> <output dir>
set -u
APK="$1"
OUT="$2"
PKG=com.k.airscope
mkdir -p "$OUT"
SUMMARY="$OUT/summary.txt"
: > "$SUMMARY"
FAIL=0

note() { echo "$*" | tee -a "$SUMMARY"; }
shot() { adb exec-out screencap -p > "$OUT/$1.png" 2>/dev/null; note "screenshot $1"; }
alive() { adb shell pidof "$PKG" >/dev/null 2>&1; }

# uiautomator waits for the screen to go idle; the map redraws constantly, so a dump often fails
# ("could not get idle state", ~10 s each) or leaves a truncated file. Try twice, never keep a stale or
# broken dump, record every failure, and remember where each piece of text was last seen so a button can
# still be tapped from its last known place when a dump fails.
dump_ui() {
  local try err
  for try in 1 2; do
    adb shell rm -f /sdcard/ui.xml >/dev/null 2>&1
    err=$(adb shell uiautomator dump /sdcard/ui.xml 2>&1)
    rm -f "$OUT/ui.xml"
    adb pull /sdcard/ui.xml "$OUT/ui.xml" >/dev/null 2>&1
    if python3 - "$OUT/ui.xml" "$OUT/ui-cache.tsv" <<'PY' 2>/dev/null
import re, sys, xml.etree.ElementTree as ET
path, cache = sys.argv[1:3]
root = ET.parse(path).getroot()
seen = {}
try:
    for line in open(cache, encoding="utf-8"):
        k, v = line.rstrip("\n").split("\t")
        seen[k] = v
except Exception:
    pass
for n in root.iter("node"):
    t = (n.get("text") or "").strip()
    if t and "\n" not in t and len(t) < 40:
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
        # A chip scrolled off the screen reports off-screen bounds: don't let it poison the cache.
        if x1 < 0 or y1 < 0 or x2 > 1080 or x2 <= x1:
            continue
        seen[t] = "%d %d" % ((x1 + x2) // 2, (y1 + y2) // 2)
with open(cache, "w", encoding="utf-8") as f:
    for k, v in seen.items(): f.write(k + "\t" + v + "\n")
PY
    then
      [ "$try" -gt 1 ] && echo "ui dump ok after $try tries: $err" >> "$OUT/ui-dump-errors.txt"
      return 0
    fi
    echo "ui dump try $try failed: $err" >> "$OUT/ui-dump-errors.txt"
    sleep 1
  done
  return 1
}

# Another app's "isn't responding" dialog (the emulator's own apps are slow) blocks taps: close it.
# The same dialog for AirScope is a real failure. Works on the dump already in $OUT/ui.xml.
clear_anr_dialogs() {
  for _ in 1 2 3; do
    grep -q "isn't responding" "$OUT/ui.xml" 2>/dev/null || return 0
    if grep -q "AirScope isn't responding" "$OUT/ui.xml"; then note "FAIL: AirScope isn't responding (ANR dialog)"; FAIL=1; fi
    local xy
    xy=$(python3 - "$OUT/ui.xml" <<'PY'
import re, sys, xml.etree.ElementTree as ET
for n in ET.parse(sys.argv[1]).getroot().iter("node"):
    if (n.get("text") or "").strip() in ("Close app", "Wait"):
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds"))); print((x1 + x2) // 2, (y1 + y2) // 2); break
PY
)
    [ -n "$xy" ] && adb shell input tap $xy
    sleep 1
    dump_ui || return 0
  done
}

# Find a view by its text (exact, then "contains") in the UI hierarchy and tap its center.
tap() {
  local want="$1" mode="${2:-exact}" long="${3:-}"
  local xy=""
  if dump_ui; then
    clear_anr_dialogs
    xy=$(python3 - "$OUT/ui.xml" "$want" "$mode" <<'PY'
import re, sys, xml.etree.ElementTree as ET
path, want, mode = sys.argv[1:4]
try:
    root = ET.parse(path).getroot()
except Exception:
    sys.exit(0)
for n in root.iter("node"):
    t = n.get("text") or ""
    if (mode == "exact" and t.strip() == want) or (mode == "contains" and want in t):
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
        print((x1 + x2) // 2, (y1 + y2) // 2)
        break
PY
)
    if [ -z "$xy" ]; then note "  (could not find \"$want\" on screen)"; return 1; fi
  else
    # No usable dump: tap where this text was last seen (the button bar keeps its layout between steps)
    xy=$(python3 - "$OUT/ui-cache.tsv" "$want" "$mode" <<'PY' 2>/dev/null
import sys
cache, want, mode = sys.argv[1:4]
for line in open(cache, encoding="utf-8"):
    k, v = line.rstrip("\n").split("\t")
    if (mode == "exact" and k == want) or (mode == "contains" and want in k):
        print(v); break
PY
)
    if [ -z "$xy" ]; then note "  (ui dump failed and \"$want\" was never seen: skipped, see ui-dump-errors.txt)"; return 1; fi
    note "  (ui dump failed: tapping \"$want\" where it was last seen)"
  fi
  if [ -n "$long" ]; then
    set -- $xy; adb shell input swipe "$1" "$2" "$1" "$2" 900
  else
    adb shell input tap $xy
  fi
  sleep 1.5
}

# AirScope must be the focused window. A fallback Back that landed after a dialog had already closed (the dump
# missed its "Close" button) sends the app to the launcher; the service keeps running, but every later screenshot
# then shows the home screen. Bring the app back and say so.
ensure_app() {
  if adb shell dumpsys window 2>/dev/null | grep -E "mCurrentFocus|mFocusedApp" | grep -q "$PKG"; then return 0; fi
  note "  (AirScope was not in front: relaunching it)"
  adb shell am start -n "$PKG/.MainActivity" >/dev/null 2>&1; sleep 3
}

# One of our dialogs is still up: a dialog window of this package is ty=APPLICATION (or a sub-panel), the
# activity's own window is ty=BASE_APPLICATION. Used to tell a tap that missed the dialog's button (stale cached
# position, dump failed) from one that closed it, so the later screenshots show the app, not a leftover dialog.
dialog_up() {
  adb shell dumpsys window windows 2>/dev/null | tr -d '\r' | awk -v pkg="$PKG" '
    /^ *Window #/ { ours = index($0, pkg) > 0 }
    ours && /ty=APPLICATION( |}|_PANEL|_SUB_PANEL|_ATTACHED_DIALOG)/ { found = 1 }  # not APPLICATION_STARTING (splash)
    END { exit found ? 0 : 1 }'
}

# Close a dialog: its button (Close by default), or Back when the dump can't see it. If the button tap did not
# close the dialog, press Back once. Then make sure the app is still in front.
dismiss() {
  if tap "${1:-Close}"; then
    if dialog_up; then note "  (dialog still open after tapping \"${1:-Close}\": pressing Back)"; adb shell input keyevent 4; sleep 1; fi
  else
    adb shell input keyevent 4; sleep 1
  fi
  ensure_app
}

screen_text() {
  dump_ui || return 0
  python3 -c "import sys,xml.etree.ElementTree as E; print('\n'.join(n.get('text') for n in E.parse(sys.argv[1]).getroot().iter('node') if n.get('text')))" "$OUT/ui.xml" 2>/dev/null
}

# GPS: lon lat (adb emu geo fix takes longitude first). Start near Dallas, GA.
LAT0=33.9212
LON0=-84.8410
gps() { adb emu geo fix "$2" "$1" >/dev/null 2>&1; }

# Walk a 30 m circle (~1.5 m/s) for N seconds
walk() {
  python3 - "$1" "$LAT0" "$LON0" <<'EOF' | while read -r la lo; do gps "$la" "$lo"; sleep 1; done
import math, sys
n, la0, lo0 = int(sys.argv[1]), float(sys.argv[2]), float(sys.argv[3])
for t in range(n):
    a = t / 20.0
    x, y = 30 * math.sin(a), 30 * math.cos(a)
    print("%.7f %.7f" % (la0 + y / 111320.0, lo0 + x / (111320.0 * math.cos(math.radians(la0)))))
EOF
}

# Drive in a straight line at 31 m/s (~70 mph) for N seconds
drive() {
  python3 - "$1" "$LAT0" "$LON0" <<'EOF' | while read -r la lo; do gps "$la" "$lo"; sleep 1; done
import math, sys
n, la0, lo0 = int(sys.argv[1]), float(sys.argv[2]), float(sys.argv[3])
for t in range(n):
    d = 31.0 * t
    x, y = d * math.sin(math.radians(70)), d * math.cos(math.radians(70))
    print("%.7f %.7f" % (la0 + y / 111320.0, lo0 + x / (111320.0 * math.cos(math.radians(la0)))))
EOF
}

note "== AirScope emulator smoke test =="
adb shell getprop ro.build.version.release | sed 's/^/Android /' | tee -a "$SUMMARY"
adb logcat -c
adb install -r -g "$APK" | tee -a "$SUMMARY"
for p in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION BLUETOOTH_SCAN NEARBY_WIFI_DEVICES POST_NOTIFICATIONS; do
  adb shell pm grant "$PKG" "android.permission.$p" >/dev/null 2>&1 || true
done
adb shell dumpsys deviceidle whitelist +"$PKG" >/dev/null 2>&1 || true
adb shell appops set "$PKG" REQUEST_INSTALL_PACKAGES allow >/dev/null 2>&1 || true
adb shell settings put secure location_mode 3 >/dev/null 2>&1 || true
adb shell svc wifi enable >/dev/null 2>&1 || true
# The emulator's Messages app often freezes on CI and covers the screen with a dialog.
adb shell pm disable-user --user 0 com.google.android.apps.messaging >/dev/null 2>&1 || true
gps "$LAT0" "$LON0"

note "-- launch (first run shows the setup checklist)"
adb shell am start -W -n "$PKG/.MainActivity" | grep -E "Status|TotalTime" | tee -a "$SUMMARY"
sleep 6
shot 01-setup-checklist
screen_text > "$OUT/01-setup-checklist.txt"
tap "Done"
sleep 2
# v3.7: the guide opens by itself once after the first-run setup
screen_text > "$OUT/01b-tour.txt"
if grep -q "THE SENTENCE AT THE TOP" "$OUT/01b-tour.txt" 2>/dev/null; then note "  first-run tour (guide) opened by itself ✓"; shot 01b-tour; dismiss "Got it"; else note "  first-run tour not in the dump after setup Done (check 02-main-idle.png)"; dismiss "Got it" >/dev/null 2>&1 || true; fi
sleep 1
shot 02-main-idle

note "-- the look (v3.3.3): launcher icon in the app drawer, then a cold start for the splash screen"
adb shell input keyevent KEYCODE_HOME; sleep 1.5
adb shell input swipe 540 1900 540 400 300; sleep 2
shot 02b-launcher-drawer
adb shell input keyevent KEYCODE_HOME; sleep 1
adb shell am force-stop "$PKG"; sleep 1
adb shell am start -n "$PKG/.MainActivity" >/dev/null 2>&1; sleep 0.3
shot 02c-splash
sleep 0.9
shot 02d-intro
# v3.5 intro: the loading screen covers the app for ~2 s; it must be gone by itself afterwards (no tap)
sleep 3.5
ensure_app
screen_text > "$OUT/02e-after-intro.txt"
if grep -q "AirScope loading screen" "$OUT/ui.xml" 2>/dev/null; then note "WARN: intro screen still up 4 s after launch (check 02d-intro.png / 02e)"; else note "  intro screen gone by itself ✓ (see 02d-intro.png for the art)"; fi
if grep -q "CLOSE & INSTALL" "$OUT/ui.xml" 2>/dev/null; then note "WARN: the update notice is up with nothing pending"; fi

# v3.7 friendlier: the empty list says what to do; the "?" opens the guide
screen_text > "$OUT/02-main-idle.txt"
if grep -q "Nothing listed: tap START" "$OUT/02-main-idle.txt" 2>/dev/null; then note "  empty-state line ✓"; else note "  empty-state line not in the dump (check 02-main-idle.png)"; fi
if tap "?"; then sleep 1.5; shot 02f-guide; screen_text > "$OUT/02f-guide.txt"
  if grep -q "THE SENTENCE AT THE TOP" "$OUT/02f-guide.txt" 2>/dev/null; then note "  guide dialog ✓"; else note "  guide dialog text not in the dump (check 02f-guide.png)"; fi
  dismiss "Got it"
fi
ensure_app

note "-- start scanning, walk a 30 m loop for 45 s"
tap "START"
walk 45
shot 03-scanning-walking
screen_text > "$OUT/03-scanning-walking.txt"

note "-- drive at ~70 mph for 50 s (screenshots taken while moving)"
drive 50 &
DRIVE_PID=$!
sleep 22
shot 04-highway-mid
screen_text > "$OUT/04-highway-mid.txt"
sleep 18
shot 05-highway
screen_text > "$OUT/05-highway.txt"
wait $DRIVE_PID
# Either screenshot counts: the UI-dump retries after 04-highway-mid often push 05-highway past the end of the
# simulated drive, and once the fixes stop the app rightly shows no speed (the car model stays on for a minute).
HWY=""
for f in "$OUT/04-highway-mid.txt" "$OUT/05-highway.txt"; do
  if grep -q "mph" "$f" && grep -qi "inside a car" "$f"; then HWY="$f"; break; fi
done
if [ -n "$HWY" ]; then
  note "  highway detected ✓ ($(grep -o '[0-9]* mph' "$HWY" | head -1), car distance model, $(basename "$HWY" .txt))"
else
  note "  highway NOT detected: $(cat "$OUT/04-highway-mid.txt" "$OUT/05-highway.txt" | grep -E 'GPS|auto' | head -1)"
fi

# v3.3 status line: the one sentence at the top ("On the road, busy: 23 devices, ..."). Any dump that caught it counts.
VOICE=""
for f in "$OUT"/0[3-5]-*.txt; do
  v=$(grep -oE "(At [^,:]+|On the road|Outside|Indoors|Listening)(, (quiet|busy|crowded))?: [^\"<]*" "$f" 2>/dev/null | head -1)
  if [ -n "$v" ]; then VOICE="$v ($(basename "$f" .txt))"; break; fi
done
if [ -n "$VOICE" ]; then note "  status line ✓ $VOICE"; else note "  status line not in any UI dump (dumps are flaky; check the screenshots)"; fi

# v3.4 position status: before the simulated drive the stats line must say what it waits for, never a bare "no GPS"
# ("waiting for GPS · 0/0 satellites …", "rough position ±N m", "last known position …"); after the drive it is a fix.
POS=""
for f in "$OUT"/0[2-3]-*.txt; do
  v=$(grep -oE "(waiting for GPS[^\"<]*|no position: Location[^\"<]*|rough position ±[^\"<]*|last known position[^\"<]*|GPS ±[0-9.]+ m)" "$f" 2>/dev/null | head -1)
  if [ -n "$v" ]; then POS="$v ($(basename "$f" .txt))"; break; fi
done
if [ -n "$POS" ]; then note "  position status ✓ $POS"; else note "  position status not in any early UI dump (dumps are flaky; check 02/03 screenshots for the GPS text)"; fi
if grep -qE "no GPS( |\")" "$OUT"/03-*.txt 2>/dev/null && ! grep -qE "no GPS fix" "$OUT"/03-*.txt 2>/dev/null; then
  note "  WARN: a bare 'no GPS' without the waiting text was shown"
fi

# v3.3 modes: the stats line names the mode ("Walk mode" while walking, "Drive mode" on the highway, "(pinned)" never
# in this run, since nothing pins it). Any dump that caught each counts.
MW=$(grep -lE "Walk mode" "$OUT"/03-*.txt 2>/dev/null | head -1)
MD=$(grep -lE "Drive mode" "$OUT"/0[4-5]-*.txt 2>/dev/null | head -1)
if [ -n "$MW" ] && [ -n "$MD" ]; then note "  modes ✓ Walk mode ($(basename "$MW" .txt)) then Drive mode ($(basename "$MD" .txt))"
elif [ -n "$MD" ]; then note "  modes: Drive mode seen ($(basename "$MD" .txt)); Walk mode not in any early dump (dumps are flaky; check 03-scanning-walking.png)"
else note "  modes: not in any UI dump (dumps are flaky; look for 'Drive mode' in 04-highway-mid.png)"; fi

note "-- modes, 2D view, log"
if grep -qE "tiles · [0-9]+ roads" "$OUT/03-scanning-walking.txt"; then
  note "  map tiles loaded ✓ ($(grep -oE '[0-9]+ tiles · [0-9]+ roads · [0-9]+ buildings' "$OUT/03-scanning-walking.txt" | head -1))"
else
  note "  map tiles NOT loaded: $(grep -iE 'map|tiles' "$OUT/03-scanning-walking.txt" | head -1)"
fi
note "-- scan radius: cycle through and make sure the list never empties / flickers"
BEFORE=$(screen_text | grep -c "dBm\|(mapped)")
for step in 1 2 3; do
  tap "R:" contains; sleep 2
  N=$(screen_text | grep -c "dBm\|(mapped)")
  R=$(screen_text | grep -oE "R:[A-Za-z0-9]+" | head -1)
  note "  $R -> $N rows listed (was $BEFORE)"
done
shot 05b-radius
for step in 1 2 3 4; do tap "R:" contains; sleep 1; done
note "-- search"
if tap "🔍" contains; then
  adb shell input text "flock"; sleep 1
  tap "Search"; sleep 2
  N=$(screen_text | grep -c "Flock")
  note "  search 'flock' -> $N Flock rows"
  shot 05c-search
  if tap "🔍" contains; then dismiss "Clear"; fi
fi

# Vertical centre of the chip row: from the live dump, or from where a chip was last seen when the dump failed
# (the header above the chips keeps its height between steps).
chip_row_y() {
  python3 - "$OUT/ui.xml" "$OUT/ui-cache.tsv" <<'PY'
import re, sys, xml.etree.ElementTree as ET
try:
    for n in ET.parse(sys.argv[1]).getroot().iter("node"):
        if (n.get("text") or "").strip() in ("ALL", "PHONES", "NETWORKS"):
            b = list(map(int, re.findall(r"\d+", n.get("bounds")))); print((b[1] + b[3]) // 2); sys.exit(0)
except Exception:
    pass
try:
    for line in open(sys.argv[2], encoding="utf-8"):
        k, v = line.rstrip("\n").split("\t")
        if k in ("ALL", "PHONES", "NETWORKS"):
            print(v.split()[1]); sys.exit(0)
except Exception:
    pass
print(0)
PY
}

note "-- SECURITY chip (last chip: swipe the chip row left first) and sec: search"
dump_ui; Y=$(chip_row_y)
if [ "$Y" -gt 0 ]; then
  # Honest limit: while the map redraws every frame the emulator delivers a swipe on the chip row as a tap
  # (300 ms and 900 ms gestures both selected the chip under the finger in the build 41 run and a branch run), so the row
  # rarely scrolls here. Try slowly, prove it with the screenshot, and don't pretend otherwise.
  adb shell input swipe 1000 "$Y" 60 "$Y" 900; sleep 1
  if tap "SECURITY"; then
    sleep 2; shot 05d-security-chip
    screen_text > "$OUT/05d-security.txt"
    grep -E "SECURITY:" "$OUT/05d-security.txt" | head -1 | sed 's/^/  /' | tee -a "$SUMMARY"
  else
    # Not a hard FAIL: see IDEAS.md (street-layer cache) for the fix to the cause; a person checks the screenshot.
    sleep 1; shot 05d-security-chip-missing
    note "WARN: SECURITY chip not reached (chip row did not scroll on the emulator; check 05d-security-chip-missing.png)"
  fi
  adb shell input swipe 60 "$Y" 1000 "$Y" 900; sleep 1
  tap "ALL" || note "  (could not return to ALL)"
else
  note "  (chip row not found: SECURITY chip step skipped)"
fi

note "-- view modes"
ensure_app
tap "3D"; sleep 3; shot 06-view-drive
tap "DRIVE"; sleep 3; shot 07-view-radar
tap "RADAR"; sleep 3; shot 07b-view-map
tap "MAP"; sleep 2
tap "LOG"; shot 08-log; screen_text > "$OUT/08-log.txt"
# v3.3 modes: the switch into Drive is logged exactly once per switch (the drive happened once).
NM=$(grep -cE "Drive mode: " "$OUT/08-log.txt" 2>/dev/null || true)
if [ "${NM:-0}" = "1" ]; then note "  modes: the Drive switch was logged once ✓"
elif [ "${NM:-0}" -gt 1 ]; then note "WARN: 'Drive mode:' logged $NM times in one drive (flapping? check 08-log.png)"
else note "  modes: no 'Drive mode:' line in the log dump (dumps are flaky; check 08-log.png)"; fi
tap "RADAR"

note "-- device details (long-press the first list row)"
if tap "dBm" contains long; then sleep 1.5; shot 09-device-details; adb shell input keyevent 4; sleep 1; fi
if tap "dBm" contains; then sleep 2; shot 10-tracking; fi

note "-- updates screen + check (anonymous GitHub API)"
ensure_app
if tap "MORE ▾"; then
  if tap "Updates…"; then
    tap "Check now"; sleep 8
    shot 11-updates
    screen_text > "$OUT/11-updates.txt"
    grep -E "Result|Signed|one-time" "$OUT/11-updates.txt" | sed 's/^/  /' | tee -a "$SUMMARY"
    dismiss
  fi
fi

note "-- diagnostics + network test"
if tap "MORE ▾"; then
  if tap "Diagnostics"; then
    shot 11b-diagnostics
    # Each probe can take 10 s to connect + 20 s to read and there are four (tiles, two Overpass servers, GitHub),
    # so on a runner whose network drops connections slowly the result can take up to 120 s: poll (150 s) for the verdict
    # line. (Anchored: the map status line above it can say "map server unreachable".)
    tap "Test network"
    for i in $(seq 15); do
      sleep 10
      screen_text > "$OUT/11c-diagnostics.txt"
      grep -qE "^(All reachable|Nothing reachable|Some services)" "$OUT/11c-diagnostics.txt" && break
    done
    grep -qE "^(All reachable|Nothing reachable|Some services)" "$OUT/11c-diagnostics.txt" || note "  network test gave no result within 150 s (or the UI dump failed)"
    shot 11c-diagnostics-network
    grep -E "^(Map tiles|ALPR data|Updates \(GitHub\)|All reachable|Nothing reachable|Some services|Georgia data)" "$OUT/11c-diagnostics.txt" | sed 's/^/  /' | tee -a "$SUMMARY"
    # Street-layer cache (v3.0): while the camera rests, frames replay one recorded street layer. The share should be high
    # after the long still stretches of this test; "0%" with many frames would mean the cache never engages.
    if grep -qE "^Drawing:" "$OUT/11c-diagnostics.txt"; then
      grep -E "^(Drawing:|Street layer on the UI thread:)" "$OUT/11c-diagnostics.txt" | sed 's/^/  /' | tee -a "$SUMMARY"
      grep -qE "^Drawing: 0% of [0-9]{3,}" "$OUT/11c-diagnostics.txt" && note "  WARN: street-layer cache never engaged"
    else note "  (Drawing line not in the dump)"; fi
    dismiss
  fi
fi
if tap "MORE ▾"; then
  if tap "Session log (seen again)"; then shot 11d-session-log; dismiss; fi
fi
note "-- names on your Wi-Fi (mDNS/SSDP receive-only; the emulator network has none, the dialog must still open)"
if tap "MORE ▾"; then
  if tap "On your Wi-Fi" contains; then
    sleep 1; shot 11e-lan-names
    screen_text > "$OUT/11e-lan-names.txt"
    grep -E "Listening|OFF|Nothing heard|can't listen" "$OUT/11e-lan-names.txt" | head -2 | sed 's/^/  /' | tee -a "$SUMMARY"
    dismiss
  fi
fi

note "-- security log + places dialogs"
ensure_app
if tap "MORE ▾"; then
  if tap "Security log" contains; then sleep 1; shot 11f-security-log; dismiss; fi
fi
if tap "MORE ▾"; then
  if tap "Places: home" contains; then
    sleep 1; shot 11g-places
    if tap "Add this place" contains; then sleep 1; tap "Save"; sleep 1; fi
    dismiss
    if tap "MORE ▾"; then if tap "Places: home" contains; then
      sleep 1; shot 11h-places-added; screen_text > "$OUT/11h-places.txt"
      grep -qE "Home" "$OUT/11h-places.txt" && grep -E "Home|learning|fix" "$OUT/11h-places.txt" | head -2 | sed 's/^/  /' | tee -a "$SUMMARY" || note "WARN: place 'Home' not listed after Save (check 11h-places-added.png; the mock GPS fix may be too rough)"
      dismiss
    fi; fi
  fi
fi

note "-- trip report so far (MORE): the v3.1 card while scanning"
ensure_app
if tap "MORE ▾"; then
  if tap "Trip report so far" contains; then
    sleep 2; shot 11i-trip-so-far; screen_text > "$OUT/11i-trip-so-far.txt"
    if grep -q "Trip so far" "$OUT/11i-trip-so-far.txt"; then grep -E "^Trip so far|^Distance|^Devices|^Followed|^Cameras" "$OUT/11i-trip-so-far.txt" | head -5 | sed 's/^/  /' | tee -a "$SUMMARY"
    else note "  (trip-so-far text not in the dump: check 11i-trip-so-far.png)"; fi
    dismiss
  fi
fi
# v3.6 Georgia data: the dialog from MORE, and whether the auto-download ran (emulator Wi-Fi is unmetered)
note "-- Georgia cameras & police (MORE): statewide data (v3.6)"
ensure_app
if tap "MORE ▾"; then
  if tap "Georgia cameras" contains; then
    sleep 2; shot 11k-georgia; screen_text > "$OUT/11k-georgia.txt"
    GA=$(grep -oE "([0-9,]+ mapped in Georgia[^\"<]{0,160}|No Georgia data[^\"<]{0,80}|Downloading Georgia data[^\"<]{0,80})" "$OUT/11k-georgia.txt" | head -1)
    if [ -n "$GA" ]; then note "  Georgia data: $GA"; else note "  (Georgia dialog text not in the dump: check 11k-georgia.png)"; fi
    dismiss "Close"
  else note "  (Georgia menu item not found: dumps are flaky)"; dismiss; fi
fi

# v3.3 modes: a marked place was just added here, so after the 20 s settle the stats line should say Home mode.
sleep 22; screen_text > "$OUT/11j-home-mode.txt"
if grep -q "Home mode" "$OUT/11j-home-mode.txt"; then note "  modes: Home mode at the marked place ✓"
elif grep -q "Drive mode" "$OUT/11j-home-mode.txt"; then note "  modes: still Drive mode after marking a place (the car model is held for a minute after the drive; a car wins over a place)"
elif grep -q "Walk mode" "$OUT/11j-home-mode.txt"; then note "WARN: a place was marked here but the stats line says Walk mode (check 11h-places-added.png: was the place saved?)"
else note "  modes: stats line not in the dump after marking a place (dumps are flaky)"; fi

note "-- alert kinds (v3.3.2): four channels with their own vibration + sound; the Flock alert must sit on the camera channel"
adb shell dumpsys notification --noredact > "$OUT/notification-state.txt" 2>/dev/null || adb shell dumpsys notification > "$OUT/notification-state.txt" 2>/dev/null || true
CHANS=$(tr -d '\r' < "$OUT/notification-state.txt" | grep -oE "mId='alerts_[a-z]+'" | sed "s/mId=//; s/'//g" | sort -u | tr '\n' ' ')
if [ -n "$CHANS" ]; then
  note "  alert channels: $CHANS"
  for k in following attack camera watch; do echo "$CHANS" | grep -q "alerts_$k" || note "WARN: alert channel alerts_$k missing"; done
else note "  (alert channels not found in dumpsys notification: format may differ; check notification-state.txt)"; fi
if tap "MORE ▾"; then
  screen_text > "$OUT/11k-more-menu.txt"
  grep -q "Alert sounds" "$OUT/11k-more-menu.txt" && note "  MORE has 'Alert sounds & vibration…' ✓" || note "  (Alert sounds line not in the menu dump: dumps are flaky)"
  if tap "Alert sounds" contains; then sleep 2; shot 11k-alert-settings; adb shell input keyevent 4; sleep 1; ensure_app; else adb shell input keyevent 4; sleep 1; fi
fi

note "-- web HUD"
ensure_app
if tap "HUD"; then HUD_OPENED=1; else HUD_OPENED=; fi; sleep 3
URL=$(screen_text | grep -oE "http://[0-9.]+:8787/\?k=[A-Za-z0-9_-]+" | head -1)
shot 12-hud-dialog
# Only dismiss when the dialog did open: a blind Back on the main screen closes the app to the launcher, which
# made 13-after-screen-off / 14-stopped show the home screen instead of AirScope (the service still ran).
if [ -n "$HUD_OPENED" ] || [ -n "$URL" ]; then dismiss "OK"; else note "  (HUD dialog not opened: HUD button disabled, nothing to dismiss)"; fi
if [ -n "$URL" ]; then
  KEY="${URL##*k=}"
  adb forward tcp:8787 tcp:8787 >/dev/null
  CODE=$(curl -s -o "$OUT/hud-state.json" -w "%{http_code}" "http://127.0.0.1:8787/api/state?k=$KEY")
  BAD=$(curl -s -o /dev/null -w "%{http_code}" "http://127.0.0.1:8787/api/state?k=wrong")
  PAGE=$(curl -s -o /dev/null -w "%{http_code}" "http://127.0.0.1:8787/?k=$KEY")
  note "  HUD /api/state=$CODE  page=$PAGE  wrong-key=$BAD"
  python3 -c "import json,sys; d=json.load(open(sys.argv[1])); print('  HUD JSON ok:', len(d.get('devices',[])), 'devices, me =', d.get('me'))" "$OUT/hud-state.json" 2>&1 | tee -a "$SUMMARY"
  [ "$CODE" = "200" ] && [ "$BAD" != "200" ] || { note "FAIL: HUD did not answer correctly"; FAIL=1; }
  # v3.3.4: the HUD state carries the phone's own status sentence and scan mode, so the web HUD repeats them
  python3 - "$OUT/hud-state.json" <<'PY' 2>&1 | tee -a "$SUMMARY"
import json, sys
d = json.load(open(sys.argv[1]))
v = d.get('voice'); m = d.get('mode')
if v and v.get('text') and v.get('tone') in ('CALM', 'WATCH', 'ALERT') and m:
    print('  HUD voice ✓', v['tone'], v['text'], '·', m, 'mode', '(auto)' if d.get('modeAuto') else '(pinned)')
else:
    print('  FAIL: HUD state has no voice/mode:', v, m)
PY
  grep -q 'FAIL: HUD state has no voice' "$SUMMARY" && { note "FAIL: the HUD state must carry the phone's status sentence and mode"; FAIL=1; }
  # The emulator's own Wi-Fi (AndroidWifi, the network the emulator is joined to) must read as "joined", not as a
  # stranger's hotspot that followed the simulated drive (informational: the BSSID can be withheld on some images)
  python3 - "$OUT/hud-state.json" <<'PY' 2>&1 | tee -a "$SUMMARY"
import json, sys
d = json.load(open(sys.argv[1]))
w = [x for x in d.get('devices', []) if x.get('kind') == 'WIFI' and 'AndroidWifi' in x.get('name', '')]
if not w: print('  joined network: AndroidWifi not in the HUD list (skipped)')
else:
    x = w[0]; fl = x.get('flags', [])
    joined = any(f.startswith('The Wi-Fi network this phone is joined to') for f in fl)
    # v3.2: a network left minutes ago keeps its joined reading for 15 min (the emulator's Wi-Fi drops now and then)
    left = any(f.startswith('The Wi-Fi network this phone was joined to until') for f in fl)
    following = any(f.startswith('Hotspot moving with you') or f.startswith('Mobile hotspot nearby') for f in fl)
    state = 'joined' if joined else ('left recently (grace)' if left else 'NOT marked as joined')
    print('  joined network: AndroidWifi', x.get('level'), state, '(still scored as following)' if following else '', fl)
PY
else
  note "  (no HUD URL shown: emulator Wi-Fi may be off)"
fi
tap "HUD"

note "-- screen off for 40 s while moving (scan must keep running)"
ensure_app
adb shell input keyevent 26
walk 40
adb shell input keyevent 224
sleep 2
adb shell wm dismiss-keyguard >/dev/null 2>&1 || true
adb shell input keyevent 82 >/dev/null 2>&1 || true
sleep 2
shot 13-after-screen-off
if adb shell dumpsys activity services "$PKG" | grep -q "ScanService"; then note "  scan service still running ✓"; else note "FAIL: scan service died with the screen off"; FAIL=1; fi

# The STOP button must really stop the scan: a cached tap position can be a line off when the status text above
# the buttons wrapped differently (then the tap lands on a label and the scan keeps running). Tap, check that the
# scan service went away, and try the rows just below / above the remembered spot before giving up.
stop_scan() {
  local xy dy
  tap "STOP" || true
  sleep 3
  if ! adb shell dumpsys activity services "$PKG" | grep -q "ScanService"; then return 0; fi
  xy=$(grep -P "^STOP\t" "$OUT/ui-cache.tsv" 2>/dev/null | head -1 | cut -f2)
  [ -n "$xy" ] || return 1
  set -- $xy
  for dy in 45 90 -45 135; do
    note "  (scan still running after tapping STOP: trying $dy px further down)"
    adb shell input tap "$1" $(( $2 + dy ))
    sleep 3
    adb shell dumpsys activity services "$PKG" | grep -q "ScanService" || return 0
  done
  return 1
}

note "-- stop scanning: the trip report card must open by itself (v3.1)"
if stop_scan; then note "  scan stopped ✓"; else note "WARN: STOP could not be pressed (scan still running)"; fi
sleep 2
shot 14-stopped
screen_text > "$OUT/14-trip-report.txt"
if grep -q "^Trip ·" "$OUT/14-trip-report.txt"; then
  note "  trip report shown after STOP ✓"
  grep -E "^Trip ·|^Distance|^Devices|^Followed|^Security|^Networks|^Cameras" "$OUT/14-trip-report.txt" | head -7 | sed 's/^/  /' | tee -a "$SUMMARY"
  dismiss
else
  note "WARN: trip report card not seen after STOP (check 14-stopped.png; the ui dump may have failed)"
  if dialog_up; then adb shell input keyevent 4; sleep 1; fi
fi
shot 15-after-report

# v3.4 rough position: START again minutes after the last simulated fix, with no new one. The app must not sit at a
# bare "no GPS" or show the old fix as live: it should say "last known position, N min ago (±X)" (the fix is minutes
# old) or, failing that, a waiting text that names the satellites / open sky. Informational unless it claims a live fix.
note "-- restart the scan without a new fix: last known / waiting text (v3.4)"
ensure_app
dismiss "Close" >/dev/null 2>&1 || true
# If the STOP above missed (dump blindness), the START/STOP button still reads STOP: stop first, then start.
if adb shell dumpsys activity services "$PKG" | grep -q "ScanService"; then stop_scan >/dev/null 2>&1 || true; dismiss "Close" >/dev/null 2>&1 || true; fi
tap "START"; sleep 4
shot 16-restart-no-fix
screen_text > "$OUT/16-restart-no-fix.txt"
RP=$(grep -oE "(last known position[^\"<]*|rough position ±[^\"<]*|waiting for GPS[^\"<]*|no position: Location[^\"<]*)" "$OUT/16-restart-no-fix.txt" 2>/dev/null | head -1)
if [ -n "$RP" ]; then note "  restart without a fix ✓ $RP"
elif grep -qE "GPS ±[0-9.]+ m" "$OUT/16-restart-no-fix.txt" 2>/dev/null; then note "  restart: the emulator's GPS re-sent its last fix live (normal here: it repeats 'geo fix' forever), so the rough path is covered by the logic tests only: $(grep -oE 'GPS ±[^\"<]{0,40}' "$OUT/16-restart-no-fix.txt" | head -1)"
else note "  restart without a fix: text not in the dump (dumps are flaky; check 16-restart-no-fix.png)"; fi
stop_scan >/dev/null 2>&1 || true
dismiss "OK" >/dev/null 2>&1 || true
# Alert kinds, second look: the mapped-camera alert often fires late in the run (the camera map loads slowly on the
# runner), so the posted records are read here, at the very end. Records print the channel as
# "Notification(channel=alerts_camera" or "mChannel=NotificationChannel{mId='alerts_camera'"; the dismissed-archive
# section repeats them, so counts can be inflated.
adb shell dumpsys notification --noredact > "$OUT/notification-state-end.txt" 2>/dev/null || adb shell dumpsys notification > "$OUT/notification-state-end.txt" 2>/dev/null || true
POSTED=$(tr -d '\r' < "$OUT/notification-state-end.txt" | grep -oE "[cC]hannel=(NotificationChannel\{mId=')?alerts_[a-z]+" | grep -oE "alerts_[a-z]+" | sort | uniq -c | tr -s ' ' | tr '\n' ';')
if [ -n "$POSTED" ]; then
  note "  alerts posted by kind: $POSTED"
  echo "$POSTED" | grep -q "alerts_camera" && note "  camera alert on the camera channel ✓" || note "WARN: alerts were posted but none on alerts_camera (check 14-trip-report.txt for a camera alert)"
elif grep -q "Mapped cameras alerted: [1-9]" "$OUT/14-trip-report.txt" 2>/dev/null; then note "WARN: the trip report counts a camera alert but no alert record is in the notification dump (check notification-state-end.txt)"
else note "  (no alert posted this run: no camera alert in the trip report either)"; fi

note "== results =="
adb logcat -d -v time > "$OUT/logcat-full.txt"
adb logcat -d -b crash -v time > "$OUT/logcat-crash.txt"
adb shell dumpsys gfxinfo "$PKG" > "$OUT/gfxinfo.txt"
adb shell dumpsys window windows > "$OUT/window-state.txt" 2>/dev/null || true  # what dialog_up() reads
adb shell dumpsys meminfo "$PKG" > "$OUT/meminfo.txt"
grep -E "Total frames rendered|Janky frames|50th percentile|90th percentile|99th percentile" "$OUT/gfxinfo.txt" | head -5 | sed 's/^/  /' | tee -a "$SUMMARY"
grep -E "TOTAL PSS|TOTAL:" "$OUT/meminfo.txt" | head -1 | sed 's/^/  memory /' | tee -a "$SUMMARY"
grep -E "AirScope|airscope" "$OUT/logcat-full.txt" | grep -iE " W/| E/" | grep -v "uiautomator" > "$OUT/logcat-app-warnings.txt"
note "  app warnings/errors in log: $(wc -l < "$OUT/logcat-app-warnings.txt")"
[ -f "$OUT/ui-dump-errors.txt" ] && note "  ui dump retries/failures: $(wc -l < "$OUT/ui-dump-errors.txt") (ui-dump-errors.txt)"

if grep -q "Process: $PKG" "$OUT/logcat-crash.txt" || grep -A2 "FATAL EXCEPTION" "$OUT/logcat-full.txt" | grep -q "$PKG"; then
  note "FAIL: AirScope crashed"
  grep -A30 "FATAL EXCEPTION" "$OUT/logcat-full.txt" | head -60 >> "$SUMMARY"
  FAIL=1
fi
if grep -q "ANR in $PKG" "$OUT/logcat-full.txt"; then note "FAIL: AirScope froze (ANR)"; FAIL=1; fi
if ! alive; then note "FAIL: AirScope is not running at the end"; FAIL=1; fi
# v3.6: the statewide download writes one logcat line when it finishes (or fails); the UI dumps are too flaky to rely on
GAL=$(adb logcat -d -s AirScope:I 2>/dev/null | grep -oE "Georgia data.*" | tail -1)
if [ -n "$GAL" ]; then note "  Georgia data (logcat): $GAL"; else note "  Georgia data: no download finished during the run (servers slow, or the 9 cells took longer than the test)"; fi
[ "$FAIL" = 0 ] && note "PASS: no crashes, no freezes, scan survived screen-off"
exit $FAIL
