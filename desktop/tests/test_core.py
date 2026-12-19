"""Unit tests for the desktop beta (stdlib unittest; run with `python -m unittest discover -s desktop/tests`)."""
import os
import sys
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

import json  # noqa: E402

from airscope_desktop import core, scanners, wlanapi  # noqa: E402
from airscope_desktop.__main__ import state_json  # noqa: E402

NETSH = """
Interface name : Wi-Fi
There are 3 networks currently visible.

SSID 1 : HomeNet
    Network type            : Infrastructure
    Authentication          : WPA2-Personal
    Encryption              : CCMP
    BSSID 1                 : a4:11:22:33:44:55
         Signal             : 80%
         Radio type         : 802.11ac
         Channel            : 36
    BSSID 2                 : a4:11:22:33:44:56
         Signal             : 40%
         Channel            : 6

SSID 2 : Pineapple_3F2A
    Network type            : Infrastructure
    Authentication          : Open
    Encryption              : None
    BSSID 1                 : 00:13:37:aa:3f:2a
         Signal             : 60%
         Channel            : 1

SSID 3 :
    Network type            : Infrastructure
    Authentication          : WPA3-Personal
    Encryption              : CCMP
    BSSID 1                 : 10:20:30:40:50:60
         Signal             : 20%
         Channel            : 149
"""

NMCLI = """HomeNet:A4\\:11\\:22\\:33\\:44\\:55:36:5180 MHz:80:WPA2
Guest Cafe:B4\\:11\\:22\\:33\\:44\\:55:6:2437 MHz:55:
Old:C4\\:11\\:22\\:33\\:44\\:55:11:2462 MHz:30:WEP
"""

IW = """BSS a4:11:22:33:44:55(on wlan0)
\tfreq: 5180
\tsignal: -52.00 dBm
\tSSID: HomeNet
\tRSN:\t * Version: 1
\t\t * Authentication suites: PSK
BSS c4:11:22:33:44:55(on wlan0)
\tfreq: 2462
\tsignal: -80.00 dBm
\tcapability: ESS Privacy (0x0411)
\tSSID: Old
\tWPS:\t * Version: 1.0
"""


