"""
Real signal strength on Windows, read from the list Windows already keeps (Native Wifi API, `wlanapi.dll`).

`netsh wlan show networks mode=bssid` prints signal as a percentage, which the desktop beta turns into dBm with a
rule of thumb. The same cached scan results are available through `WlanGetNetworkBssList`, where every BSS entry
carries the driver's RSSI in dBm and the channel centre frequency. This module reads that list and nothing else:
`WlanGetNetworkBssList` returns what the OS has already heard, it does not start a scan (`WlanScan` would, and is
never called). No admin rights, no third-party package: ctypes from the standard library.

Layout: the structures are defined with ctypes so the parser (`parse_bss_list`) can be unit-tested on any OS from a
byte buffer; only `read_bss_readings` touches the DLL, and it returns None whenever anything is off (not Windows,
DLL missing, an error code, a layout size that is not the documented one), so the caller keeps the estimate.
"""
from __future__ import annotations

import ctypes
import sys
from dataclasses import dataclass
from typing import Dict, Optional

# Documented sizes (wlanapi.h, same on x86 and x64 under MSVC); if the ctypes layout here differs, nothing is trusted.
MAX_LIST_BYTES = 16 * 1024 * 1024
BSS_ENTRY_SIZE = 360
INTERFACE_INFO_SIZE = 532
DOT11_BSS_TYPE_ANY = 3
WLAN_API_VERSION = 2


class GUID(ctypes.Structure):
    _fields_ = [("Data1", ctypes.c_uint32), ("Data2", ctypes.c_uint16), ("Data3", ctypes.c_uint16), ("Data4", ctypes.c_ubyte * 8)]


class DOT11_SSID(ctypes.Structure):
    _fields_ = [("uSSIDLength", ctypes.c_uint32), ("ucSSID", ctypes.c_ubyte * 32)]


class WLAN_RATE_SET(ctypes.Structure):
    _fields_ = [("uRateSetLength", ctypes.c_uint32), ("usRateSet", ctypes.c_uint16 * 126)]


class WLAN_BSS_ENTRY(ctypes.Structure):
    _fields_ = [
        ("dot11Ssid", DOT11_SSID),
        ("uPhyId", ctypes.c_uint32),
        ("dot11Bssid", ctypes.c_ubyte * 6),
        ("dot11BssType", ctypes.c_int32),
        ("dot11BssPhyType", ctypes.c_int32),
        ("lRssi", ctypes.c_int32),
        ("uLinkQuality", ctypes.c_uint32),
        ("bInRegDomain", ctypes.c_ubyte),
        ("usBeaconPeriod", ctypes.c_uint16),
        ("ullTimestamp", ctypes.c_uint64),
        ("ullHostTimestamp", ctypes.c_uint64),
        ("usCapabilityInformation", ctypes.c_uint16),
        ("ulChCenterFrequency", ctypes.c_uint32),
        ("wlanRateSet", WLAN_RATE_SET),
        ("ulIeOffset", ctypes.c_uint32),
        ("ulIeSize", ctypes.c_uint32),
    ]


class WLAN_BSS_LIST_HEADER(ctypes.Structure):
    _fields_ = [("dwTotalSize", ctypes.c_uint32), ("dwNumberOfItems", ctypes.c_uint32)]


class WLAN_INTERFACE_INFO(ctypes.Structure):
    # WCHAR[256] as 16-bit units (c_wchar is 4 bytes on Linux, which would shift isState); the text is not used.
    _fields_ = [("InterfaceGuid", GUID), ("strInterfaceDescription", ctypes.c_uint16 * 256), ("isState", ctypes.c_int32)]


class WLAN_INTERFACE_INFO_LIST_HEADER(ctypes.Structure):
    _fields_ = [("dwNumberOfItems", ctypes.c_uint32), ("dwIndex", ctypes.c_uint32)]


@dataclass
class BssReading:
    bssid: str   # lower-case aa:bb:cc:dd:ee:ff
    rssi: int    # dBm as the driver reported it
    freq: int    # MHz (0 when the entry carried none)
    ssid: str    # the entry's own SSID bytes, for sanity checks only


def layout_ok() -> bool:
    """True when ctypes lays the structures out exactly as the Windows ABI does (the sizes the DLL will fill)."""
    return ctypes.sizeof(WLAN_BSS_ENTRY) == BSS_ENTRY_SIZE and ctypes.sizeof(WLAN_INTERFACE_INFO) == INTERFACE_INFO_SIZE


