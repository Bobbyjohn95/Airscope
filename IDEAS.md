# AirScope roadmap

K's direction (2026-12-05, in chat): build everything below, in a professional manner, with the app's productivity,
potential and personality as the goal. Ship when green (CI, emulator screenshots, independent review), no waiting for
a yes per item. Small cosmetic polish does not get its own release any more; it rides along with real work.

How an item moves: one branch per item, it may take several daily runs; merged only when the whole item works.
Each release gets a "What's new" entry in README.md written for a person, not a changelog. Daily run notes live in
the project log (and `docs/coworker-history.md` for the old ones), not here.

## Queue (in order)

K's asks of 2026-12-22 (in chat, all approved; build in this order, one release per item when green):

### A. Location: "waiting for GPS" on the phone
- **What:** the app sat at "waiting for GPS" on K's phone. Causes found in GeoTracker: fixes worse than ±150 m were
  thrown away (a first GPS fix or GrapheneOS network location is often ±200 m–2 km, so nothing ever showed), a
  last-known position older than 2 min was ignored, the fused provider (Android 12+, no Play Services needed) was
  never asked, and the status never said why (Location off? no satellites? indoors?). Fix: keep the precise path as it
  is (device placement still needs ±20 m), add a "rough position" (±N m, from network / fused / last known) that
  centres the map and loads the camera data, and a status that says what it is waiting for and what to do.
- **Status:** shipped 2026-12-22 as build 127 (README "v3.4"); 5 green branch runs, opus review of the diff + three
  sonnet whole-app bug hunts, 14 verified defects fixed in the same release (see README). Judgement calls from the
  hunt are under "Parked" for K.

### B. Georgia statewide surveillance data ("scan all of Georgia for more of everything")
- **What:** every mapped surveillance device in the state of Georgia (US), all types (ALPR, gunshot detectors, CCTV,
  traffic, speed, Flock/Axon where tagged), kept on the phone for offline use, instead of only ALPR + gunshot within
  8 km of the fix. Same Overpass source (no new host), one statewide query per type, cached; the 8 km query stays as the
  live refresh. Map and alerts tell the types apart (a CCTV is not an ALPR). Size: ~300 lines + tests.
- **Status:** built 2026-12-22 (branch `statewide-georgia`, README "v3.6"): emulator run 2 downloaded the whole state
  by itself (13,823 nodes: 12,308 ALPR, 508 gunshot detectors, 52 speed cameras, 556 CCTV, 133 traffic, 265 police
  stations); sonnet review adopted. Shipped 2026-12-22 as build 145 (4 green branch runs + main's run; Overpass was
  down for the last three, the app logged it honestly and retries).

### C. Cyberpunk look + friendlier, more helpful UI
- **What:** full restyle (K: "cybernetic and cyber punk like"): neon palette (magenta / cyan / acid green), scanline
  and glow effects where they cost nothing, angular panels, monospace HUD type; across the app, the map and the web
  HUD. Plus "more user friendly and helpful": plain-words explanations next to every number, a first-run tour, the
  setup checklist that says what to do, fewer taps to the common things (START, mode, trip report, places).
  Build 2 variants through the emulator and show K screenshots. Size: large, several runs; the look and the
  usability pieces may ship separately.