class ParserTests(unittest.TestCase):
    def test_netsh(self):
        nets = scanners.parse_netsh(NETSH)
        self.assertEqual([n.bssid for n in nets], ["a4:11:22:33:44:55", "a4:11:22:33:44:56", "00:13:37:aa:3f:2a", "10:20:30:40:50:60"])
        self.assertEqual(nets[0].ssid, "HomeNet"); self.assertEqual(nets[0].rssi, -60); self.assertEqual(nets[0].freq, 5180)
        self.assertIn("[WPA2-PSK-CCMP]", nets[0].caps)
        self.assertEqual(nets[2].caps, "[ESS]"); self.assertEqual(nets[2].freq, 2412)
        self.assertEqual(nets[3].ssid, ""); self.assertIn("SAE", nets[3].caps)

    def test_nmcli(self):
        nets = scanners.parse_nmcli(NMCLI)
        self.assertEqual(len(nets), 3)
        self.assertEqual(nets[0].bssid, "a4:11:22:33:44:55"); self.assertEqual(nets[0].freq, 5180); self.assertIn("WPA2", nets[0].caps)
        self.assertEqual(nets[1].ssid, "Guest Cafe"); self.assertEqual(nets[1].caps, "[ESS]")
        self.assertIn("[WEP]", nets[2].caps)

    def test_iw(self):
        nets = scanners.parse_iw(IW)
        self.assertEqual(len(nets), 2)
        self.assertEqual(nets[0].ssid, "HomeNet"); self.assertEqual(nets[0].rssi, -52); self.assertIn("WPA2", nets[0].caps)
        self.assertIn("[WEP]", nets[1].caps); self.assertTrue(nets[1].wps)

    def test_wlanapi_bss_list(self):
        """A WLAN_BSS_LIST built the way wlanapi.dll fills one (x64 layout) parses to dBm readings by BSSID."""
        import ctypes
        self.assertTrue(wlanapi.layout_ok())
        self.assertEqual(ctypes.sizeof(wlanapi.WLAN_BSS_ENTRY), 360)
        self.assertEqual(wlanapi.WLAN_BSS_ENTRY.lRssi.offset, 56)
        self.assertEqual(wlanapi.WLAN_BSS_ENTRY.ulChCenterFrequency.offset, 92)

        import struct

        # Packed by hand at the offsets wlanapi.h documents for x64 (NOT through the ctypes struct, so a wrong
        # field type or padding in wlanapi.py is caught rather than mirrored): DOT11_SSID 0, uPhyId 36, bssid 40,
        # type 48, phy 52, lRssi 56, quality 60, inRegDomain 64, beacon 66, timestamps 72/80, caps 88, freq 92,
        # rate set 96, IE offset/size 352/356.
        fmt = "<I32sI6s2xiiiIBxH4xQQH2xII252sII"
        self.assertEqual(struct.calcsize(fmt), 360)

        def entry(bssid, rssi, khz, ssid=b"HomeNet"):
            return struct.pack(fmt, len(ssid), ssid, 0, bytes.fromhex(bssid.replace(":", "")), 1, 7, rssi, 80, 1, 100,
                               123456, 654321, 0x0411, khz, 8, b"", 360, 16)

        entries = [
            entry("a4:11:22:33:44:55", -47, 5180000),
            entry("a4:11:22:33:44:56", -71, 2437000),
            entry("00:13:37:aa:3f:2a", 17, 2412000, b"Pineapple_3F2A"),   # impossible RSSI: skipped, estimate kept
            entry("10:20:30:40:50:60", -88, 0, b""),                       # no frequency: 0, netsh's channel stays
            entry("00:00:00:00:00:00", -50, 2412000),                      # empty BSSID: skipped
        ]
        ies = b"\xdd\x00" * 8
        hdr = wlanapi.WLAN_BSS_LIST_HEADER(8 + 360 * len(entries) + len(ies), len(entries))
        buf = bytes(hdr) + b"".join(entries) + ies
        r = wlanapi.parse_bss_list(buf)
        self.assertEqual(sorted(r), ["10:20:30:40:50:60", "a4:11:22:33:44:55", "a4:11:22:33:44:56"])
        self.assertEqual((r["a4:11:22:33:44:55"].rssi, r["a4:11:22:33:44:55"].freq, r["a4:11:22:33:44:55"].ssid), (-47, 5180, "HomeNet"))
        self.assertEqual((r["10:20:30:40:50:60"].rssi, r["10:20:30:40:50:60"].freq), (-88, 0))
        # Truncated or lying buffers give nothing rather than garbage
        self.assertEqual(wlanapi.parse_bss_list(buf[:7]), {})
        self.assertEqual(wlanapi.parse_bss_list(bytes(wlanapi.WLAN_BSS_LIST_HEADER(10 ** 6, 2)) + entries[0]), {})
        short = bytes(wlanapi.WLAN_BSS_LIST_HEADER(8 + 360, 3)) + entries[0]   # claims 3 items in one item's bytes
        self.assertEqual(wlanapi.parse_bss_list(short), {})
        self.assertEqual(wlanapi.parse_bss_list(bytes(wlanapi.WLAN_BSS_LIST_HEADER(8 + 360 * 5000, 5000)) + entries[0] * 5000), {})
        self.assertEqual(wlanapi.parse_bss_list(b""), {})
        # Edges: RSSI 0 and -120 are kept, 1 and -121 skipped; a frequency outside Wi-Fi bands is 0; UTF-8 SSID decoded
        edges = [entry("02:00:00:00:00:01", 0, 2412000), entry("02:00:00:00:00:02", -120, 5180000),
                 entry("02:00:00:00:00:03", 1, 2412000), entry("02:00:00:00:00:04", -121, 2412000),
                 entry("02:00:00:00:00:05", -60, 9999000, "Caf\u00e9 \u00fc".encode())]
        r2 = wlanapi.parse_bss_list(bytes(wlanapi.WLAN_BSS_LIST_HEADER(8 + 360 * 5, 5)) + b"".join(edges))
        self.assertEqual(sorted(r2), ["02:00:00:00:00:01", "02:00:00:00:00:02", "02:00:00:00:00:05"])
        self.assertEqual((r2["02:00:00:00:00:05"].freq, r2["02:00:00:00:00:05"].ssid), (0, "Caf\u00e9 \u00fc"))

        # Overlay on the netsh list: matched BSSIDs get the driver's dBm, the rest keep the % estimate
        nets = scanners.parse_netsh(NETSH)
        self.assertEqual(scanners.merge_dbm(nets, r), 3)
        by = {n.bssid: n for n in nets}
        self.assertEqual(by["a4:11:22:33:44:55"].rssi, -47)
        self.assertEqual(by["a4:11:22:33:44:56"].rssi, -71)
        self.assertEqual(by["00:13:37:aa:3f:2a"].rssi, -70)        # 60 % -> estimate kept
        self.assertEqual(by["10:20:30:40:50:60"].rssi, -88)
        self.assertEqual(by["10:20:30:40:50:60"].freq, 5745)       # netsh's channel 149 kept when WlanAPI carried none
        self.assertEqual(by["a4:11:22:33:44:56"].freq, 2437)       # netsh's channel 6 agrees
        self.assertEqual(scanners.merge_dbm(nets, {}), 0)
        # Not on Windows: the DLL path says so (None), so the caller keeps the estimate
        if not sys.platform.startswith("win"):
            self.assertIsNone(wlanapi.read_bss_readings())
            self.assertEqual(scanners.signal_source(), scanners.SIGNAL_ESTIMATED)
        # The status phrase for every outcome of a pass
        t = scanners.signal_source_text
        self.assertEqual(t(4, 0, None), scanners.SIGNAL_ESTIMATED + " (WlanAPI not readable)")
        self.assertEqual(t(0, 0, {}), scanners.SIGNAL_ESTIMATED + " (no networks listed yet)")
        self.assertEqual(t(0, 0, r), scanners.SIGNAL_ESTIMATED + " (no networks listed yet)")
        self.assertEqual(t(4, 0, {}), scanners.SIGNAL_ESTIMATED + " (WlanAPI empty)")
        self.assertEqual(t(4, 0, r), scanners.SIGNAL_ESTIMATED + " (WlanAPI listed none of them)")
        self.assertEqual(t(4, 3, r), "signal in dBm from WlanAPI (3 of 4; the rest estimated from netsh's %)")
        self.assertEqual(t(4, 4, r), "signal in dBm from WlanAPI (4 of 4)")

    def test_wlanapi_dll_path(self):
        """The Windows call path against a fake wlanapi.dll: the 532-byte interface stride, every list freed once,
        the handle closed on every path, refusals (access denied) reported as None, two adapters -> stronger reading."""
        import ctypes
        import struct
        fmt = "<I32sI6s2xiiiIBxH4xQQH2xII252sII"

        def entry(bssid, rssi):
            return struct.pack(fmt, 7, b"HomeNet", 0, bytes.fromhex(bssid.replace(":", "")), 1, 7, rssi, 80, 1, 100, 1, 2, 0x0411, 2412000, 0, b"", 360, 0)

        lists = [bytes(wlanapi.WLAN_BSS_LIST_HEADER(8 + 360, 1)) + entry("a4:11:22:33:44:55", -70),
                 bytes(wlanapi.WLAN_BSS_LIST_HEADER(8 + 360 * 2, 2)) + entry("a4:11:22:33:44:55", -50) + entry("a4:11:22:33:44:56", -80)]
        guids = [bytes(range(16)), bytes(range(16, 32))]

        class FakeDll:
            def __init__(self, rcs, fail_in=None):
                self.rcs, self.fail_in, self.freed, self.closed, self.seen = list(rcs), fail_in, 0, 0, []
                self.keep = []
                for name in ("WlanOpenHandle", "WlanEnumInterfaces", "WlanGetNetworkBssList", "WlanFreeMemory", "WlanCloseHandle"):
                    setattr(self, name, (lambda f: (lambda *a: f(*a)))(getattr(self, name)))  # plain functions take .argtypes
            def WlanOpenHandle(self, ver, res, pneg, phandle):
                phandle._obj.value = 0x1234
                return 0
            def WlanEnumInterfaces(self, h, res, pp):
                body = b"".join(g + b"\0" * 512 + struct.pack("<i", 1) for g in guids)
                buf = ctypes.create_string_buffer(bytes(wlanapi.WLAN_INTERFACE_INFO_LIST_HEADER(2, 0)) + body)
                self.keep.append(buf)
                pp._obj.value = ctypes.addressof(buf)
                return 0
            def WlanGetNetworkBssList(self, h, pguid, pssid, btype, sec, res, pp):
                self.seen.append(bytes(pguid._obj))
                i = len(self.seen) - 1
                if self.fail_in == i:
                    raise RuntimeError("boom")
                rc = self.rcs[i]
                if rc:
                    return rc
                buf = ctypes.create_string_buffer(lists[i])
                self.keep.append(buf)
                pp._obj.value = ctypes.addressof(buf)
                return 0
            def WlanFreeMemory(self, p):
                self.freed += 1
            def WlanCloseHandle(self, h, res):
                self.closed += 1
                return 0

        real_platform, real_windll = sys.platform, getattr(ctypes, "WinDLL", None)
        try:
            sys.platform = "win32"
            fake = FakeDll([0, 0])
            ctypes.WinDLL = lambda name: fake
            r = wlanapi.read_bss_readings()
            self.assertEqual(fake.seen, guids)                       # second GUID found 532 bytes after the first
            self.assertEqual((fake.freed, fake.closed), (3, 1))      # two BSS lists + the interface list, one close
            self.assertEqual({k: v.rssi for k, v in r.items()}, {"a4:11:22:33:44:55": -50, "a4:11:22:33:44:56": -80})

            fake = FakeDll([5, 5])                                   # ERROR_ACCESS_DENIED on both adapters -> None
            ctypes.WinDLL = lambda name: fake
            self.assertIsNone(wlanapi.read_bss_readings())
            self.assertEqual((fake.freed, fake.closed), (1, 1))

            fake = FakeDll([5, 0])                                   # one refused, one answered -> readings
            ctypes.WinDLL = lambda name: fake
            self.assertEqual(sorted(wlanapi.read_bss_readings()), ["a4:11:22:33:44:55", "a4:11:22:33:44:56"])
            self.assertEqual((fake.freed, fake.closed), (2, 1))

            fake = FakeDll([0, 0], fail_in=1)                        # an exception mid-way still frees and closes
            ctypes.WinDLL = lambda name: fake
            self.assertIsNone(wlanapi.read_bss_readings())
            self.assertEqual((fake.freed, fake.closed), (2, 1))

            ctypes.WinDLL = lambda name: (_ for _ in ()).throw(OSError("no dll"))
            self.assertIsNone(wlanapi.read_bss_readings())
        finally:
            sys.platform = real_platform
            if real_windll is None:
                del ctypes.WinDLL
            else:
                ctypes.WinDLL = real_windll