def parse_bss_list(buf: bytes) -> Dict[str, BssReading]:
    """A WLAN_BSS_LIST as bytes -> readings by BSSID. Entries with an impossible RSSI are skipped (the caller keeps
    its estimate for those); the list is trusted only as far as its own counts and sizes agree with the buffer."""
    out: Dict[str, BssReading] = {}
    hdr = ctypes.sizeof(WLAN_BSS_LIST_HEADER)
    if not layout_ok() or len(buf) < hdr:
        return out
    head = WLAN_BSS_LIST_HEADER.from_buffer_copy(buf[:hdr])
    n = head.dwNumberOfItems
    if n > 4096 or head.dwTotalSize > len(buf) or hdr + n * BSS_ENTRY_SIZE > head.dwTotalSize:
        return out
    for i in range(n):
        start = hdr + i * BSS_ENTRY_SIZE
        if start + BSS_ENTRY_SIZE > len(buf):
            break
        e = WLAN_BSS_ENTRY.from_buffer_copy(buf[start:start + BSS_ENTRY_SIZE])
        rssi = int(e.lRssi)
        if not -120 <= rssi <= 0:
            continue
        bssid = ":".join(f"{b:02x}" for b in e.dot11Bssid)
        if bssid == "00:00:00:00:00:00":
            continue
        n_ssid = min(int(e.dot11Ssid.uSSIDLength), 32)
        ssid = bytes(e.dot11Ssid.ucSSID[:n_ssid]).decode("utf-8", errors="replace")
        freq = int(e.ulChCenterFrequency) // 1000
        if not 2000 <= freq <= 7200:
            freq = 0
        out[bssid] = BssReading(bssid, rssi, freq, ssid)
    return out


def read_bss_lists_raw() -> Optional[list]:
    """Windows only: one bytes copy of the WLAN_BSS_LIST per wireless interface, or None when it cannot be read
    (not Windows, no DLL, an error opening or enumerating, or every interface refusing the list, e.g. access denied
    while location access is off). An empty list means the interfaces answered and had nothing."""
    if not sys.platform.startswith("win") or not layout_ok():
        return None
    try:
        dll = ctypes.WinDLL("wlanapi.dll")  # type: ignore[attr-defined]
    except Exception:
        return None
    P = ctypes.c_void_p
    dll.WlanOpenHandle.argtypes = [ctypes.c_uint32, P, ctypes.POINTER(ctypes.c_uint32), ctypes.POINTER(P)]
    dll.WlanEnumInterfaces.argtypes = [P, P, ctypes.POINTER(P)]
    dll.WlanGetNetworkBssList.argtypes = [P, ctypes.POINTER(GUID), P, ctypes.c_int32, ctypes.c_int32, P, ctypes.POINTER(P)]
    dll.WlanFreeMemory.argtypes = [P]
    dll.WlanFreeMemory.restype = None
    dll.WlanCloseHandle.argtypes = [P, P]
    for fn in (dll.WlanOpenHandle, dll.WlanEnumInterfaces, dll.WlanGetNetworkBssList, dll.WlanCloseHandle):
        fn.restype = ctypes.c_uint32
    handle = ctypes.c_void_p()
    negotiated = ctypes.c_uint32()
    if dll.WlanOpenHandle(WLAN_API_VERSION, None, ctypes.byref(negotiated), ctypes.byref(handle)) != 0:
        return None
    lists: list = []
    refused = 0
    try:
        p_ifaces = ctypes.c_void_p()
        if dll.WlanEnumInterfaces(handle, None, ctypes.byref(p_ifaces)) != 0 or not p_ifaces.value:
            return None
        try:
            ihdr = WLAN_INTERFACE_INFO_LIST_HEADER.from_address(p_ifaces.value)
            count = min(int(ihdr.dwNumberOfItems), 16)
            base = p_ifaces.value + ctypes.sizeof(WLAN_INTERFACE_INFO_LIST_HEADER)
            for i in range(count):
                info = WLAN_INTERFACE_INFO.from_address(base + i * INTERFACE_INFO_SIZE)
                guid = GUID.from_buffer_copy(bytes(info.InterfaceGuid))
                p_list = ctypes.c_void_p()
                rc = dll.WlanGetNetworkBssList(handle, ctypes.byref(guid), None, DOT11_BSS_TYPE_ANY, 0, None, ctypes.byref(p_list))
                if rc != 0 or not p_list.value:
                    refused += 1
                    continue
                try:
                    lhdr = WLAN_BSS_LIST_HEADER.from_address(p_list.value)
                    total = int(lhdr.dwTotalSize)
                    if 0 < total <= MAX_LIST_BYTES:
                        lists.append(ctypes.string_at(p_list.value, total))
                finally:
                    dll.WlanFreeMemory(p_list)
        finally:
            dll.WlanFreeMemory(p_ifaces)
    except Exception:
        return None
    finally:
        dll.WlanCloseHandle(handle, None)
    if not lists and refused:
        return None
    return lists


def read_bss_readings() -> Optional[Dict[str, BssReading]]:
    """Readings by BSSID across all wireless interfaces, or None when WlanAPI could not be read at all."""
    raw = read_bss_lists_raw()
    if raw is None:
        return None
    out: Dict[str, BssReading] = {}
    for buf in raw:
        for bssid, r in parse_bss_list(buf).items():
            prev = out.get(bssid)
            if prev is None or r.rssi > prev.rssi:   # two adapters hearing the same AP: keep the stronger reading
                out[bssid] = r
    return out