- **Status:** first piece built 2026-12-22 (branch `cyberpunk-look`, README "v3.7": the look + the guide + empty
  states); shipped 2026-12-22 as build 148 (sonnet review adopted; 3 green branch runs + main's run). Still to come under C: a first-run tour with pictures, "what this means" lines in the details sheet, fewer
  taps to trip report / places, and K's verdict on the look (screenshots in the Sunday roundup).

### D. Standing rule (K, 2026-12-22): test the entire app before every release
- Before anything is merged to main: a full-app test pass, every time: the JVM suites, a bug hunt of the whole app by
  independent agents on a different model (briefed with the code, not conclusions), and at least THREE green emulator
  runs of the release branch with every screenshot read by eye. Fix what turns up first; the release waits.
  Written into AGENTS.md as part of the ship path.

### 1. v3.0 — A map that runs smooth and cool
- **What:** draw the street layer (roads, areas, buildings, labels) once into a bitmap and reuse it until the camera
  moves; redraw only the live layer (you, devices, circles, overlays) each frame. Invalidate on pan/zoom/tilt/new tiles.
- **Why:** the map redraws everything at 20 fps even when nothing moves. On the phone that is battery and heat; on
  the emulator it saturates the CPU, froze the Search dialog (ANR) more than once, and makes the UI tests half-blind
  (the chip row can't even be scrolled). This is the root cause behind most emulator flakiness.
- **Risk:** medium. 3D tilt and depth order; cache invalidation; must look identical. Emulator screenshots checked
  side by side with the current look; frame-time numbers from the report before/after.
- **Size:** ~150-250 lines in MapView3D, one or two runs. *Status: shipped 2026-12-05 as build 91 (RenderNode display list replayed while the camera rests; 90% of
  emulator frames reused; also fixed a crash on a non-JSON camera-server answer found on the way).*

### 2. v3.1 — Trip report: what happened while you were out
- **What:** when a scan session ends (STOP, or on demand from MORE), a plain-words summary: how long and how far,
  how many devices, what was new, anything that followed you, cameras passed, the networks around you and their
  grades, the places you were at. Shown as a card in the app and as a notification; shareable as text/HTML (the
  security report export already has the pieces).
- **Why:** today the app is something you look at; a report makes it something that works for you while you don't.
- **Risk:** low (reads existing stores; nothing new is collected). Must stay honest: counts and "unknown", no guesses.
- **Size:** ~300 lines + tests, two runs. *Status: shipped 2026-12-05 as build 97 (card after STOP, silent notification when stopped out of sight, MORE →
  Trip report so far / Last trip report, Share + Save; 29 logic checks; opus review fixed 10 wording/state defects
  before merge; the emulator run shows the card opening itself after STOP).*

### 3. v3.2 — New things in the air (passive, framework APIs only)
- **Drone Remote ID:** ASTM F3411 / ASD-STAN broadcast Remote ID rides on Wi-Fi beacons (vendor IE, NAN) and BLE
  adverts (service data 0xFFFA). Fully passive to read. Shows "Drone (Remote ID)" with the operator-side fields that
  are public by law, nothing more.
- **Trackers that keep turning up:** Find My offline-finding adverts (Apple 0x004C type 0x12), Samsung SmartTag,
  Tile, Chipolo signatures, joined to the existing "following you" logic. Honest wording: "a Find My accessory kept
  near you across N places", never "an AirTag", since Apple randomizes addresses.
- **Mesh radios:** Meshtastic / LoRa nodes advertise over BLE; show them as a class.
- **Car keys and cars:** BLE key-fob / phone-as-key beacons (Tesla, BMW, etc.) -> "car nearby" instead of "unknown".
- Each with a signature test and a cited source; `Signatures.kt` + desktop `core.py` kept in step. Size: ~400 lines
  over three or four runs, one class per release if that reads better.
  *Status: shipped 2026-12-08 as build 104 (Meshtastic mesh radios by service UUID / default name; a 15-min grace for a
  Wi-Fi network just left; "unknown" camera line in the trip card when no camera data existed). Drones, trackers and
  Tesla phone keys were already in the app before this item was written. Other car keys (CCC digital key, BMW etc.)
  have no citable passive signature, so they stay parked.*

### 4. v3.3 — Personality: a voice and a look of its own
- **Status line with character:** one honest sentence at the top that says what the radar thinks right now ("Quiet
  street: 14 devices, nothing following you." / "Busy: 3 cameras in 500 m, one hotspot moving with you.").
- **Modes:** Walk / Drive / Home picked automatically (the app already knows "inside a car" and marked places), each
  with its own scan radius and alert sensitivity; shown, overridable, never chatty.
- **Alert signatures:** a distinct tone/haptic per alert class (camera, following you, attack tool), all optional.
- **Look:** a proper icon and splash, a consistent radar palette on the map and HUD. Nothing animated for its own sake.
- **Risk:** low; taste matters, so the emulator screenshots go in the Sunday roundup for K to see. Size: ~300 lines,
  two or three runs. *Status: status line shipped 2026-12-09 as build 107 (StatusLine.kt, 21 logic checks; opus
  review fixed an early all-clear, a setting stated without a fix, gunshot detectors counted as cameras, and Find My
  "near owner" devices counted as trackers). Modes shipped 2026-12-11 as build 110 (Modes.kt: Walk / Drive / Home picked from the car
  model and marked places, each with its own scan radius + alert level, MORE → Mode line to pin one; opus review fixed a
  UI-thread log call, a lock gap and place-edge flapping). Alert kinds shipped 2026-12-12 as build 114 (AlertTones.kt: four
  channels, each with its own vibration pattern + sound; one more alert when "nearby" turns into "following"; opus review
  moved tracker-following onto movement evidence and kept old-channel importance). The look shipped 2026-12-13 as build 117 (adaptive
  launcher icon with background / radar / monochrome layers, always-dark window, Android 12+ splash in the app's black; the map, HUD and web
  HUD already shared one palette). Item 4 complete. Follow-up shipped 2026-12-14 as build 120 (v3.3.4: the web HUD repeats the phone's status sentence and mode).*

### 5. CI maintenance — GitHub Actions bump
- checkout v5→v7, setup-java v5→v6, setup-python v5→v7, upload-artifact v4→v7, download-artifact v4→v8,
  gradle/actions v4→v6 (emulator-runner v2 is current). Touches the publish job's `download-artifact` only in version.
  One branch run must prove all three jobs; merged on its own, with no app change, so a failure is easy to see.
  Approved by K 2026-12-05. Size: 10 lines, one run. *Status: shipped 2026-12-06 as build 101 (see README v3.1.1); review
  caught that setup-gradle v6 defaults to Gradle's commercial cache component, so the workflow pins the open
  `cache-provider: basic`. desktop.yml bumped the same way (its own run green).*

### 6. Desktop beta — next steps
- Places and the one-shot BLE spam watch on desktop; a real dBm reading on Windows (WlanAPI) instead of the signal
  percentage; mirror v3.1 trip report and v3.2 signatures as they land. Builds stay CI artifacts (nothing auto-installs).
  *Status: started 2026-12-15 (desktop run 49619793341, green on Ubuntu + Windows): the shared HUD page's status sentence
  now has a laptop version ("Around this computer, quiet: 6 devices; no GPS on a laptop, so following can't be judged."),
  honest about what a laptop cannot tell (an open twin is amber, a tracker is "in range of this computer", never "near
  you"); sonnet review adopted. 2026-12-16 (desktop run 49877319013): session report, the laptop's share of the trip
  report, printed on Ctrl-C and live at /api/report (duration, addresses by kind, Bluetooth devices that came back,
  trackers heard without a 2+ min gap, attack tools, open twins, access points by grade; "unknown" for anything that
  needs GPS; says which radios listened and when the scan itself paused; broadcast names cleaned before they reach a
  line); sonnet review adopted. 2026-12-17 (desktop run 50131187732): the one-shot BLE pairing-spam watch (the
  phone's rule: throw-away addresses never heard again, 15+ in 10 s; red status line, one EVENT line per 5 min,
  counted once in the session report; worded as a rule of thumb, since the packets can't name the source); sonnet
  review adopted, edge tests at every threshold. 2026-12-18 (desktop run 50365175250): v3.2 signatures checked
  against the phone: trackers, Find Hub, Fast Pair and Meshtastic were already mirrored; now also drone Remote ID
  decoded the phone's way (serial, position, altitude; a 0xFFFA payload without the ASTM app code is no longer called
  a drone), Tesla phone-key names, and Windows Swift Pair accessories told apart from PCs; sonnet review adopted,
  tests share the phone's vectors. 2026-12-19 (desktop run 50526260118): a real dBm reading on Windows: the signal now
  comes from WlanAPI's cached BSS list (the same list netsh prints; nothing is scanned for; ctypes only, no admin)
  matched by BSSID, netsh's percentage estimate kept for anything it does not list, the status line / session report
  say which; sonnet review adopted (refusals read as "not readable", honest partial wording); the call path is tested
  through a fake wlanapi.dll since the Windows runner has no Wi-Fi. Still to do: Places (needs a store on disk).*
  **Places on desktop, proposal (2026-12-20, needs K's yes: it is the first thing the desktop beta would write to
  disk).** A laptop has no GPS, so "where am I" would come from the Wi-Fi network the computer is joined to (SSID +
  BSSID, read from netsh / nmcli, nothing new scanned): one place per joined network, named after it ("Home" = joined to
  the home network), the phone's rule otherwise (30+ min on 3 different days learns a place; afterwards fixed gear with a
  fixed address never seen there is "new here"; phones, wearables, vehicles and random addresses never count). Store:
  one small text file in the user's data folder, same tab format as the phone's dump (`%LOCALAPPDATA%\AirScope\places.tsv`
  on Windows, `$XDG_DATA_HOME/airscope/places.tsv` else), only written when `--places` is given, so the default run
  stays as it is today (nothing on disk). Risk: low (reads what the scan already has; a file K can delete); the open
  question is whether K wants the desktop beta to keep anything between runs at all. Size: ~150 lines + tests, one run.

### E. Intro screen on every open + restart-for-update (K, 2026-12-22)
- **What:** (1) the GTA-style intro/loading screen (item C's art) shows on every open of the app, short and tappable
  to skip; (2) when a new release has been downloaded, the app tells the user "New update ready (build N): please
  close and reopen the app to install it" as an in-app notice AND a notification, and does not go on as if nothing
  happened: the next open installs it. K asked for this explicitly, so the updater may be touched for it; the signing
  key, the publish job and the update source stay as they are.
- **Status:** shipped 2026-12-22 as build 143 (README "v3.5"); opus review adopted; 4 emulator runs green,
  02d-intro.png shows the poster. The forced update notice cannot be exercised on CI (no newer release than the branch
  build), so its first real test is K's phone on the release after this one.

## Done (shipped, kept short)
- v2.7-v2.9 (Nov 2026): owner names, device linking across address changes, attack-tool signatures, evil twins,
  network grades, following-you, places + baseline, disruption watch, BLE spam, security report, desktop beta.
- v2.9.1-v2.9.9 (Nov 6 - Dec 3): correctness fixes (tile progress race, stats counters), classification false
  positives (Penguin/Flock/Marauder names, chain first names, owner-named businesses), WPA3 transition grade, joined
  network no longer "following you", km distances, diagnostics probe of the fallback camera server.

## Parked (needs a decision or evidence)
- CI queue: the `build-apk` concurrency group is repo-wide, so a push to any branch cancels a PENDING run of main
  (the release build) and vice versa. Seen 2026-12-22. A per-branch group (`build-apk-${{ github.ref }}`) would fix
  it; it is a workflow change next to the publish job, so it waits for K's yes. The emulator's Search-dialog ANR
  (software renderer, typing into the search box) hit main's v3.5 release run on 2026-12-22 too: a flake, 1 in ~8
  runs since November, never seen on the phone; a re-push cleared it.
- **From the 2026-12-22 whole-app bug hunt (three sonnet reviews), K's call, not changed:**
  - *Wi-Fi RTT ranging transmits.* SignalScanner asks access points for 802.11mc round-trip-time ranging every 5 s
    (startRanging sends request frames to the AP). It gives the sharpest distances the app has, but it is not
    "only listens" as AGENTS.md states it. Options: keep it and amend the rule (it talks to APs, never to phones or
    trackers, and only to ones that advertise RTT), or make it an off-by-default switch, or remove it.
  - *Single-signal POLICE labels.* One match on a Flock OUI from flock-you-esp32 (several are generic Espressif /
    Liteon / Silicon Labs chip prefixes), BLE company 0x09C8 alone, a "public-safety vendor" name alone (Motorola
    Solutions also makes consumer gear), or an SSID like "Squad 4", "K9", "Engine1", "Marshal's WiFi", "Flock",
    "Raven" each pass the 25-point POLICE line on their own. The signatures are cited from flock-you-esp32, so they
    were kept; a second piece of evidence (name + OUI, or OUI + company ID) before POLICE would cut false alarms at
    the cost of some misses. Which way does K lean: never miss a camera, or never cry wolf?
  - *Consumer gear under CAMS/IOT and "fleet router".* TP-Link / eero / Belkin APs are labelled "TP-Link device"
    (CAMERA_IOT) instead of access point; Inseego / Sierra Wireless consumer hotspots are called "Fleet vehicle
    router". Easy to narrow, but it changes what K is used to seeing.
  - *Owner names from generic words.* "Skyline-Home" -> owner "Skyline", "Sports Watch" -> "Sports". A list of
    non-name words would fix it; low priority.
  - *BLE scan failure handling* (no backoff when the filtered scan throws; one failed scan stops both), *Wi-Fi
    roaming counted as a drop* by the disruption watch (onAvailable before onLost), *unbounded device growth under a
    pairing-spam flood* (prune only after 15 min), *LAN directory never expires* (prune is dead code), *mDNS/SSDP
    packets posted to the engine queue without a cap*. All real, each a small contained change; queued for the next
    maintenance release unless K says otherwise.
  - *BluetoothDevice.getAddressType on Android 15 may need BLUETOOTH_CONNECT* (not in the manifest). Wrapped in
    try/catch? Not yet: the stub android.jar carries no annotations to verify; check on K's phone (the log would show
    a SecurityException).
- Hak5 Pineapple OUI 00:13:37 at 40 points on its own: the claim that consumer gear shares the prefix could not be
  verified (firmware not public). Left as is.
- Web-fetch approval for the coworker: no longer needed (git clone / ls-remote and curl work from the sandbox).