class CoreTests(unittest.TestCase):
    def setUp(self):
        self.db = core.VendorDb()
        self.db.load_oui(["a41122\tSome Router Co., Ltd.", "003044\tCradlepoint, Inc", "0025df\tTaser International"])
        self.db.load_companies(["004c\tApple, Inc.", "0075\tSamsung Electronics Co. Ltd."])

    def test_vendor(self):
        self.assertEqual(self.db.vendor("A4:11:22:00:00:01"), "Some Router")
        self.assertIsNone(self.db.vendor("a6:11:22:00:00:01"))  # randomized
        self.assertEqual(self.db.company(0x004C), "Apple")

    def test_wifi_classification(self):
        c = core.classify_wifi("00:13:37:aa:3f:2a", "Pineapple_3F2A", "[ESS]", self.db)
        self.assertTrue(c.attack_tool); self.assertEqual(c.label, "Wi-Fi Pineapple / Hak5 tool")
        self.assertFalse(core.classify_wifi("a4:11:22:33:44:55", "Pineapple Cafe", "[WPA2-PSK-CCMP][ESS]", self.db).attack_tool)
        self.assertFalse(core.classify_wifi("a4:11:22:33:44:55", "Marauders", "[WPA2-PSK-CCMP][ESS]", self.db).attack_tool)
        # A "Marauder" name is a 15-pt note (below MEDIUM), not a tool verdict: the firmware broadcasts no name of its own
        for m in ("MarauderAP", "marauder", "Marauder_1a2b", "ESP32 Marauder", "ESP32-Marauder"):
            r = core.classify_wifi("a4:11:22:33:44:55", m, "[WPA2-PSK-CCMP][ESS]", self.db)
            self.assertFalse(r.attack_tool, m); self.assertNotEqual(r.label, "ESP32 Marauder (attack tool)")
            self.assertTrue(any(f.points == 15 and "chosen name" in f.text for f in r.findings), m); self.assertLess(sum(f.points for f in r.findings), 25, m)
        pd = core.classify_wifi("00:30:44:00:00:01", "IBR900-1a2", "[WPA2-PSK-CCMP][ESS]", self.db)
        self.assertEqual(pd.category, "VEHICLE")
        pol = core.classify_wifi("00:30:44:00:00:02", "CCPD 1234", "[WPA2-PSK-CCMP][ESS]", self.db)
        self.assertEqual(pol.category, "POLICE"); self.assertEqual(pol.label, "Police vehicle")
        self.assertEqual(core.classify_wifi("a6:00:00:00:00:01", "Mike's iPhone", "[WPA2-PSK-CCMP][ESS]", self.db).label, "iPhone hotspot")
        self.assertEqual(core.security_grade("[RSN-SAE-CCMP][ESS]")[0], "A")
        # WPA3 transition mode (WPA2-PSK still accepted) is graded like WPA2, and says why
        for caps in ("[WPA2-PSK-CCMP][RSN-PSK+SAE-CCMP][ESS]", "[RSN-PSK-SAE-CCMP][ESS]", "[RSN-FT/PSK+PSK+FT/SAE+SAE-CCMP][ESS]"):
            g, why = core.security_grade(caps)
            self.assertEqual(g, "B", caps); self.assertIn("transition", why)
            self.assertEqual(core.security_label(caps), "WPA3"); self.assertFalse(core.is_weak(caps))
        self.assertEqual(core.security_grade("[WPA2-PSK-CCMP][RSN-PSK+SAE-CCMP][ESS][WPS]", wps=True)[0], "C")
        for caps in ("[RSN-SAE-H2E-CCMP][ESS]", "[RSN-EAP+SAE-CCMP][ESS]"):
            self.assertEqual(core.security_grade(caps)[0], "A", caps)
        self.assertEqual(core.security_grade("[WPA2-PSK-CCMP][ESS]", wps=True)[0], "C")
        self.assertTrue(core.is_weak("[WEP][ESS]")); self.assertFalse(core.is_weak("[WPA2-PSK-CCMP][ESS]"))
        # name words must be whole words: neighbours' networks are not cameras, cars or Flock gear
        for n in ("Penguin_5G", "Club Penguin", "Flockhart Family"):
            self.assertNotEqual(core.classify_wifi("02:aa:bb:cc:dd:01", n, "[WPA2-PSK-CCMP][ESS]", self.db).category, "POLICE", n)
        self.assertEqual(core.classify_wifi("02:aa:bb:cc:dd:02", "Flock Cam 2", "[WPA2-PSK-CCMP][ESS]", self.db).category, "POLICE")
        self.assertEqual(core.classify_wifi("02:aa:bb:cc:dd:02", "Penguin-1234567890", "[WPA2-PSK-CCMP][ESS]", self.db).category, "POLICE")
        for n in ("Stanford_Guest", "Oxford Apartments", "Clifford", "Rhonda's WiFi", "Campbell Family", "Camden 2.4",
                  "Cambridge Inn", "Charlotte", "Carlos", "Ernest Home", "Wizards Den", "Camry", "Camaro Club", "Huerta", "Despy", "Kasandra", "Lincolnshire"):
            c = core.classify_wifi("02:aa:bb:cc:dd:03", n, "[WPA2-PSK-CCMP][ESS]", self.db)
            self.assertNotIn(c.category, ("VEHICLE", "CAMERA_IOT"), f"{n}: {c.category} {c.label}")
        for n in ("Ford SYNC", "Ford_SYNC", "FordPass", "FordWiFi-1234", "MyFord Touch", "Honda HFT", "MyHonda", "2019Honda", "LincolnWiFi", "Lincoln-MKZ", "Lincoln_Navigator", "MyLincoln", "OBDII", "WiFi_OBDII", "VeepeakOBD", "Veepeak-OBD2"):
            self.assertEqual(core.classify_wifi("02:aa:bb:cc:dd:04", n, "[WPA2-PSK-CCMP][ESS]", self.db).category, "VEHICLE", n)
        for n in ("Wyze Cam v3", "WyzeCam", "IPCAM-1234", "Cam_2", "BackyardCams", "CamHi", "Dashcam", "Camera_Front", "Arlo-5G", "MyArlo", "NETGEAR_ARLO", "SpyCam", "Mini_Spy", "Nest-Hub", "Google_Nest", "GoogleNest", "WiZ_Bulb", "Hue Bridge", "Hue_Bridge", "HueBridge", "Philips_hue"):
            self.assertIn(core.classify_wifi("02:aa:bb:cc:dd:05", n, "[WPA2-PSK-CCMP][ESS]", self.db).category, ("CAMERA_IOT", "VEHICLE"), n)

    def test_ble_classification(self):
        tag = core.classify_ble("f1:22:33:44:55:66", None, {0x004C: bytes([0x12, 0x19]) + bytes(25)}, set(), {}, self.db, True)
        self.assertEqual(tag.category, "TRACKER"); self.assertIn("Find My", tag.ble_type)
        pods = core.classify_ble("4a:11:22:33:44:55", None, {0x004C: bytes([0x07, 0x19, 0x01, 0x14, 0x20, 0x55])}, set(), {}, self.db, True)
        self.assertEqual(pods.label, "Apple AirPods Pro 2")
        axon = core.classify_ble("00:25:df:12:34:56", "AXON_CAMERA", {}, set(), {}, self.db, False)
        self.assertEqual(axon.category, "POLICE"); self.assertEqual(axon.label, "Axon police equipment")
        flip = core.classify_ble("80:e1:26:00:00:01", "Flipper Kx9ab3", {}, set(), {}, self.db, False)
        self.assertTrue(flip.attack_tool); self.assertEqual(flip.label, "Flipper Zero")
        mar = core.classify_ble("c1:00:00:00:00:02", "Marauder", {}, set(), {}, self.db, True)
        self.assertFalse(mar.attack_tool); self.assertTrue(any(f.points == 15 for f in mar.findings)); self.assertLess(sum(f.points for f in mar.findings), 25)
        self.assertTrue(core.classify_ble("c1:00:00:00:00:03", "pwnagotchi", {}, set(), {}, self.db, True).attack_tool)
        tile = core.classify_ble("c1:00:00:00:00:01", None, {}, {0xFEED}, {}, self.db, True)
        self.assertEqual(tile.ble_type, "Tile tracker")
        mesh = core.classify_ble("c6:22:33:44:55:66", "Meshtastic_ab3c", {}, set(), {}, self.db, False, uuid128={core.MESHTASTIC_UUID.upper()})
        self.assertEqual((mesh.category, mesh.label, mesh.ble_type, mesh.prio), ("NETWORK", core.MESH_RADIO, core.MESH_RADIO, 85))
        self.assertTrue(mesh.facts["Mesh radio"].startswith("Meshtastic service advertised"))
        named = core.classify_ble("c6:22:33:44:55:67", "KCar_ab3c", {}, set(), {}, self.db, False, uuid128={core.MESHTASTIC_UUID})
        self.assertEqual((named.label, named.prio), (core.MESH_RADIO, 85))
        by_name = core.classify_ble("c6:22:33:44:55:68", "Meshtastic_1F2E", {}, set(), {}, self.db, False)
        self.assertEqual((by_name.label, by_name.ble_type, by_name.prio), (core.MESH_RADIO, core.MESH_RADIO, 70))
        self.assertTrue(by_name.facts["Mesh radio"].startswith("Named in Meshtastic's default form"))
        for n in ("Bob_ab3c", "Meshtastic_ab3cd", "Meshtastic"):
            self.assertNotEqual(core.classify_ble("c6:22:33:44:55:69", n, {}, set(), {}, self.db, False).label, core.MESH_RADIO, n)
        self.assertNotEqual(core.classify_ble("c6:22:33:44:55:6a", None, {}, set(), {}, self.db, False, uuid128={"6ba1b218-15a8-461f-9fa8-5dcae273eafe"}).label, core.MESH_RADIO)
        self.assertNotIn(core.MESH_RADIO, core.TRACKERS)
        dult = core.classify_ble("c6:22:33:44:55:6c", "Meshtastic_ab3c", {}, {0xFCB2}, {}, self.db, True, uuid128={core.MESHTASTIC_UUID})
        self.assertEqual((dult.category, dult.ble_type), ("TRACKER", "Location tracker (cross-platform alert)"))
        self.assertNotEqual(core.classify_ble("c6:22:33:44:55:6e", "Meshtastic_ab3c node", {}, set(), {}, self.db, False).label, core.MESH_RADIO)
        adv = __import__("airscope_desktop.scanners", fromlist=["BleAdvert"]).BleAdvert("C6:22:33:44:55:66", None, -60, {}, ["0000feed-0000-1000-8000-00805f9b34fb", core.MESHTASTIC_UUID.upper()], {})
        self.assertEqual((adv.uuid16, adv.uuid128), ({0xFEED}, {core.MESHTASTIC_UUID}))
        pingu = core.classify_ble("c8:11:22:33:44:55", "Penguin-1234567890", {}, set(), {}, self.db, False)
        self.assertEqual(pingu.category, "POLICE")
        for n in ("Penguins Fan", "Flockhart"):
            self.assertNotEqual(core.classify_ble("c8:11:22:33:44:56", n, {}, set(), {}, self.db, False).category, "POLICE", n)

    def test_remote_id_and_v32_mirror(self):
        # Same vectors as the phone's logic suite (LogicTest.kt "Remote ID -> DRONE with DJI serial" / "location decode")
        basic = bytes([0x00, 0x12]) + b"1581F5BKD225400ABCDE" + bytes(3)
        drone = core.classify_ble("e2:11:22:33:44:55", None, {}, set(), {0xFFFA: bytes([0x0D, 0x01]) + basic}, self.db, True)
        self.assertEqual((drone.category, drone.vendor, drone.facts["Drone serial"], drone.label, drone.prio),
                         ("DRONE", "DJI", "1581F5BKD225400ABCDE", "DJI drone (Remote ID)", 90))
        self.assertTrue(any(f.points == 35 and "Remote ID" in f.text for f in drone.findings))
        loc = bytearray(25); loc[0] = 0x10
        loc[5:9] = (339_234_567).to_bytes(4, "little", signed=True); loc[9:13] = (-847_012_345).to_bytes(4, "little", signed=True)
        loc[15:17] = (2100).to_bytes(2, "little")  # geodetic altitude: (2100 * 0.5) - 1000 = 50 m
        loc[1] = 0x00; loc[3] = 40  # speed multiplier 0.25 -> 10 m/s
        rid = core.parse_remote_id(bytes([0x0D, 0x02]) + bytes(loc))
        self.assertAlmostEqual(rid["lat"], 33.9234567, places=6); self.assertAlmostEqual(rid["lon"], -84.7012345, places=6)
        self.assertEqual((rid["alt_m"], rid["speed_ms"]), (50.0, 10.0))
        located = core.classify_ble("e2:11:22:33:44:56", None, {}, set(), {0xFFFA: bytes([0x0D, 0x02]) + bytes(loc)}, self.db, True)
        self.assertEqual(located.facts["Drone position"], "33.92346, -84.70123 · 50 m alt")
        # A message pack carries both; a pack inside a pack is ignored (spec, and no crafted recursion)
        pack = bytes([0xF0, 25, 2]) + basic + bytes(loc)
        both = core.parse_remote_id(bytes([0x0D, 0x03]) + pack)
        self.assertEqual((both["serial"], round(both["lat"], 7)), ("1581F5BKD225400ABCDE", 33.9234567))
        # the inner pack's first message sits exactly where an unguarded recursion would read the serial
        nested = bytes([0x0D, 0x04]) + bytes([0xF0, 25, 1]) + bytes([0xF0, 25, 1]) + basic
        self.assertNotIn("serial", core.parse_remote_id(nested))
        # a 10-message pack stops after 9; a pack with another message size is ignored
        ten = bytes([0x0D, 0x05]) + bytes([0xF0, 25, 10]) + bytes(loc) * 9 + basic
        self.assertNotIn("serial", core.parse_remote_id(ten)); self.assertIn("lat", core.parse_remote_id(ten))
        self.assertEqual(core.parse_remote_id(bytes([0x0D, 0x05]) + bytes([0xF0, 24, 1]) + basic), {})
        # speed with the 0.75 multiplier; latitude out of range is dropped (longitude alone is not a position)
        fast = bytearray(loc); fast[1] = 0x01; fast[3] = 100
        self.assertEqual(core.parse_remote_id(bytes([0x0D, 0x01]) + bytes(fast))["speed_ms"], 100 * 0.75 + 63.75)
        far = bytearray(loc); far[5:9] = (910_000_000).to_bytes(4, "little", signed=True)
        self.assertNotIn("lat", core.parse_remote_id(bytes([0x0D, 0x01]) + bytes(far)))
        # a Basic ID whose UAS ID is all NUL or not printable gives no serial; a non-DJI serial leaves the vendor alone
        self.assertNotIn("serial", core.parse_remote_id(bytes([0x0D, 0x01, 0x00, 0x12]) + bytes(23)))
        self.assertNotIn("serial", core.parse_remote_id(bytes([0x0D, 0x01, 0x00, 0x12]) + b"\x01\x02ABC" + bytes(18)))
        other = core.classify_ble("e2:11:22:33:44:58", None, {}, set(), {0xFFFA: bytes([0x0D, 0x01, 0x00, 0x12]) + b"ABCDEFGHIJ1234567890" + bytes(3)}, self.db, True)
        self.assertEqual((other.vendor, other.label, other.facts["Drone serial"]), ("", "drone (Remote ID)", "ABCDEFGHIJ1234567890"))
        self.assertEqual(core.classify_ble("e2:11:22:33:44:59", None, {}, set(), {0xFFFA: bytes([0x0D, 0x01, 0x00])}, self.db, True).label, "drone (Remote ID)")
        # 0xFFFA data without the ASTM app code is NOT a drone (the old desktop rule called every 0xFFFA payload one)
        self.assertIsNone(core.parse_remote_id(bytes([0x0E, 0x01]) + basic))
        not_rid = core.classify_ble("e2:11:22:33:44:57", None, {}, set(), {0xFFFA: bytes([0x0E, 0x01]) + basic}, self.db, True)
        self.assertNotEqual(not_rid.category, "DRONE"); self.assertNotIn("Drone serial", not_rid.facts)
        self.assertIsNone(core.parse_remote_id(bytes([0x0D])))
        self.assertEqual(core.parse_remote_id(bytes([0x0D, 0x01, 0x00])), {})  # too short for a Basic ID: nothing decoded, still Remote ID
        zero = bytearray(25); zero[0] = 0x10  # lat/lon 0,0 = "no position"
        self.assertNotIn("lat", core.parse_remote_id(bytes([0x0D, 0x01]) + bytes(zero)))
        # Tesla phone key (S + 16 hex + C/D/P/R), whole name only
        tesla = core.classify_ble("c1:22:33:44:55:66", "S1a87a5a75f3df858C", {}, set(), {}, self.db, True)
        self.assertEqual((tesla.category, tesla.label, tesla.prio), ("VEHICLE", "Tesla vehicle (phone key)", 66))
        for n in ("S1a87a5a75f3df858X", "S1a87a5a75f3df858", "xS1a87a5a75f3df858C", "S1A87A5A75F3DF858C"):
            self.assertNotEqual(core.classify_ble("c1:22:33:44:55:67", n, {}, set(), {}, self.db, True).label, "Tesla vehicle (phone key)", n)
        # Microsoft 0x0006 subtypes: Connected Devices PC vs Swift Pair accessory (name after the 6- or 3-byte header)
        pc = core.classify_ble("c3:00:00:00:00:01", None, {0x0006: bytes([0x01, 0x09, 0x20]) + bytes(24)}, set(), {}, self.db, True)
        self.assertEqual(pc.label, "Windows PC (Connected Devices)")
        sp = core.classify_ble("c3:00:00:00:00:02", None, {0x0006: bytes([0x03, 0x00, 0x80, 0x00, 0x00, 0x00]) + b"Surface Earbuds"}, set(), {}, self.db, True)
        self.assertEqual((sp.category, sp.label, sp.facts["Swift Pair name"]), ("NETWORK", "Windows Swift Pair accessory", "Surface Earbuds"))
        short = core.classify_ble("c3:00:00:00:00:03", None, {0x0006: bytes([0x03, 0x00, 0x80]) + b"Mouse"}, set(), {}, self.db, True)
        self.assertEqual(short.facts["Swift Pair name"], "Mouse")
        # ("Mouse" above already proves the offset-3 fallback: offset 6 gives "se"); control chars or a 2-char name are no name
        fallback = core.classify_ble("c3:00:00:00:00:07", None, {0x0006: bytes([0x03, 0x00, 0x80]) + b"\x01\x02\x03Pe"}, set(), {}, self.db, True)
        self.assertNotIn("Swift Pair name", fallback.facts)
        self.assertNotIn("Swift Pair name", core.classify_ble("c3:00:00:00:00:08", None, {0x0006: bytes([0x03, 0x00, 0x80, 0, 0, 0]) + b"Hi"}, set(), {}, self.db, True).facts)
        # Tesla beats the Meshtastic name rule; a tracker named like a Tesla key stays a tracker (same as the phone)
        self.assertEqual(core.classify_ble("c1:22:33:44:55:68", "S1a87a5a75f3df858C", {}, {0xFCB2}, {}, self.db, True).category, "TRACKER")
        noname = core.classify_ble("c3:00:00:00:00:04", None, {0x0006: bytes([0x03, 0x00, 0x80, 0x01])}, set(), {}, self.db, True)
        self.assertNotIn("Swift Pair name", noname.facts); self.assertEqual(noname.label, "Windows Swift Pair accessory")
        other = core.classify_ble("c3:00:00:00:00:05", None, {0x0006: bytes([0x02, 0x00])}, set(), {}, self.db, True)
        self.assertEqual((other.label, other.prio), ("Microsoft device", 45))
        self.assertEqual(core.classify_ble("c3:00:00:00:00:06", None, {0x0006: b""}, set(), {}, self.db, True).label, "Microsoft device")

    def test_owner(self):
        self.assertEqual(core.owner("Sarah's AirPods"), "Sarah")
        self.assertEqual(core.owner("iPhone de Juan"), "Juan")
        self.assertEqual(core.owner("Anna-Pixel 8"), "Anna")
        self.assertEqual(core.owner("James iPhone"), "James")
        self.assertEqual(core.owner("Sam's iPhone"), "Sam")
        self.assertEqual(core.owner("Wendy's AirPods"), "Wendy")
        self.assertEqual(core.owner_from_hostname("Sam-MacBook-Pro"), "Sam")
        for bad in ("Sam's WiFi", "Wendy's Guest WiFi", "Sam's Club WiFi", "Denny's Hotspot", "Ben & Jerry's WiFi", "Sams WiFi", "Wendy's TV", "Sam's Car Wash"):
            self.assertIsNone(core.owner(bad), bad)
        self.assertEqual(core.owner("Ben's iPhone Hotspot"), "Ben")
        for bad in ("Tom's Car Wash", "Bob's Phone Shop", "Joe's TV Repair", "Mike's Bike Rentals", "Tom-Car-Wash"):
            self.assertIsNone(core.owner(bad), bad)
        self.assertIsNone(core.owner_from_hostname("Toms-Car-Wash"))
        for good, who in (("Tom's Car", "Tom"), ("Anna's Watch", "Anna"), ("Sarah's Home WiFi", "Sarah"), ("Tom's Car WiFi", "Tom"), ("Mike's TV Sound Bar", "Mike")):
            self.assertEqual(core.owner(good), who, good)
        self.assertIsNone(core.owner("WiFi de Sam"))
        for bad in ("McDonald's Free WiFi", "Living-Room-TV", "Pineapple House", "Galaxy Buds2", "Kids' iPad", "The Smith's House", "Sonos Speaker"):
            self.assertIsNone(core.owner(bad), bad)
        self.assertEqual(core.owner_from_hostname("Johns-MacBook-Pro.local"), "Johns")
        self.assertIsNone(core.owner_from_hostname("DESKTOP-ABC123"))

    def test_store_and_scoring(self):
        st = core.DeviceStore()
        t0 = 1_700_000_000.0
        d = st.upsert("00:13:37:aa:3f:2a", "WIFI", t0)
        d.name, d.security = "Pineapple_3F2A", "[ESS]"
        core.apply(d, core.classify_wifi(d.id, d.name, d.security, self.db))
        d.add_reading(-60, t0)
        alerts = st.rescore(t0 + 1)
        self.assertEqual(alerts, [d]); self.assertEqual(d.level, "HIGH"); self.assertIn("attack-tool", d.sec_tags); self.assertIn("weak-wifi", d.sec_tags)
        self.assertEqual(st.rescore(t0 + 2), [])  # alerts once
        m, lo, hi, _ = core.estimate_distance(d)
        self.assertTrue(lo < m < hi)
        self.assertTrue(st.is_active(d, t0 + 60)); self.assertFalse(st.is_active(d, t0 + 100))

    def test_status_line(self):
        t0 = 1_700_000_000.0
        self.assertEqual(core.status_line([], True, t0), ("Around this computer: nothing heard yet.", "CALM"))
        self.assertEqual(core.status_line([], False, t0)[1], "CALM")
        self.assertTrue(core.status_line([], False, t0)[0].startswith("Not listening"))
        st = core.DeviceStore()
        quiet = []
        for i in range(3):
            d = st.upsert(f"a4:11:22:33:44:{i:02x}", "WIFI", t0)
            d.name, d.security = f"HomeNet{i}", "[WPA2-PSK-CCMP][ESS]"
            core.apply(d, core.classify_wifi(d.id, d.name, d.security, self.db))
            d.add_reading(-70, t0)
            quiet.append(d)
        st.rescore(t0 + 1)
        text, tone = core.status_line(st.active(t0 + 1), True, t0 + 1)
        self.assertEqual(text, "Around this computer, quiet: 3 devices; no GPS on a laptop, so following can't be judged.")
        self.assertEqual(tone, "CALM")
        # an attack tool turns the line red and is named; the no-GPS clause gives way to the alert
        p = st.upsert("00:13:37:aa:3f:2a", "WIFI", t0)
        p.name, p.security = "Pineapple_3F2A", "[ESS]"
        core.apply(p, core.classify_wifi(p.id, p.name, p.security, self.db))
        p.add_reading(-60, t0)
        st.rescore(t0 + 1)
        text, tone = core.status_line(st.active(t0 + 1), True, t0 + 1)
        self.assertEqual(text, "Around this computer, quiet: 4 devices; an attack tool is in range.")
        self.assertEqual(tone, "ALERT")
        # an open network sharing a secured network's name is named too (amber on its own: a laptop cannot tell a twin
        # from a guest portal); next to the attack tool the line stays red
        tw = st.upsert("a4:11:22:33:55:00", "WIFI", t0)
        tw.name, tw.security = "HomeNet0", "[ESS]"
        core.apply(tw, core.classify_wifi(tw.id, tw.name, tw.security, self.db))
        tw.add_reading(-60, t0)
        st.rescore(t0 + 1)
        text, tone = core.status_line(st.active(t0 + 1), True, t0 + 1)
        self.assertEqual(text, "Around this computer, quiet: 5 devices; an attack tool is in range; an open network shares a secured network's name nearby.")
        self.assertEqual(tone, "ALERT")
        twin_only = [d for d in st.active(t0 + 1) if d is not p]
        text, tone = core.status_line(twin_only, True, t0 + 1)
        self.assertEqual(text, "Around this computer, quiet: 4 devices; an open network shares a secured network's name nearby.")
        self.assertEqual(tone, "WATCH")
        # plurals, and "and N more" past two alerts
        p2 = st.upsert("00:13:37:aa:3f:2b", "WIFI", t0)
        p2.name, p2.security = "Pineapple_3F2B", "[ESS]"
        core.apply(p2, core.classify_wifi(p2.id, p2.name, p2.security, self.db))
        p2.add_reading(-60, t0)
        st.rescore(t0 + 1)
        self.assertIn("2 attack tools in range; an open network shares", core.status_line(st.active(t0 + 1), True, t0 + 1)[0])
        # a tracker that has stayed near for a while is amber, and only once it has stayed (not on first sight)
        st2 = core.DeviceStore()
        tag = st2.upsert("c0:ff:ee:00:00:01", "BLE", t0)
        tag.ble_type, tag.category = "Tile tracker", "TRACKER"
        tag.add_reading(-70, t0)
        st2.rescore(t0 + 1)
        self.assertEqual(core.status_line(st2.active(t0 + 1), True, t0 + 1)[1], "CALM")
        for k in range(1, 34):  # heard every 20 s for 11 min (a 2-min gap would start a new presence)
            tag.add_reading(-70, t0 + 20 * k)
        st2.rescore(t0 + 11 * 60 + 1)
        text, tone = core.status_line(st2.active(t0 + 11 * 60 + 1), True, t0 + 11 * 60 + 1)
        self.assertEqual(text, "Around this computer, quiet: 1 device; a tracker has been in range of this computer for 11 min.")
        self.assertEqual(tone, "WATCH")
        # three alert kinds at once: two named, "and 1 more", red wins over amber
        mixed = st.active(t0 + 1) + st2.active(t0 + 11 * 60 + 1)
        text, tone = core.status_line(mixed, True, t0 + 11 * 60 + 1)
        self.assertTrue(text.endswith("2 attack tools in range; an open network shares a secured network's name nearby and 1 more."), text)
        self.assertEqual(tone, "ALERT")
        # two trackers: no single duration is claimed
        tag2 = st2.upsert("c0:ff:ee:00:00:02", "BLE", t0)
        tag2.ble_type, tag2.category = "Samsung SmartTag", "TRACKER"
        for k in range(0, 34):
            tag2.add_reading(-70, t0 + 20 * k)
        st2.rescore(t0 + 11 * 60 + 1)
        self.assertIn("2 trackers have been in range of this computer for a while", core.status_line(st2.active(t0 + 11 * 60 + 1), True, t0 + 11 * 60 + 1)[0])
        # crowd words match the phone: 8 = busy, 40 = crowded
        st3 = core.DeviceStore()
        for i in range(40):
            d = st3.upsert(f"02:00:00:00:00:{i:02x}", "BLE", t0)
            d.add_reading(-80, t0)
        self.assertIn(", crowded: 40 devices", core.status_line(st3.active(t0), True, t0)[0])
        self.assertIn(", busy: 8 devices", core.status_line(st3.active(t0)[:8], True, t0)[0])
        # the HUD state carries it as voice + a null mode (the page shows nothing for null)
        j = json.loads(state_json(st, t0 + 1, "", True))
        self.assertEqual(j["voice"]["tone"], "ALERT"); self.assertTrue(j["voice"]["text"].startswith("Around this computer"))
        self.assertIsNone(j["mode"]); self.assertTrue(j["modeAuto"])

    def test_session_report(self):
        t0 = 1_700_000_000.0
        st = core.DeviceStore()
        st.session_start = t0
        # empty session: honest about the laptop, never a guess
        r = core.session_report(st, t0 + 30)
        self.assertTrue(r.startswith("Session · "))
        self.assertIn("(under a minute)", r)
        self.assertIn("Devices: none heard.", r)
        self.assertIn("Followed you: unknown. A laptop has no GPS", r)
        self.assertIn("Security: nothing to report.", r)
        self.assertIn("Mapped cameras: not checked (no GPS on a laptop", r)
        self.assertNotIn("Wi-Fi access points", r)
        self.assertEqual(core.session_headline(st, t0 + 30), "under a minute · 0 addresses · following unknown (no GPS)")
        self.assertTrue(core.session_report(st, t0 + 30, live=True).startswith("Session so far · "))
        # a secured network, its open twin, an attack tool, a Tile that stayed 12 min, a phone that came back twice
        home = st.upsert("a4:11:22:33:44:55", "WIFI", t0); home.name, home.security = "HomeNet", "[WPA2-PSK-CCMP][ESS]"
        twin = st.upsert("a4:11:22:33:55:00", "WIFI", t0); twin.name, twin.security = "HomeNet", "[ESS]"
        pine = st.upsert("00:13:37:aa:3f:2a", "WIFI", t0); pine.name, pine.security = "Pineapple_3F2A", "[ESS]"
        for d in (home, twin, pine):
            core.apply(d, core.classify_wifi(d.id, d.name, d.security, self.db))
            d.add_reading(-60, t0)
        tile = st.upsert("c0:ff:ee:00:00:01", "BLE", t0); tile.name = "Tile"
        core.apply(tile, core.classify_ble(tile.id, "Tile", {}, {0xFEED}, {}, self.db))
        self.assertIn(tile.ble_type, core.TRACKERS)
        phone = st.upsert("c0:ff:ee:00:00:02", "BLE", t0); phone.category = "PHONE"; phone.name = "Pixel"
        st.rescore(t0 + 1)  # the scan loop scores every second; the report repeats what the scorer found, it never re-judges
        for s_ in range(0, 12 * 60 + 1, 30):  # the Tile is heard every 30 s for 12 min
            tile.add_reading(-70, t0 + s_)
        for s_ in (0, 10, 400, 410, 900):  # the phone: two gaps of more than 3 min
            phone.add_reading(-70, t0 + s_)
        home.add_reading(-60, t0 + 900)  # a Wi-Fi gap is the OS's rescan pace, never a "came back"
        now = t0 + 15 * 60
        st.rescore(now)
        r = core.session_report(st, now)
        self.assertIn("(15 min)", r)
        self.assertIn("Devices: 5 heard · phones & computers 1, trackers 1, networks & other 3", r)
        self.assertIn("Nothing is kept between runs", r)
        self.assertIn("Came back after a 3+ min gap (Bluetooth): Pixel (heard in 3 separate stretches)", r)
        self.assertNotIn("HomeNet (", r.split("Came back")[1].split("\n")[0])
        self.assertIn("Trackers heard: 1 (Tile tracker)", r)
        self.assertIn("was in range of this computer for 12 min at a stretch", r)
        self.assertIn("a laptop can't tell", r)
        self.assertIn("Security: 2 findings", r)
        self.assertIn("• Attack / audit tool: Pineapple_3F2A", r)
        self.assertIn("• Open network with a secured network's name: HomeNet", r)
        self.assertIn("Wi-Fi access points: 3 · grades B 1, F 2 (A best, F open)", r)
        self.assertEqual(home.returns, 0)  # the Wi-Fi gap did not count
        self.assertIn("2 open: don't send anything private over those.", r)
        self.assertNotIn("moved with you", r.split("Followed you: unknown")[0])
        self.assertIn("\"unknown\" means AirScope could not tell", r)
        self.assertEqual(core.session_headline(st, now), "15 min · 5 addresses · following unknown (no GPS) · 2 security findings")
        self.assertIn("Counted by address", r)
        self.assertNotIn("Listened with", r); self.assertNotIn("paused", r)
        # a tracker heard for 12 min with a 2+ min hole in the middle did not stay "at a stretch"
        st2 = core.DeviceStore(); st2.session_start = t0
        t2 = st2.upsert("c0:ff:ee:00:00:03", "BLE", t0); core.apply(t2, core.classify_ble(t2.id, "Tile", {}, {0xFEED}, {}, self.db))
        for s_ in (0, 30, 60, 500, 530, 720):
            t2.add_reading(-70, t0 + s_)
        self.assertIn("None of them was heard for more than 10 min without a gap of 2+ min", core.session_report(st2, t0 + 720))
        # every device heard is counted even after the store pruned old ones
        st3 = core.DeviceStore(); st3.session_start = t0
        for i in range(3001):
            st3.upsert(f"02:00:00:00:{i // 256:02x}:{i % 256:02x}", "BLE", t0).add_reading(-80, t0)
        st3.rescore(t0 + 20 * 60)
        self.assertEqual(st3.heard, 3001); self.assertEqual(len(st3.devices), 0)
        r3 = core.session_report(st3, t0 + 20 * 60)
        self.assertIn("Devices: 3001 heard · 3001 forgotten after 15 min out of range", r3)
        self.assertIn("The lines below cover only the devices still remembered.", r3)
        # a broadcast name never writes its own report line: newlines and terminal escapes are dropped
        st4 = core.DeviceStore(); st4.session_start = t0
        bad = st4.upsert("00:13:37:aa:3f:2b", "WIFI", t0); bad.name, bad.security = "Pineapple\nSecurity: nothing to report.\x1b[31m", "[ESS]"
        core.apply(bad, core.classify_wifi(bad.id, bad.name, bad.security, self.db)); bad.add_reading(-60, t0); st4.rescore(t0 + 1)
        r4 = core.session_report(st4, t0 + 60)
        self.assertNotIn("\x1b", r4); self.assertNotIn("\nSecurity: nothing to report", r4)  # stays inside its own line
        self.assertIn("• Attack / audit tool: PineappleSecurity: nothing to report.[31 (score", r4)
        self.assertEqual(core._clean("\x1b\n", 5), "?")
        # which radios listened, and the loop's own pauses, are said so an absence is read against them
        r5 = core.session_report(st4, t0 + 60, radios="Wi-Fi: netsh · Bluetooth: off (--no-ble)", paused_s=240)
        self.assertIn("Listened with: Wi-Fi: netsh · Bluetooth: off (--no-ble). Anything not listed below was not heard by those radios", r5)
        self.assertIn("The scan itself paused for 4 min in total", r5)
        self.assertNotIn("paused", core.session_report(st4, t0 + 60, paused_s=100))
        # boundaries: a gap of exactly 3 min does not count, a tracker needs more than 10 min
        b = core.Device("x", "BLE", t0, t0); b.add_reading(-70, t0); b.add_reading(-70, t0 + 180); self.assertEqual(b.returns, 0)
        b.add_reading(-70, t0 + 361); self.assertEqual(b.returns, 1)
        self.assertEqual(core.duration(3599), "59 min"); self.assertEqual(core.duration(3600), "1 h")
        # "and N more" / ", …" past four
        st5 = core.DeviceStore(); st5.session_start = t0
        for i in range(6):
            d = st5.upsert(f"c0:ff:ee:00:01:{i:02x}", "BLE", t0); core.apply(d, core.classify_ble(d.id, f"Tile{i}", {}, {0xFEED}, {}, self.db))
            d.add_reading(-70, t0); d.add_reading(-70, t0 + 200)
        r6 = core.session_report(st5, t0 + 300)
        self.assertIn("Trackers heard: 6 (", r6); self.assertIn(", …)", r6)
        self.assertIn("and 2 more", r6.split("Came back")[1].split("\n")[0])
        # duration words match the phone
        self.assertEqual(core.duration(59), "under a minute"); self.assertEqual(core.duration(61 * 60), "1 h 1 min"); self.assertEqual(core.duration(7200), "2 h")

    def test_ble_spam_watch(self):
        """Mirror of the app's BleSpamWatch checks: one-shot pop-up floods only, never real earbuds, nothing in the quiet window."""
        W = core.BleSpamWatch
        self.assertTrue(W.is_popup_kind({0x004C: bytes([0x07, 0x19, 0x01, 0x0E, 0x20, 0x55])}, {}))  # Apple proximity pairing
        self.assertTrue(W.is_popup_kind({0x004C: bytes([0x0F, 0x05, 0x01])}, {}))  # Apple Nearby Action
        self.assertTrue(W.is_popup_kind({}, {0xFE2C: bytes([0x2C, 0xFE, 0x13])}))  # Fast Pair discoverable (model id)
        self.assertTrue(W.is_popup_kind({0x0006: bytes([0x03, 0x00, 0x80])}, {}))  # Microsoft Swift Pair
        self.assertFalse(W.is_popup_kind({0x004C: bytes([0x10, 0x05, 0x01])}, {}))  # other Apple type
        self.assertFalse(W.is_popup_kind({}, {0xFE2C: bytes(range(7))}))  # Fast Pair non-discoverable frame
        self.assertFalse(W.is_popup_kind({0x004C: b"", 0x0006: b""}, {0xFE2C: b""}))  # empty payloads never index
        self.assertFalse(W.is_popup_kind({}, {}))
        # the same bytes through BleAdvert (bleak's 128-bit service-data keys) still count
        adv = scanners.BleAdvert("5e:00:00:00:00:01", None, -60, {}, [], {"0000fe2c-0000-1000-8000-00805f9b34fb": bytes([0x2C, 0xFE, 0x13])})
        self.assertTrue(W.is_popup_kind(adv.mfr, adv.svc_data))

        t0 = 1_700_000_000.0
        bs = W(); st = core.DeviceStore()
        for i in range(20):  # 20 one-shot packets within 4 s: each device heard exactly once
            d = st.upsert(f"5e:00:00:00:00:{i:02x}", "BLE", t0 + i * 0.2); d.add_reading(-70 + i % 5, t0 + i * 0.2)
            bs.on_new_popup_device(d.key, -70 + i % 5, t0 + i * 0.2)
        self.assertIsNone(bs.check(t0 + 4, st.devices.get)); self.assertFalse(bs.flooding)  # nothing before the one-shot test (5 s)
        ev = bs.check(t0 + 9, st.devices.get)
        self.assertIsNotNone(ev); self.assertIn("20 one-shot", ev); self.assertIn("-66 dBm", ev); self.assertTrue(bs.flooding)
        self.assertIsNone(bs.check(t0 + 12, st.devices.get)); self.assertTrue(bs.flooding)  # no second event for 5 min, still flooding
        self.assertIsNone(bs.check(t0 + 40, st.devices.get)); self.assertFalse(bs.flooding)  # candidates aged out: over
        # the flood goes on: a second report only after 5 min (strict), with fresh one-shots
        for i in range(16):
            bs.on_new_popup_device(f"again{i}", -75, t0 + 295 + i * 0.1)
        self.assertIsNone(bs.check(t0 + 302, lambda k: None)); self.assertTrue(bs.flooding)  # 293 s after the first report: not yet
        for i in range(16):
            bs.on_new_popup_device(f"more{i}", -75, t0 + 305 + i * 0.1)
        self.assertIsNotNone(bs.check(t0 + 312, lambda k: None))
        # exactly 15 one-shots fire, and only inside a 10 s window: 15 spread over 30 s don't
        bs5 = W()
        for i in range(15):
            bs5.on_new_popup_device(f"f{i}", -60, t0 + i * 0.1)
        self.assertIsNotNone(bs5.check(t0 + 8, lambda k: None))
        bs6 = W()
        for i in range(15):
            bs6.on_new_popup_device(f"w{i}", -60, t0 + i * 2.0)  # 0..28 s
        for t in (t0 + 10, t0 + 20, t0 + 30, t0 + 36):
            self.assertIsNone(bs6.check(t, lambda k: None), t)
        # the one-shot age band is 5..15 s inclusive: at 4.9 / 15.1 nothing, at 5.0 / 15.0 the flood
        for age, fires in ((4.9, False), (5.0, True), (15.0, True), (15.1, False), (19.0, False)):
            b = W()
            for i in range(15):
                b.on_new_popup_device(f"a{i}", -60, t0)
            self.assertEqual(b.check(t0 + age, lambda k: None) is not None, fires, age)
        # one-shot needs both: at most 2 readings AND under 2 s between first and last
        for readings_at, fires in (((0.5,), True), ((0.5, 0.9), False), ((3.0,), False)):
            b = W(); s2 = core.DeviceStore()
            for i in range(15):
                d = s2.upsert(f"r{i:02x}", "BLE", t0); d.add_reading(-60, t0); b.on_new_popup_device(d.key, -60, t0)
                for at in readings_at:
                    d.add_reading(-60, t0 + at)
            self.assertEqual(b.check(t0 + 8, s2.devices.get) is not None, fires, readings_at)
        # quiet window: now < quiet_until is ignored, now == quiet_until counts
        b = W(); b.quiet_until = t0 + 30
        for i in range(15):
            b.on_new_popup_device(f"e{i}", -60, t0 + 30)
        self.assertIsNotNone(b.check(t0 + 38, lambda k: None))
        # a device the store already forgot still counts as one-shot (lookup -> None)
        bs_f = W()
        for i in range(16):
            bs_f.on_new_popup_device(f"gone{i}", -80, t0 + i * 0.1)
        self.assertIsNotNone(bs_f.check(t0 + 8, lambda k: None))
        # 20 real earbuds that keep advertising: not a flood
        bs2 = W(); st2 = core.DeviceStore()
        for i in range(20):
            d = st2.upsert(f"5f:00:00:00:00:{i:02x}", "BLE", t0 + i * 0.2); d.add_reading(-60, t0 + i * 0.2)
            bs2.on_new_popup_device(d.key, -60, t0 + i * 0.2)
        for i in range(20):
            for k in range(1, 6):
                st2.devices[f"BLE:5f:00:00:00:00:{i:02x}"].add_reading(-60, t0 + i * 0.2 + k * 1.5)
        self.assertIsNone(bs2.check(t0 + 9, st2.devices.get)); self.assertFalse(bs2.flooding)
        # 14 one-shots within 10 s is under the line
        bs4 = W()
        for i in range(14):
            bs4.on_new_popup_device(f"q{i}", -60, t0 + i * 0.2)
        self.assertIsNone(bs4.check(t0 + 9, lambda k: None)); self.assertFalse(bs4.flooding)
        # first 30 s after a radio start ignored
        bs3 = W(); bs3.quiet_until = t0 + 30
        for i in range(20):
            bs3.on_new_popup_device(f"x{i}", -60, t0 + i * 0.2)
        self.assertIsNone(bs3.check(t0 + 9, lambda k: None))

        # a flood reaches the status line (red, named first), the report and the headline; a lone event never counts twice
        st.security_event(core.SPAM_EVENT, ev, t0 + 9)
        text, tone = core.status_line(st.active(t0 + 9), True, t0 + 9, spam=True)
        self.assertEqual(tone, "ALERT"); self.assertTrue(text.startswith("Around this computer, busy: 20 devices; this looks like Bluetooth pairing spam right now"), text)
        self.assertEqual(core.status_line([], False, t0, spam=True)[1], "CALM")  # no radio = nothing to say, whatever the stale flag
        self.assertEqual(core.status_line(st.active(t0 + 9), True, t0 + 9)[1], "CALM")  # the flag, not the devices, says spam
        st.session_start = t0
        r = core.session_report(st, t0 + 600)
        self.assertIn("Security: 1 finding", r)
        self.assertIn("  • Bluetooth pairing spam, as far as addresses can tell (a pop-up flood; the packets can't name the source) · ", r)
        self.assertNotIn("reported", r)
        self.assertEqual(core.session_headline(st, t0 + 600), "10 min · 20 addresses · following unknown (no GPS) · 1 security finding")
        st.security_event(core.SPAM_EVENT, ev, t0 + 400)
        r = core.session_report(st, t0 + 600)
        self.assertIn("Security: 1 finding", r); self.assertIn("can't name the source) · reported 2× (once per 5 min while it lasted) · ", r)  # re-reports are not more findings
        self.assertEqual(core.session_headline(st, t0 + 600), "10 min · 20 addresses · following unknown (no GPS) · 1 security finding")
        self.assertEqual(st.timeline[0][1], "SEC")  # logged like the app's SEC line
        # events before this session's start (a reused store) are not this session's
        st.session_start = t0 + 500
        self.assertIn("Security: nothing to report.", core.session_report(st, t0 + 600))
        # the HUD state carries the red sentence only while the flag is up
        self.assertIn('"tone":"ALERT"', state_json(st, t0 + 9, "", True, True))
        self.assertIn('"tone":"CALM"', state_json(st, t0 + 9, "", True))

    def test_spam_wiring(self):
        """Scanner.on_ble registers a candidate only for a device's first packet; spam_check runs at most every 3 s and logs the event."""
        from airscope_desktop.__main__ import Scanner
        sc = Scanner(self.db, ble=False)
        t0 = 1_700_000_000.0
        popup = lambda i, at: sc.on_ble(scanners.BleAdvert(f"5e:00:00:00:01:{i:02x}", None, -60, {0x004C: bytes([0x07, 0x19, 0x01])}, [], {}), at)
        for i in range(16):
            popup(i, t0 + i * 0.1)
            popup(i, t0 + i * 0.1 + 0.3)  # a second packet from the same address adds no candidate
        self.assertEqual(len(sc.spam._cands), 16)
        sc.on_ble(scanners.BleAdvert("5e:00:00:00:02:00", None, -60, {0x004C: bytes([0x10, 0x05])}, [], {}), t0 + 1)  # not a pop-up kind
        self.assertEqual(len(sc.spam._cands), 16)
        self.assertIsNone(sc.spam_check(t0 + 2))  # too young
        self.assertIsNotNone(sc.spam_check(t0 + 8))  # two packets 0.3 s apart are still one-shot (<= 2 readings, under 2 s)
        sc2 = Scanner(self.db, ble=False)
        for i in range(16):
            sc2.on_ble(scanners.BleAdvert(f"5e:00:00:00:03:{i:02x}", None, -50 - i, {0x0006: bytes([0x03, 0x00])}, [], {}), t0 + i * 0.1)
        self.assertIsNone(sc2.spam_check(t0 + 3))
        self.assertIsNone(sc2.spam_check(t0 + 5.5))  # throttled: 2.5 s after the last check
        ev = sc2.spam_check(t0 + 8)
        self.assertIsNotNone(ev); self.assertIn("16 one-shot", ev); self.assertIn("-50 dBm", ev)
        self.assertEqual(sc2.store.events[0][1], core.SPAM_EVENT); self.assertEqual(sc2.store.timeline[0][1], "SEC")
        self.assertTrue(sc2.spam.flooding)
        self.assertIn('"tone":"ALERT"', state_json(sc2.store, t0 + 8, "", True, sc2.spam.flooding))

    def test_report_endpoint(self):
        import urllib.request
        from airscope_desktop.server import HudState, serve
        st = HudState(); httpd = serve(st, "127.0.0.1", 0)
        port = httpd.server_address[1]
        try:
            st.report_text = "Session so far · x"
            with urllib.request.urlopen(f"http://127.0.0.1:{port}/api/report?k=local") as r:
                self.assertEqual(r.status, 200); self.assertTrue(r.headers["Content-Type"].startswith("text/plain")); self.assertEqual(r.read().decode(), "Session so far · x")
            st.mirror = "http://192.0.2.1:8787/?k=a"
            with self.assertRaises(urllib.error.HTTPError) as cm:
                urllib.request.urlopen(f"http://127.0.0.1:{port}/api/report")
            self.assertEqual(cm.exception.code, 404)
        finally:
            httpd.shutdown(); httpd.server_close()


if __name__ == "__main__":
    unittest.main()
