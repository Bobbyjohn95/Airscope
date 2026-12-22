# AirScope: passive Wi-Fi + Bluetooth radar for Android

A personal signal-observation app for the Pixel 8 Pro (Android 10+, GrapheneOS-friendly).
It **only listens**. It reads Wi-Fi beacons and Bluetooth LE advertisements that devices already
broadcast. It never connects to, jams, deauths or transmits to anything.

## What's new in v3.7: the cyberpunk look, and a guide to the screen
- **The look:** angular cut-corner buttons and chips with neon strokes, a glow under the title, "// PASSIVE RF HUD"
  in magenta, scanlines over the map, a magenta edge on the row you are tracking. Same monospace type, same dark
  palette underneath (cyan calm, amber watch, red alert, violet for mapped cameras), so nothing you learned changes.
  The web HUD for the iPhone got the title, chips, buttons and scanlines too. It stays cheap: the shapes are static
  drawables, the scanlines one fixed pattern composited over the map, the glow one shadow on one line of text.
- **"What am I looking at?"** The ? next to the title (also MORE → guide) explains the screen top to bottom in plain
  words: the sentence, the numbers line, the colours, the chips, the map marks, every button, and what tapping or
  long-pressing a row does. It opens by itself once, when the first-run setup closes.
- **An empty list now says why.** "Tap START…", "Listening… Wi-Fi networks show after the first scan, Bluetooth
  devices at once", "nothing heard fits this chip: tap ALL", "nothing matches your search", "Wi-Fi rows are switched
  off", or "a permission is missing", instead of a blank.

## What's new in v3.6: all of Georgia, and more than ALPRs
- **Every mapped surveillance device in Georgia is now on the phone.** Until now the app fetched the ALPR cameras and
  gunshot detectors within 8 km of where you were, and nothing else. Now it also downloads, once a week over Wi-Fi
  (or when you ask: MORE → "Georgia cameras & police"), everything OpenStreetMap volunteers have mapped inside
  Georgia's bounding box: ALPR cameras, gunshot detectors, speed cameras, traffic cameras, CCTV, guard posts and
  police stations. It is kept as one file on the phone, so the map and the alerts work across the whole state, offline too.
  The live 8 km download stays, and for the same node its fresher copy wins.
- **Alerts stay about the things worth an alert:** ALPR cameras, gunshot detectors and speed cameras. CCTV, traffic
  cameras, guard posts and police stations are shown on the map (dim marker) and in the list as information, never as a
  threat level, and only the nearest 40 within 1 km, so a downtown of cameras cannot bury the list. The status sentence
  counts ALPR and speed cameras only. The stats line shows "GA area 1,234" when the statewide set is loaded ("area":
  the box around Georgia takes in slivers of the neighbouring states, and the app says "in and around Georgia").
- **Honest limit, said in the dialog:** a street with no marker is a street nobody has mapped yet, not a street with
  no camera. The data is OpenStreetMap's, credited as before; same servers as the live download (no new host).

## What's new in v3.5: a loading screen, and a clear "restart to update"
- **A loading screen on every open**, the way a game opens: AirScope's poster art (an original goth-cyberpunk
  character drawn for the app, holding the radar), the name, a loading bar and one plain-words tip about the app
  (a different one each time). It lasts about two seconds or until you tap it; the app is already working underneath,
  so nothing is slower. The tips are the first piece of the friendlier app you asked for: they say what the sentence
  at the top means, what the four buzz patterns are, what "following" needs before it is claimed, and so on.
- **A new release now asks you to restart, and does it for you.** When a build has been downloaded and checked, you
  get a notification ("New AirScope update: restart to install") and, in the app, a notice that cannot be swiped away:
  "AirScope build N is downloaded and checked. Close AirScope and open it again to install it." Its one button,
  CLOSE & INSTALL, checks first that the install can go ahead, then stops the scan if one is running (its trip report arrives as a notification), installs the build and closes the app;
  open it again and it carries on, scanning resumed if it was. Before, an update waited quietly until you happened to
  leave the app or stop scanning. Nothing about where updates come from, how they are checked or the signing key
  changed.

