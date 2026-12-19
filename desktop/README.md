# AirScope desktop (beta) — Windows and Linux

A passive Wi-Fi + Bluetooth LE observer for a laptop, with the same web HUD as the phone app. **Beta:** it is a
separate program that shares the phone app's ideas, vendor tables and signatures, not its code.

## What it does
- Reads the Wi-Fi network list your operating system already keeps (Windows: `netsh` + WlanAPI; Linux: NetworkManager's
  `nmcli`, or `iw` as root) and Bluetooth LE advertisements (through the optional `bleak` package: WinRT on Windows,
  BlueZ on Linux). **It only listens.** Nothing is sent to any device; nothing leaves the computer.
- Classifies what it sees the way the phone does: phones, wearables, trackers (AirTag away from owner, Tile,
  SmartTag, Chipolo), cameras/IoT, vehicles, drones, police/Flock/Axon gear, attack hardware (Pineapple, deauther,
  Marauder, O.MG, Flipper Zero), owner names from device names, Wi-Fi security grades A–F, evil-twin hints.
- Shows it in your browser at http://127.0.0.1:8787/ using the phone's HUD page (radar view, list, SECURITY chip).
  The line at the top is the laptop's version of the phone's status sentence ("Around this computer, quiet: 6
  devices; no GPS on a laptop, so following can't be judged."): red for an attack tool; amber for an open network that
  shares a secured network's name (a laptop keeps no list of networks you know, so it cannot tell an evil twin from a
  guest portal) or a tracker that has been in range for 10+ minutes (it cannot tell "near you" from a neighbour's tag);
  cyan otherwise. It repeats only what the scorer found; nothing is judged in the browser.
- **Session report.** Ctrl-C stops the scan and prints a plain-words report shaped like the phone's trip report: how
  long, how many devices by kind, which Bluetooth devices came back after a gap, trackers that stayed in range (and
  for how long at a stretch), attack tools, open copies of secured network names, the access points by grade. While
  the scan runs, the same report "so far" is at http://127.0.0.1:8787/api/report?k=local. Honest by construction: a
  laptop has no GPS, so it says "unknown" for anything that would need one (distance, places, what moved with you,
  mapped cameras) and it says so when it can't tell a neighbour's tag from one near you.
- **Bluetooth pairing spam.** The phone's one-shot spam watch, on the laptop: a Flipper-style flood of fake
  "earbuds / pairing" advertisements (Apple proximity pairing and Nearby Action, Google Fast Pair, Microsoft Swift
  Pair, the kinds that make phones and Windows show pop-ups) is told apart from real earbuds as far as addresses
  can tell: spam packets each use a throw-away address never heard again, real earbuds keep one for minutes. 15 or
  more such one-shot addresses within 10 s is called a flood: the line at the top goes red ("this looks like Bluetooth
  pairing spam right now"), one `EVENT` line is printed (at most one per 5 min) naming the strongest signal, and the
  session report counts it once. It is a rule of thumb, not proof: a crowd of iPhones heard once each from far away
  can look the same, and the packets cannot name the source (the strongest signal may be near it, or not). Nothing
  is counted in the first 30 s after the Bluetooth radio starts, when everything looks new.
- **Mirror mode** shows the phone's live HUD instead: `--mirror http://<phone-ip>:8787/?k=<token>` (the address the
  phone shows under HUD).

## Honest limits
- No GPS on a laptop: no map placement, no "moved with you", no mapped ALPR cameras. Distances are rough ranges
  from signal strength only.
- Wi-Fi updates only as often as the OS rescans (Windows rescans every few seconds while disconnected and much less
  often while connected; NetworkManager every 10–30 s). Nothing is forced.
- On Windows the signal is read in dBm from the list Windows keeps (WlanAPI, the same cached scan `netsh` prints;
  nothing is scanned for). When that list cannot be read, `netsh`'s percentage is converted to dBm approximately;
  the status line and the session report say which of the two it was.
- Bluetooth needs `bleak` (`pip install -r requirements.txt`) and a BLE adapter; without it the Wi-Fi part still works.

## Run from source
    cd desktop
    pip install -r requirements.txt        # optional, for Bluetooth
    python -m airscope_desktop              # opens the HUD in your browser
    python -m airscope_desktop --no-ble --no-browser --port 8787
    python -m airscope_desktop --mirror "http://192.168.1.20:8787/?k=abcdefghjk"

## Builds
Every push that touches `desktop/` runs the tests on Windows and Linux and attaches `airscope-desktop-windows` and
`airscope-desktop-linux` (PyInstaller folders) to the workflow run under GitHub → Actions → "Desktop beta".
Download, unzip, run `airscope-desktop` (Linux: `chmod +x` first). Unsigned: Windows SmartScreen will ask once.

## Tests
    python -m unittest discover -s desktop/tests -v