## What's new in v3.4: no more sitting at "waiting for GPS"
- **The app shows roughly where you are as soon as it can.** Before, any position worse than ±150 m was thrown away,
  so a first GPS fix (often ±200 m to ±2 km), GrapheneOS's network location and a position from half an hour ago all
  counted for nothing, and indoors the screen sat at "waiting for GPS" with the map empty. Now a rough position
  (network, the phone's fused provider, or the last known fix up to 30 min old) centres the map and loads the camera
  data for the area right away, and the stats line says what it is: "no GPS fix · rough position ±800 m (network)" or
  "last known position, 12 min ago (±1.2 km)". A rough position is never used to place a device, count distance, learn
  a place or raise a camera alert: those still need a real fix (±150 m to count, ±20 m to place), exactly as before,
  so nothing the app claims got any less honest. The moment a real fix arrives it takes over.
- **While there is no position, the app says what it is waiting for and what to do.** "waiting for GPS · 3/11
  satellites · GPS needs open sky (this phone has no network location, so nothing arrives indoors)", "no position:
  Location is turned off in Settings", "5/11 satellites · a fix is close". The diagnostics screen gained a "Network
  location" line (GrapheneOS keeps it off unless you turn it on; the app works without it, it just needs sky).
- **The web HUD mirrors it:** "No GPS fix: rough position …" instead of "Waiting for the phone's GPS…" when the phone
  has a rough position, and the real waiting text when it has none.
- No new permission, no new source: the same Android location providers, read the way they were, plus the platform's
  own fused provider (no Google Play Services involved).

## What's new in v3.3.4: the web HUD says what the phone says
- **The remote HUD now carries the phone's own status sentence.** Since v3.3 the phone's screen opens with one honest
  line ("On the road, quiet: 1 device; 2 cameras within 500 m; nothing following you so far."); the web HUD on the
  iPhone showed only the figures. It now shows the very same sentence at the top, in the same colour (cyan calm, amber
  watch, red alert), and the stats line says which mode the phone is in ("Drive mode", "Walk mode (pinned)"). The phone
  writes the sentence and the HUD repeats it: nothing is judged in the browser, so the two can never disagree. If the
  phone stops answering, the sentence goes away rather than sitting there stale (the status line says "NO SIGNAL FROM
  PHONE" as before). Nothing new is
  collected and nothing else changed.

## What's new in v3.3.3: an icon that fits the phone, and no flash on the way in
- **A proper launcher icon.** The old icon was a flat square picture that the launcher squeezed into its circle; the new
  one is built the way Android wants it (background and radar as separate layers), so it fills whatever shape your
  launcher uses, moves with the launcher's icon animations, and on Android 13+ follows the "themed icons" setting with a
  one-colour radar. Same radar, same colours as the app: cyan ring, the sweep, a red blip and a green one.
- **Opening the app no longer flashes a light screen.** The window is painted in AirScope's own black before the first
  frame, whatever the system theme, and on Android 12+ the system splash screen is black with the radar in the middle
  instead of a white one. No splash library, no extra screen, nothing else changed: the HUD, map and web HUD already
  shared one palette, so this is the last piece of v3.3.

## What's new in v3.3.2: a buzz you can tell apart without looking
- **Every alert now belongs to one of four kinds, and each kind has its own vibration pattern.** Three long pulses
  mean something is following you (a device that keeps turning up where you are, or a tracker riding along). A fast
  quadruple means an attack tool, a possible evil twin of a network you know, pairing spam or Wi-Fi disruption. One
  firm pulse is a mapped camera, Flock / Axon / gunshot-detector equipment, a police vehicle or a drone. A short
  double is a tracker merely nearby, a device you asked to watch, or anything else scored high-risk. The phone in your
  pocket already says what it is about before you take it out.
- **Each kind has its own sound, too.** AirScope picks four different ones from the sounds already on your phone the
  first time it starts after this update, spread across the list so they are four different sounds. It cannot know
  which you will like: MORE → "Alert sounds & vibration…" opens AirScope's notification settings, where each kind can
  get any sound, be made silent, or be turned off altogether. Nothing is played outside a notification you would have
  got anyway. (Android 15's "notification cooldown", if you use it, quiets a second alert that comes right after a
  first, whatever its kind.)
- **One more alert when "nearby" turns into "following".** Until now each device alerted once. A tracker that was
  reported as nearby and later rides along with you (more than 400 m), or any device the app later scores as
  following you, now gets one more alert, of the following kind, and only that one. A tracker that is merely very
  close or has sat near you for a while is still a "nearby" alert: closeness is not following. The tracker alert is now
  titled "Tracker has moved with you" only when it has.
- **What changed under the hood:** the two old notification channels ("Tracker & threat alerts", "Police, ALPR & drone
  alerts") are replaced by the four kinds, grouped as "Alerts by kind". If you had turned one of the old two down or
  off, the kinds it carried start that way too; a sound you had picked there does not carry over (Android fixes a
  channel's sound when it is created, so new channels were the only way to give each kind its own), and alerts still
  on screen from before the update are cleared once. No new permission, no new library, nothing new is collected. The
  look (icon, splash, palette) is the last piece of v3.3 and comes next.

## What's new in v3.3.1: Walk, Drive and Home modes remember their own settings
- **The app now knows which of three modes it is in**, picked from what it already knew: "inside a car" means
  **Drive**, being at one of your marked places means **Home**, anything else is **Walk**. The stats line under the
  sentence says which ("· Drive mode"), and the session log gets one line per switch. Drive switches at once; Home
  and Walk only after the new state has held for 20 s, so a rough fix at the edge of a marked place cannot flip the
  settings back and forth. No notification, no new sensor, no new permission.
- **Each mode keeps its own scan radius and alert level.** The R: button and the Alerts line in MORE now set them for
  the mode you are in (the toast says so), and the app brings them back whenever that mode returns: narrow the radius at
  Home once and it widens by itself when you get in the car, without the "critical only" alerts you chose for the
  drive leaking into your evening at home.
- **Nothing changes until you tune a mode.** On this update every mode starts with the radius and alert level you had,
  so the app behaves exactly as before. MORE → "Mode: … (auto)" shows the current pick and what it does; tapping it pins
  Walk, Drive or Home by hand (shown as "(pinned)"), a fourth tap hands the choice back to the app. Alert tones and the
  look are next.

## What's new in v3.3: the radar says what it thinks, in one sentence
- **A plain sentence at the top of the screen.** Under the title there is now one line in the app's own voice that
  sums up the moment: "Indoors, quiet: 4 devices; nothing flagged as following you." or "On the road, busy: 23
  devices; 2 cameras within 500 m." or "At Home, crowded: 45 devices; a tracker has ridden along for 1.5 km." The
  figures underneath are unchanged; the sentence just reads them for you.
- **It only says what the app can back up.** Red when something was actually flagged (a device following you, an
  attack tool in range, a possible evil twin of a network you know); amber for things worth a glance (a tracker
  riding along, a hotspot moving with you, a mapped camera within 500 m); calm cyan otherwise. Your own gear and
  devices outside the scan radius never count. Until you have covered about 2 km it says "nothing following you so
  far", because following can only be judged after a few sightings far apart; with no GPS it says so instead of
  claiming an all-clear. "On the road" / "Outside" / "Indoors" appear only when the app detected them from a fresh
  fix; a hand-picked distance model or a missing fix gives a neutral "Listening". A marked place names itself.
- **Nothing new is collected** and nothing else changed: the sentence is built from the same scores the list and
  the trip report already show. More of the personality work (modes, alert tones, the look) follows in later builds.

## What's new in v3.2: mesh radios get a name, and two things the app now says more honestly
- **Meshtastic radios are named as what they are.** A LoRa mesh node (a T-Beam, Heltec, RAK or similar board running
  Meshtastic) used to show up as an "Espressif IoT device" or an unknown Bluetooth device. The firmware advertises its
  own Bluetooth service and, by default, a name like `Meshtastic_ab3c`; AirScope now recognises both (verified against
  the meshtastic/firmware source) and lists the node as "Meshtastic mesh radio (LoRa)" under Networks & other, with a
  detail line saying which evidence it used. A node whose owner gave it a short name is still recognised by its
  service; a name like `Bob_ab3c` on its own is not called a radio, because it could be anything. Searching
  "meshtastic" finds them. No new category or radar wedge: it is a radio someone carries or mounts, not a tracker.
- **The Wi-Fi network you just left is not suddenly a stranger's hotspot.** When the phone drops off a network it was
  joined to (Wi-Fi fell back to mobile data, or you switched networks), that network kept scoring "mobile hotspot
  nearby" and "moving with you" within seconds, which is how a friend's hotspot or the car's Wi-Fi went HIGH on a
  drive. For 15 minutes after leaving it now keeps its joined reading, noted as "the Wi-Fi network this phone was
  joined to until N min ago"; what the network is (open, WEP, an evil twin of a known name) still counts as before.
  If Android withholds the network's address (location off) while you are still on it, the app keeps what it knew.
- **The trip report says "unknown" when there was no camera data at all.** It used to read "Mapped cameras: no alert
  within range of your track" even when no camera data was available for the whole trip (download failed and the
  phone had no saved copy either), which is not the same thing. Now that case reads "unknown (no camera map data was
  available, not even a saved copy, so nothing was checked)"; a saved copy from an earlier trip still counts as data.
  Alerts-off and no-GPS trips keep their own wording.

## What's new in v3.1.1: build pipeline brought up to date (nothing changes in the app)
- The GitHub Actions steps that compile, test, emulator-check and publish each build were moved to their current
  major versions (they had been flagged as deprecated on every run). The build steps, the signing key, the emulator
  test and the way releases are published are exactly as before; the Gradle cache stays on the plain open-source
  GitHub cache. This build exists only to prove the pipeline end to end, which is why it carries no app change.

## What's new in v3.1: a trip report when you stop
- **Press STOP and you get a plain-words report of the trip.** How long and how far (by GPS); how many devices were
  heard and of what kind; how many were first heard today and how many AirScope knew from earlier days (random
  addresses and devices heard too briefly are counted but honestly marked as "can't tell"); what came back after a
  gap; whether anything followed you (showed up again wherever you went) and which tracker rode along with you and
  for how far; when a whole busload of devices moved with you at once it says so and does not call that following;
  security findings (attack tools, possible evil twins, new gear at a marked place, pairing spam); the Wi-Fi access
  points around you by grade with a note on open and weak ones; the mapped-camera alerts you got, with time and
  distance (alerts are for cameras ahead or nearby: it says so rather than claiming you passed them); and the marked
  places you spent time at. With no GPS fix it says "unknown" for distance, following and cameras instead of "nothing".
- **Where it shows:** as a card in the app whenever a scan ends while the app is on screen (STOP, or the
  notification's Stop); as one silent notification when the scan was stopped with the app out of sight, so the trip
  isn't lost. MORE → "Trip report so far…" shows it while scanning; "Last trip report…" afterwards. Share sends it as
  text to any app; Save puts a .txt in Downloads/AirScope.
- **Nothing new is collected:** the report is built from what the app already kept for the session. Distance is
  counted along the GPS track in steps larger than the fix's own error, so standing still adds nothing, and only
  fixes from this session count (driving done with the scan off is never added).

## What's new in v3.0: the map does far less work while you stand still
- **The street layer is drawn once, then reused until you move.** Until now the map rebuilt every road, building,
  park and street name about twenty times a second even when the phone was lying on a desk: that is work on the
  main thread (heat, battery) and the reason the screen could freeze for a moment when a dialog opened over a busy
  map. Now, as soon as the camera has stayed still for a couple of frames, the whole street layer is recorded once
  and every following frame just replays that recording on the graphics chip; only you, the devices and the overlays
  are redrawn. The moment you pan, zoom, tilt, drive, or new tiles arrive, it goes back to drawing live, exactly as
  before. Same picture (same renderer, same colours, same lines), no extra memory of note.
- **Measured on the emulator test:** 90% of 14,071 frames reused the recording; building the street layer cost the
  main thread 2.1 ms per frame, a reused frame 0.0 ms. The graphics chip still paints the layer each frame, so this is
  not "free", but the main thread (where touches, dialogs and the device list live) gets that time back.
- **See it yourself:** MORE → Diagnostics has a "Drawing:" line with those numbers for your own phone.
- **Honest limit:** in DRIVE or heading-up view the map turns with you every frame, so nothing is reused there; the
  saving is for standing, sitting and walking with the map north-up.
- **Crash fixed: a camera-server answer that wasn't data no longer takes the app down.** When an overloaded Overpass
  server (or something in between) answered "200 OK" with an HTML page instead of the camera list, the app crashed
  while reading it and kept crashing on every retry (seen three times in one emulator run). Such an answer now counts
  as a failed download: the backup server is tried, and if that fails too the map says "ALPR data unavailable" or
  keeps the cached cameras, as it always did for a plain network error.

## What's new in v2.9.9: the network test checks the backup camera server too
- **MORE → Diagnostics → Test network no longer says "ALPR data: FAILED" when only the main camera server is down.**
  The app has always fallen back to a second Overpass server (overpass.kumi.systems) when the main one
  (overpass-api.de) is busy, but the network test only ever asked the main one. Now it tries both in the same order
  the map does and reports "OK via fallback overpass.kumi.systems … (main server overpass-api.de failed …: HTTP 502)".
  Only when neither answers does it say FAILED, naming both. No new servers: these are the two the app already used.

## What's new in v2.9.8: distances past 1 km read as kilometres everywhere
- **"~1.2 km (1.1–1.3 km)" instead of "~1.2k m (1.1k–1.2k)".** A device or mapped camera more than a kilometre away
  showed a bare "k" with a stray "m" after it in the device list, the track bar, the device details, the alert text,
  the security export, the "direction unknown" map label and the scan-radius message. Every distance now carries one
  unit, and a likely range that crosses 1 km reads "900 m–1.2 km". Under a kilometre nothing changes except a space
  ("~350 m" rather than "~350m"). The web HUD shows the same text. Tests cover the three range shapes.

## What's new in v2.9.7: the Wi-Fi you're joined to is not a hotspot "following you"
- **The network your phone is connected to is no longer scored as a stranger's hotspot.** A friend's hotspot, the car's
  Wi-Fi or a tethered phone used to collect "Mobile hotspot nearby for N min" and "Hotspot moving with you" on every drive,
  so an open one went HIGH. The device details now say "The Wi-Fi network this phone is joined to" instead of those two
  findings. What the network *is* still counts: open, WEP, WPS on, a same-name evil twin nearby. Nothing new is asked for
  (the connection's address comes from the Wi-Fi callback the disruption watch already uses). When Android withholds
  the address, nothing changes. The emulator test checks this on its own AndroidWifi network.

## What's new in v2.9.6: a network called "Marauder" is no longer an attack tool
- **"Marauder" / "MarauderAP" is a note, not an alarm.** The app used to label a Wi-Fi network or Bluetooth device with
  that name "ESP32 Marauder (attack tool)" and raise a MEDIUM alert, calling it the tool's default name. A check of the
  Marauder firmware's own source shows it broadcasts no name of its own (its fake-portal network is called "PORTAL" and
  its Bluetooth radio starts unnamed), so such a name is always someone's choice: a fan of the tool, a school mascot, a
  car. The device details now carry a low-score note that says exactly that; the device stays LOW and is neither labelled nor alerted. Real
  tool names (Pineapple, "pwned", O.MG, Flipper, Pwnagotchi, Hak5) are unchanged. The desktop beta matches; tests cover
  both.

## What's new in v2.9.5: "Tom's Car Wash" is a business, not Tom's car
- **A business named after its owner no longer shows that person as the owner.** "Tom's Car Wash", "Bob's Phone Shop",
  "Joe's TV Repair" and "Mike's Bike Rentals" used to read as Tom's / Bob's / Joe's / Mike's own thing because they start
  with a device word (car, phone, TV, bike). A trade word after it (wash, shop, store, repair, rentals, sales, service,
  dealer, tires, ...) now means a business, whoever's name is in front. "Tom's Car", "Anna's Watch", "Sarah's Home WiFi"
  and "Mike's TV Sound Bar" keep their owner. The desktop beta grades the same way; tests cover both.
- Emulator test only: when a dialog's button could not be found, the Search / HUD dialog stayed open over the later
  screenshots; the script now presses Back once if a dialog is still up.

## What's new in v2.9.4: a WPA3 network that still takes WPA2 is graded B, not A
- **WPA3 "transition mode" no longer gets the A.** Most routers sold as WPA3 run a mixed mode where older devices still
  join with WPA2 and the same password, so the password can still be captured and attacked offline exactly as on a
  WPA2 network. Those networks (Android reports them as `PSK+SAE`) now show **B** with the reason "WPA3 with WPA2
  fallback (transition mode …)"; a pure WPA3 network keeps its A. The label stays WPA3, the weak-network filter and
  the evil-twin "weaker than before" memory are unchanged. The desktop beta grades the same way; tests cover both.

## What's new in v2.9.3: "Sam's iPhone" names its owner again
- **A first name that is also a chain now counts as a person on a phone or wearable.** "Sam's iPhone", "Wendy's
  AirPods", "Ben's Pixel", "Harry's Apple Watch" and "iPhone de Sam" show Sam / Wendy / Ben / Harry as the owner
  (those names were on the never-a-person list because of Sam's Club, Wendy's, Ben & Jerry's, Denny's, Macy's, Carl's
  Jr., Harry's and Levi's). On a network or shared thing the business reading still wins: "Sam's Club WiFi", "Wendy's
  Guest WiFi", "Wendy's TV", "Denny's Hotspot", "Carl's Home" and "Sam's Car Wash" stay nobody. The desktop beta got the
  same rule; tests cover every form above.

## What's new in v2.9.2: fewer wrong labels from look-alike network names
- **Names are matched as whole words now.** A neighbour's "Penguin_5G", "Club Penguin" or "Flockhart" network no
  longer shows up as a Flock Safety camera (the word *Penguin* alone on Wi-Fi is now only a weak hint; Flock's real
  names, `Flock-XXXXXX`, "Flock Camera net.", FlockSafety and the `Penguin-<serial>` Bluetooth modules still count in
  full). "Stanford_Guest", "Oxford", "Clifford" and "Rhonda" are no longer cars (they contained *ford* / *honda*), and
  "Campbell", "Camden", "Cambridge", "Camry", "Charlotte", "Carlos", "Ernest" and "Wizards" are no longer cameras or
  smart-home gear (they contained *cam* / *arlo* / *nest* / *wiz*). Digits and underscores still count as word breaks,
  so WiFi_OBDII, Ford_SYNC, FordPass, MyHonda, WyzeCam, IPCAM-1234, Google_Nest, Hue_Bridge and MyArlo match as before
  (tests cover all of these). The desktop beta got the same rules.
- Distances of a kilometre or more now read "2.5 km" instead of "2.5k m" (device details, "showed up again … apart",
  "moved with you", alert titles and the map's "→" labels).

## What's new in v2.9.1: offline-map progress counts in order
- **Save map (offline area):** the "N of M tiles" progress text could briefly count backwards when two tiles finished at
  the same moment; the counter is now updated and reported in one step. The same race made a test fail on CI now and
  then. No other behaviour changes; the emulator test script is tidier (SECURITY chip step says plainly when it couldn't
  scroll the chip row; highway detection counts the mid-drive screenshot, not only the one after the drive).

## What's new in v2.9: security part 2 (places, disruption watch, pairing spam, report)
- **Places (MORE → Places: home / work):** mark where you are (150 m around the spot; needs a GPS fix better than
  ±50 m). After 30+ minutes there on 3 different days AirScope knows what's normally there; from then on fixed gear
  with a fixed address (a camera, hub, router, sensor) that was never seen there, present 3+ minutes at a decent signal,
  gets a **"new here"** alert (SECURITY chip, `sec:new`), once, and keeps that note for the session. Phones, wearables,
  cars and anything with a random address are never counted: it is about gear, not people. Learning never stops, and
  everything stays on the phone.
- **Wi-Fi disruption watch:** when all the networks that were steadily visible vanish from two fresh scans in a row
  while you're standing still and Bluetooth still hears devices (so it isn't a lift or a basement), or your own Wi-Fi
  connection drops 3+ times in 10 minutes while still (switching networks or turning Wi-Fi off doesn't count), you get
  a notification and a Security log entry with time and place. A phone can't see deauth frames, so it says what it
  is: an indicator with ordinary explanations too (power cut, flaky router, radio reset), never proof.
- **Bluetooth pairing spam:** a flood of 15+ one-shot "AirPods / Nearby Action / Fast Pair / Swift Pair" addresses
  within 10 s (the Flipper-style pop-up prank) raises an alert with the strongest signal level as the best guess of
  how close the source is. Real earbuds keep one address for minutes, so a train full of AirPods doesn't count; the
  first 30 s after scanning starts are ignored. The packets themselves can't say who sent them.
- Security notifications follow the Alerts setting ("critical only" = log only) and back off per kind (10 min, then
  1 h, then 6 h), so a flaky router can't nag all day; the log keeps everything.
- **Security log & report (MORE → Security log):** all such events this session, plus **Save report**: a plain-text
  file in Downloads/AirScope with the events and every device that currently has a security finding (what, when,
  where, signal) to keep or send on.
- MORE → On your Wi-Fi now also lists names heard earlier in the session, not only the last 10 minutes.

## What's new in v2.8: security part 1 (attack tools, evil twins, network grades, "following you")
- **SECURITY chip** (last chip in the row; scroll the row) shows only devices with a security finding. Search terms:
  `sec:attack`, `sec:evil`, `sec:weak`, `sec:follow`, or `sec:` for all of them. The web HUD has the same chip.
- **Attack / audit hardware:** Wi-Fi Pineapple (its default "Pineapple_XXXX" name only when the digits match its
  address, or its address block), ESP8266 Deauther ("pwned"), O.MG cable implants, Flipper Zero (Bluetooth
  name), Pwnagotchi and Wi-Fi phishing-tool names are labelled and alert at MEDIUM. The ESP32 Marauder broadcasts no
  name of its own, so a network or device called "Marauder" only gets a note saying that. Honest
  limit: these are the names and addresses the tools use out of the box. Anyone can name a network "pwned", and a
  pentester's Pineapple at a conference is not an attack on you; the text says so. "Pineapple Cafe", "Pineapple WiFi"
  and a school's "Marauders" network are not flagged (at most a low-score note).
- **Evil twins / rogue access points:** AirScope now remembers networks you spend 10+ minutes near on two or more
  days (name, strongest security it used, address blocks of its access points, where; saved on the phone only, expires
  after 60 days unseen; generic names like "Guest" are never learned). Within 2 km of where you learned it, an access
  point claiming that name with weaker security than the network ever had (your WPA2 home network showing up open)
  scores 45 and alerts; a known name from an address block never seen for it is noted at 15 (a new router or mesh
  node more often than a copy). A network name seen open and secured at the same time is noted (25) but does not
  alert on its own: venues do that on purpose.
- **Network security grade** in every Wi-Fi row and in details: A WPA3 · B WPA2, OWE or WPA3 transition mode · C WPA1 or TKIP-only · D WEP
  · F open; WPS advertised lowers the grade one step (older routers: PIN attack risk). The reason is in plain words.
  WPA1, WEP and open networks count as security findings (`sec:weak`).
- **"Following you" for any device, not just trackers:** a phone, earbuds or an unknown Bluetooth device that appeared
  3+ separate times at places 1.5 km apart in one session is tagged and alerts at MEDIUM; merely riding along with you
  (a passenger's phone) is noted but does not alert, and nothing alerts while many devices are travelling with you
  (bus, train, a group). Security alerts follow the Alerts setting: "critical only" turns them off.

## What's new in v2.7: who a device belongs to, one device across address changes, names on your Wi-Fi
- **Owner names:** when a device's own name says whose it is ("Sarah's AirPods", "Mike-iPhone", "iPhone de Juan"), the
  list shows **👤 Sarah** and the details say so. It is only what the owner typed into their device: nothing is looked
  up anywhere, business names ("McDonald's WiFi") are ignored, and a device named "Office" stays unknown. Search with
  `owner:sarah` (or `owner:` for anything with a named owner) and WATCH it like any other term.
- **One device, even when its address changes:** phones, earbuds and hotspots change their random Bluetooth/Wi-Fi
  address every so often; each change used to look like a brand-new device and reset "stayed with you for 40 min".
  Now a device that goes quiet and is replaced within 45 s by exactly one new address with the same name, maker and type
  is kept as one device: presence time and sightings carry over, and the old addresses are listed under "Earlier
  addresses". Watch/ignore and "mine" follow it only when its name is personal ("K's AirPods"), never on a default name
  like "Galaxy Buds2" that a stranger's device could share. If any other device with the same name and maker was heard
  around the change, nothing is merged. Only phone hotspots are linked on Wi-Fi (mesh and guest networks never are).
- **Names on your Wi-Fi (MORE → On your Wi-Fi):** while the phone is on a Wi-Fi network, AirScope receives the
  Bonjour/UPnP announcements devices on that network send anyway ("Johns-MacBook-Pro", "Living Room TV", a printer, a
  Sonos) and lists them with their model and owner. **Receive-only:** it joins the two multicast groups (which tells
  your router to forward them: the standard way to hear these) and never sends a query or connects to anything. Needs
  Android's multicast permission, which is granted at install with no prompt, and costs some battery while scanning on
  Wi-Fi; turn it off in that dialog if you don't want it. A Bluetooth device whose name matches a
  name on your Wi-Fi gets an "On your Wi-Fi" line in its details. Works only on the network you're joined to; shows
  nothing on mobile data.
## What's new in v2.6.1: dots stay on the map
- **Dots that kept disappearing:** a located device's marker was being taken off the map while its row stayed in
  the list, by a single "it's moving" reading (a wall or a passing truck weakening the signal) or because the hold
  ran out while the device was still right there. Now: a device known to stay put (Wi-Fi networks, IoT gear) keeps
  its dot as long as it's still heard and you're standing still, and for 90 s otherwise; one odd reading no longer
  counts, only a change that persists. Phones and other things that can walk off still lose their old spot after
  30 s (the honest answer: their old spot goes stale). Placement accuracy is unchanged.
- The map rests behind dialogs (1 frame/s) so a search can't be starved by a busy map.

## What's new in v2.6: scan radius that behaves, priorities, search and watch rules
- **Scan radius fixed:** devices near the edge no longer blink in and out (a device must be clearly outside to
  leave and clearly inside to return), and a device you're tracking never vanishes: outside the radius it stays in the
  list, dimmed, with "(outside radius)". Long-press the R: button to type an exact radius.
- **Priorities:** long-press a row → Options → **★ Watch** (always first, alerts whenever it appears) or **🔇 Ignore**
  (muted). Saved across sessions.
- **Search (🔍 chip):** filter list and map by name, maker, MAC, keyword or `cat:tracker`. Tap **WATCH** to save the
  term as a rule: anything matching it is starred and alerts. Manage rules under MORE → Watch rules.
- **Alert level** (MORE): critical only / normal / everything MEDIUM and up.
- For contributors and AI coworkers: `AGENTS.md` (rules), `tools/dev_check.sh` (local tests), logic tests now run in
  CI before every build.

## What's new in v2.5: markers stay put at every zoom, scan radius
- **Zoom fix:** markers used to float above their spot by an amount that grew with zoom-out, so a device looked
  farther away the more you zoomed out. Markers now sit exactly on their ground spot at every zoom (the 3D stem is a
  fixed screen height).
- **No made-up spots on the street map:** a device whose direction isn't known yet is no longer drawn at a random
  angle. It stays in the list (and in RADAR view at its true distance); tapping it shows distance rings. The map says
  how many are waiting to be placed.
- **Steady placement:** once a device is located its marker stays on and glides to new estimates instead of blinking
  off and on or jumping between readings; a good fix is held for 30 s while readings are momentarily poor.
- **Scan radius (RADIUS button):** ALL, 25 m, 50, 100, 250, 500, 1 km. Devices farther away are hidden and never
  alert; the map draws the radius and zooms to it.

## What's new in v2.4: fast map, honest placement, steady compass, diagnostics
- **New map engine:** OpenFreeMap vector tiles (pre-built, CDN-served) instead of live Overpass queries. Overpass
  allows each internet address only two queries at a time, and cell carriers put many customers behind one address,
  which is why the map often failed off Wi-Fi. Tiles are saved on the phone (places you've been work with no signal),
  and **MORE → Offline map** saves 3/9/19 miles around you in one go. Overpass remains only as a fallback.
- **Route prediction while driving:** follows the road you're on through bends and junctions and preloads the map
  ahead (dashed line). It predicts roads only, never devices.
- **View modes (VIEW button):** RADAR (no map) · MAP (flat) · 3D (city) · DRIVE (turns with the road, zooms with
  speed, looks ahead).
- **Device placement rebuilt and measured** on 1,000 simulated walks and drives with realistic radio fading:
  "way off" placements fell from 86 to 8, and the error circles are now honest (the truth is inside them most of the
  time instead of 20%). Devices that move, or are only heard faintly, or were passed on one straight road, are no
  longer pinned to a wrong spot: they show distance or "2 possible spots" instead.
- **Facing direction:** gyro-stabilized compass. The magnetometer is only used while the magnetic field matches
  Earth's (strength and dip angle for where you are), so cars, magnetic mounts and steel no longer make it spin.
  GPS travel direction takes over while driving.
- **POLICE/EMS/ALPR mode only shows** police, fire, EMS, law-enforcement gear and traffic/ALPR cameras. Vehicle
  routers (also used by delivery, transit and utility fleets) count only when their network name says police, sheriff,
  fire, EMS etc.; unknown fleets go to VEHICLES.
- **Session log:** devices that disappear for 3+ minutes and come back in the same session get **↻N**; MORE →
  Session log lists everything seen since START (also exported as CSV).
- **Diagnostics (MORE → Diagnostics, or tap the map's ⓘ warning):** permissions, GPS, internet (Data Saver,
  GrapheneOS Network permission), map tiles, radios, compass, HUD, updates, a live network test and "Copy report".
- **Closing:** removing AirScope from Recents stops everything (scan, GPS, HUD, notification). Going to the home screen
  keeps it scanning. MORE → Exit also stops everything.

## What's new in v2.3: tested on a real Android emulator, silent updates, fixes
- **Every build is tested before it reaches your phone.** GitHub runs it on an Android 15 emulator: permissions,
  walking and 70 mph GPS, every main screen, the web HUD, the updater and screen-off scanning. A build that crashes
  or freezes is never released, so the auto-updater can't install a broken AirScope.
- **Updates are really automatic now:** no "Install?" prompt. They install when you leave the app or stop scanning,
  never while you're looking at it or mid-scan, and scanning resumes when you reopen it.
- **Map touch fixed:** two-finger twist and tilt now stay where you put them (they used to spring back). The N button
  returns a hand-rotated map to north. The map redraws at full speed only while something moves.
- **ENV:AUTO (new default):** car model while driving, outdoor/indoor from GPS quality. Tap ENV to pick one yourself.
- **GPS:** after a tunnel or underpass the position restarts at the first good fix instead of lagging or overshooting.
- **Fewer false alarms:** GPS jitter while standing still no longer counts as "moved with you", and a tag seen this
  morning and again this afternoon no longer counts as "stayed with you".
- **Robustness:** a malformed request to the web HUD or a crafted drone broadcast can no longer crash or freeze the
  app; alerts can't fill up Android's notification limit; BLE recovers by itself after a scan error.

## What's new in v2.2: GPS, placement, heading, details
- **GPS built for speed:**
  - Full-rate (0.5 s), high-accuracy, dual-band (L1+L5) GPS with raw measurement tracking turned on.
  - A Kalman filter smooths the fix, rejects jumps and predicts your position between fixes, so the map moves
    smoothly at 70+ mph instead of stepping. The status line shows accuracy, satellites used, bands and speed.
- **Device placement:**
  - Every reading is stamped with the moment the radio actually heard it (not when Android delivered it) and matched
    to where you were at that instant. At highway speed that alone cuts placement error by about two thirds.
  - The locator also learns each device's signal strength, uses Wi-Fi RTT (measured distance) when the access point
    supports it, and breaks left/right-of-road ties with the street map. When two spots fit equally well it shows both
    (dashed line) instead of guessing.
  - Things that move with you (your car, a passenger's phone, a following tracker) are recognized and not "placed".
- **Which way you're facing:**
  - A fused gyro + compass heading converted to *true* north, reading the back camera when you hold the phone up and
    the top edge when it's flat.
  - The cone on the map is as wide as the compass uncertainty, and the app warns about magnetic interference or
    calibration.
  - Tracking a device gives "turn left 30°" / "dead ahead" guidance on foot and "at 2 o'clock" while driving (the map
    turns with your GPS course at speed, since a compass inside a car is unreliable).
- **More device detail:**
  - Signal stats and advertising interval, connectable / long-range Bluetooth, and AirPods battery levels.
  - iBeacon / Eddystone decoding, Fast Pair and Swift Pair.
  - Wi-Fi AP name, number of connected clients and channel load, country, roaming and Passpoint support.
  - How many access points share a network name, first seen and days seen, and the building a device is likely in.

## What's new in v2
- **Search modes:** ALL · PHONES · WEAR/AUDIO · TRACKERS · CAMS/IOT · VEHICLES · DRONES · POLICE/ALPR · NETWORKS.
- **Police / ALPR detection**
  - **Flock Safety** over the air: Flock hardware MAC prefixes, `Flock-XXXXXX` / "Flock Camera net." networks,
    Penguin / "FS Ext Battery" packs, the Flock BLE company ID, the Flock accessory service.
  - **Raven / ShotSpotter** gunshot detectors (BLE service IDs, SoundThinking MAC prefix).
  - **Axon** body cams, Tasers and holster sensors (BLE prefix `00:25:DF`).
  - **Fleet routers** (Cradlepoint-style `IBR900-xxx`, Sierra Wireless, etc.). These are common in police cars, but also
    in ambulances, buses and businesses, so they're shown without a pop-up.
  - **Mapped ALPRs:** 336k+ cameras volunteers mapped on OpenStreetMap (DeFlock). AirScope downloads the ones within 8 km,
    caches them for offline use, and alerts when one is **ahead of you within 400 m while driving**, or within 150 m on foot.
    These have **real distance and direction** from GPS.
- **Live street map (v2.1):** OpenStreetMap roads, street names, buildings, water and parks around your GPS position,
  in 2D or a tilted **3D** view with raised buildings. You're the blue dot with an accuracy circle and heading cone.
  - **Mapped ALPRs** sit at their real positions with a cone showing which way the camera faces. Remote ID drones sit
    where they report being.
  - **Radios are placed on the map from your movement.** A phone can't tell which direction a signal comes from, so
    AirScope records signal strength at each GPS spot as you walk or drive and works out where the device must be.
    That's the same idea wardriving tools use.
    - Solid pin + error circle = located.
    - Hollow marker = not located yet. It sits at the right *distance* but a placeholder direction. Walk 10–20 m in a
      couple of directions to pin it down.
    - Selecting an unlocated device shows its distance band as dashed rings around you.
  - **Gestures (like a maps app):**
    - One finger: pan, with fling.
    - Pinch: zoom. Double-tap: zoom in.
    - Two-finger twist: rotate.
    - Two-finger drag up/down: tilt, in 3D.
    - Tap: select.
  - **Map buttons:** ◎ follows you again, N/⬆ switches north-up or heading-up, and ＋/－ zoom.
  - Map data downloads once per area (about 1.5 km) and is cached for offline use. It needs the Network permission on GrapheneOS.
- **Smoother:** all scanning, classification and scoring runs on a background engine thread. The UI only draws snapshots.
- **Better distance**
  - Kalman-filtered signal strength, so readings don't jump around.
  - Per-device calibration from iBeacon/Eddystone measured power or advertised TX power.
  - Environment profiles (**ENV:** OPEN / INDOOR / DENSE / CAR).
  - A likely **range** (e.g. "~3.2 m (2.0–5.1)") instead of a single fake-precise number.
  - **Wi-Fi RTT:** real measured distance to access points that support 802.11mc. The Pixel 8 Pro supports this.
  - **Drone Remote ID:** a drone that broadcasts its GPS position gets a real distance and bearing.
- **Better labels**
  - Full IEEE MAC-vendor and Bluetooth SIG company/service tables, downloaded when GitHub builds the app.
  - Apple Continuity decoding: AirPods/Beats model, iPhone, Watch, HomePod, Find My.
  - Device type from the BLE "appearance" field.
  - WPS info from Wi-Fi beacons (e.g. "HP OfficeJet Pro 9015 (Printer/scanner)").
  - Tesla phone keys, dash cams, OBD dongles, car hotspots, phone hotspots, smart-home gear.
  - Long-press any row for every detail.
- **Self-updates** from this repo's GitHub Releases (see below).
- **Setup checklist** (MORE → Setup & permissions) that requests every permission and setting the app needs.

## Install
1. On the Pixel, open https://github.com/Bobbyjohn95/Airscope/releases/latest, tap **AirScope.apk**, and open it from Files.
   (That link always points to the newest build that can update itself; builds marked "one-time key" can't.)
   Allow installs from Files when asked. Play Protect may warn about an unknown developer; that's expected for your own build.
2. Open AirScope. The setup checklist appears: tap **FIX** on each item. It covers Location, Nearby devices, Notifications,
   battery unrestricted, Location and Bluetooth on, and allowing it to install its own updates.
3. Tap **START**.

**Coming from a "one-time key" build (2–8):** uninstall the old AirScope first (it was signed with a different key),
then install the new one. This is needed only once.

## Automatic updates (one-time setup on github.com, no password in the app)
Android only installs an update signed with the **same key** as the installed app. GitHub's build machines are wiped
after every build, so the key is regenerated from one secret passphrase each time. The passphrase lives only in GitHub's
encrypted secrets and never in the code. Builds made without it are published as **pre-releases** marked "one-time key",
and the updater ignores them.

1. **Add the signing secret** (in AirScope: MORE → Updates… → **SET SECRET** opens the page).
   It must be under Settings → Secrets and variables → **Actions** → *Repository secrets*
   (not Environments, Codespaces or Dependabot).
   - Name: `AIRSCOPE_SIGNING_SEED` (exactly)
   - Value: a long passphrase **you make up** (20+ characters). You never type it into the app.
     Keep a copy somewhere safe: if you ever change it, you'll have to reinstall once more.
2. **Make the repo public** so the app can download builds without a token: repo → Settings → General →
   Danger Zone → **Change visibility → Public**. Nothing secret is in the code; the signing passphrase stays private.
3. **Rebuild.** Repo → Actions → **Build APK** → **Run workflow** (or push any change).
4. **Reinstall once.** Uninstall AirScope, then install the new build from **Releases** (not marked "one-time key").
5. In the setup checklist, allow **"Install unknown apps"** for AirScope.

The Updates screen shows whether the installed copy has the permanent key, and why a check failed (repo private, no
auto-installable build yet, rate limit). A private repo still works if an older version saved a GitHub token.

After that, AirScope checks for new builds about every 6 hours.
- **Not scanning:** it installs the update by itself.
- **Scanning:** it asks first with a notification, because installing restarts the app.

Every push to this repo creates a new build and release.

## GrapheneOS
- No Google Play Services, no native code, no dynamic code loading, and v2/v3 APK signatures.
- **Network permission:** scanning works with it **off**. Turn it on for mapped ALPRs, self-updates and the iPhone HUD
  (Settings → Apps → AirScope → Permissions → Network).
- Keep the system **Location** toggle on (Google location services aren't needed). Allow **Nearby devices** and **Notifications**.
- **Battery:** Unrestricted. **Wi-Fi scan throttling:** Developer options → Networking → off (optional, for faster Wi-Fi updates).

## Screen-off behavior
- A foreground service, wake lock and filtered BLE scans keep it working in your pocket.
- Android pauses *unfiltered* BLE scans with the screen off. Trackers, Flock BLE, Raven, Remote ID drones and
  Apple/Samsung devices keep updating. Generic BLE gadgets and Axon (matched by address prefix) need the screen on,
  or the app in the foreground.
- Wi-Fi and mapped-ALPR alerts keep working with the screen off.

## Web HUD on your iPhone
iPhones can't scan Wi-Fi or Bluetooth from a browser, so the Pixel scans and the iPhone displays it.
1. In AirScope tap **START**, then **HUD**. A link like `http://192.168.1.23:8787/?k=xxxxxxxxxx` appears.
2. Open it in Safari on the same Wi-Fi (or join the Pixel's hotspot).
3. Share → **Add to Home Screen**.

The HUD has the same modes and 3D radar. The `k=` key keeps other people on the network out.

## Honest limits
- **Direction:** phones can't measure where a radio signal comes from. Devices get a map position only after you've
  measured them from spots far enough apart (walking a loop works best; a straight line can't tell which side of the
  road something is on, so it stays uncertain). Mapped ALPRs and Remote ID drones are exact.
- **GPS:** a phone fix is typically 1–3 m under open sky and worse in cities, tunnels or deep inside a car.
  Nothing on a phone makes it "perfect"; the filter makes it steadier and honest about its error.
- **Heading:** compasses are thrown off by cars, steel and magnetic cases. The app detects this and widens the cone,
  but it can't remove the interference.
- **Distance:** distance from signal strength is an estimate, so it's shown as a range. Bodies, walls and pockets change it.
  Wi-Fi RTT and GPS-based items are measured.
- **Flock cameras over the air:** phones can't capture Wi-Fi probe requests, which is how ESP32 detectors catch most of them.
  The mapped-ALPR alerts cover that gap.
- **Flags:** a flag is a reason to look closer, not proof. Fleet routers and contract-manufacturer MAC prefixes in particular
  have innocent explanations.
- **Not detectable on a phone:** cell-site simulators ("Stingrays"). That needs dedicated hardware such as EFF's Rayhunter.

## Build it yourself
- **GitHub:** every push runs `.github/workflows/build-apk.yml` and publishes `AirScope.apk` under Releases.
- **Android Studio:** open the folder → Build → Build APK(s). Local builds use the debug key and lack the full vendor tables
  unless you run `python3 tools/fetch_vendor_db.py app/src/main/assets`.

Credits and licenses for third-party data: see `NOTICE`.
