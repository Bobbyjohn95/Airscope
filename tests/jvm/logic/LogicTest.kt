package airscope.tests.logic

import com.k.airscope.*

var failures = 0
fun check(name: String, cond: Boolean, info: Any? = null) {
    println((if (cond) "PASS " else "FAIL ") + name + (if (!cond && info != null) "  -> $info" else ""))
    if (!cond) failures++
}

fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

/** Build raw advertising data from (type, payload) structures. */
fun ad(vararg parts: Pair<Int, ByteArray>): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    for ((t, p) in parts) { out.write(p.size + 1); out.write(t); out.write(p) }
    out.write(ByteArray(4)) // zero padding like real scan records
    return out.toByteArray()
}

fun mfr(company: Int, vararg data: Int) = 0xFF to (bytes(company and 0xFF, company shr 8) + bytes(*data))
fun svcData(uuid: Int, vararg data: Int) = 0x16 to (bytes(uuid and 0xFF, uuid shr 8) + bytes(*data))
fun uuids(vararg u: Int) = 0x03 to u.flatMap { listOf(it and 0xFF, it shr 8) }.let { l -> ByteArray(l.size) { l[it].toByte() } }
fun name(s: String) = 0x09 to s.toByteArray()

fun main() {
    val t0 = 1_700_000_000_000L
    val db = VendorDb()
    db.loadOui(sequenceOf("00a0d5\tSierra Wireless", "003044\tCradlepoint, Inc", "70b3d5\tIEEE Registration Authority", "28cdc1\tRaspberry Pi Trading Ltd", "ac233f\tShenzhen Minew Technologies Co., Ltd."))

    // ---- AdvParser
    val raw = ad(0x01 to bytes(0x06), name("Galaxy Buds2"), 0x0A to bytes(0xF4), uuids(0x180F, 0xFE2C), mfr(0x0075, 1, 2, 3))
    val a = AdvParser.parse(raw)
    check("adv name", a.name == "Galaxy Buds2", a.name)
    check("adv tx power -12", a.txPower == -12, a.txPower)
    check("adv uuids", a.uuid16 == setOf(0x180F, 0xFE2C), a.uuid16)
    check("adv mfr samsung", a.mfr.keys == setOf(0x0075))
    check("adv truncated safe", AdvParser.parse(bytes(0x05, 0x09, 0x41)).name == null)
    val u128 = AdvParser.uuid128(bytes(0xfb, 0x34, 0x9b, 0x5f, 0x80, 0x00, 0x00, 0x80, 0x00, 0x10, 0x00, 0x00, 0x00, 0x31, 0x00, 0x00), 0)
    check("uuid128 base -> 0x3100", AdvParser.short16(u128) == 0x3100, u128)

    // ---- Classifier: BLE
    val buds = Classifier.classifyBle("12:34:56:78:9a:bc", true, a, db)
    check("Galaxy Buds -> wearable", buds.category == Category.WEARABLE, "${buds.category} ${buds.label}")
    check("Galaxy Buds ref from tx power", buds.ref == -53, buds.ref)

    val airpods = Classifier.classifyBle("4a:11:22:33:44:55", true, AdvParser.parse(ad(mfr(0x004C, 0x07, 0x19, 0x01, 0x14, 0x20, 0x55))), db)
    check("AirPods Pro 2 label", airpods.label == "Apple AirPods Pro 2" && airpods.category == Category.WEARABLE, airpods.label)

    val tagData = IntArray(27).also { it[0] = 0x12; it[1] = 0x19 }
    val airtag = Classifier.classifyBle("f1:22:33:44:55:66", true, AdvParser.parse(ad(mfr(0x004C, *tagData))), db)
    check("AirTag separated -> tracker", airtag.category == Category.TRACKER && airtag.bleType == Classifier.FINDMY_SEPARATED, airtag.label)

    val iphone = Classifier.classifyBle("5b:22:33:44:55:66", true, AdvParser.parse(ad(mfr(0x004C, 0x10, 0x05, 0x01, 0x18, 0x00, 0x00, 0x00))), db)
    check("iPhone Nearby Info -> phone", iphone.category == Category.PHONE, iphone.label)

    val axon = Classifier.classifyBle("00:25:df:12:34:56", false, AdvParser.parse(ad(name("AXON_CAMERA"))), db)
    check("Axon OUI -> POLICE", axon.category == Category.POLICE && axon.label == "Axon police equipment", "${axon.category} ${axon.label}")

    val penguin = Classifier.classifyBle("c8:11:22:33:44:55", false, AdvParser.parse(ad(name("Penguin-1234567890"))), db)
    check("Penguin battery -> POLICE/Flock", penguin.category == Category.POLICE && penguin.label == "Flock Safety device", penguin.label)
    val pingu = Classifier.classifyBle("c8:11:22:33:44:56", false, AdvParser.parse(ad(name("Penguins Fan"))), db)
    check("BLE 'Penguins Fan' is not Flock", pingu.category != Category.POLICE, pingu.label)
    val flockhart = Classifier.classifyBle("c8:11:22:33:44:57", false, AdvParser.parse(ad(name("Flockhart"))), db)
    check("BLE 'Flockhart' is not Flock", flockhart.category != Category.POLICE, flockhart.label)

    val flockCo = Classifier.classifyBle("d2:11:22:33:44:55", true, AdvParser.parse(ad(mfr(0x09C8, 1, 2))), db)
    check("Flock company 0x09C8 -> POLICE", flockCo.category == Category.POLICE)

    val raven = Classifier.classifyBle("d4:11:d6:00:00:01", false, AdvParser.parse(ad(uuids(0x3100, 0x3200))), db)
    check("Raven UUIDs + SoundThinking OUI -> POLICE", raven.category == Category.POLICE && raven.findings.sumOf { it.points } >= 100, raven.findings)

    val weakMfr = Classifier.classifyBle("f4:6a:dd:00:00:01", false, AdvParser.parse(ad(name("Speaker"))), db)
    check("Liteon OUI alone is NOT police", weakMfr.category != Category.POLICE, weakMfr.label)

    val ridMsg = IntArray(25).also { it[0] = 0x00; it[1] = 0x12; "1581F5BKD225400ABCDE".forEachIndexed { i, ch -> it[2 + i] = ch.code } }
    val drone = Classifier.classifyBle("e2:11:22:33:44:55", true, AdvParser.parse(ad(svcData(0xFFFA, 0x0D, 0x01, *ridMsg))), db)
    check("Remote ID -> DRONE with DJI serial", drone.category == Category.DRONE && drone.facts["Drone serial"] == "1581F5BKD225400ABCDE" && drone.vendor == "DJI", "${drone.category} ${drone.facts}")

    val loc = IntArray(25)
    loc[0] = 0x10
    fun putLe32(arr: IntArray, o: Int, v: Int) { for (k in 0..3) arr[o + k] = (v shr (8 * k)) and 0xFF }
    putLe32(loc, 5, 339_234_567); putLe32(loc, 9, -847_012_345)
    val rid = RemoteId.parseBle(bytes(0x0D, 0x02, *loc))
    check("Remote ID location decode", rid?.lat?.let { kotlin.math.abs(it - 33.9234567) < 1e-6 } == true && rid.lon?.let { kotlin.math.abs(it + 84.7012345) < 1e-6 } == true, "${rid?.lat} ${rid?.lon}")
    run {
        val unk = loc.copyOf(); unk[15] = 0xFF; unk[16] = 0xFF; unk[3] = 255
        val u = RemoteId.parseBle(bytes(0x0D, 0x02, *unk))
        check("Remote ID: altitude 0xFFFF and speed 255 are 'unknown', not 31767 m and 63.75 m/s", u != null && u.altM == null && u.speedMs == null, "${u?.altM} ${u?.speedMs}")
        val known = loc.copyOf(); known[15] = 0xD0; known[16] = 0x07; known[3] = 40 // 2000*0.5-1000 = 0 m; 40*0.25 = 10 m/s
        val k = RemoteId.parseBle(bytes(0x0D, 0x02, *known))
        check("Remote ID: a real altitude and speed still decode", k?.altM == 0.0 && k.speedMs == 10.0, "${k?.altM} ${k?.speedMs}")
    }

    val tesla = Classifier.classifyBle("c1:22:33:44:55:66", true, AdvParser.parse(ad(name("S1a87a5a75f3df858C"))), db)
    check("Tesla BLE key name -> VEHICLE", tesla.category == Category.VEHICLE, tesla.label)

    val hr = Classifier.classifyBle("c2:22:33:44:55:66", true, AdvParser.parse(ad(uuids(0x180D))), db)
    check("Heart-rate service -> wearable", hr.category == Category.WEARABLE, hr.label)

    val tile = Classifier.classifyBle("c3:22:33:44:55:66", true, AdvParser.parse(ad(svcData(0xFEED, 1, 2))), db)
    check("Tile -> tracker", tile.category == Category.TRACKER && tile.bleType == Classifier.TILE)

    // Meshtastic LoRa mesh node (meshtastic/firmware): service UUID 6ba1b218-15a8-461f-9fa8-5dcae273eafd in the advert,
    // "Meshtastic_xxxx" (or "<shortname>_xxxx") in the scan response. Wire order is little-endian, so the bytes are reversed.
    fun uuid128(u: String) = 0x07 to u.replace("-", "").chunked(2).map { it.toInt(16) }.reversed().let { l -> ByteArray(16) { l[it].toByte() } }
    val meshSvc = Classifier.classifyBle("c6:22:33:44:55:66", false, AdvParser.parse(ad(uuid128(Patterns.MESHTASTIC_UUID), name("Meshtastic_ab3c"))), db)
    check("Meshtastic service + default name -> mesh radio under Networks", meshSvc.category == Category.NETWORK && meshSvc.label == Classifier.MESH_RADIO &&
        meshSvc.bleType == Classifier.MESH_RADIO && meshSvc.facts["Mesh radio"]?.startsWith("Meshtastic service advertised") == true && meshSvc.prio == 85, "${meshSvc.label} ${meshSvc.facts["Mesh radio"]}")
    val meshNamed = Classifier.classifyBle("c6:22:33:44:55:67", false, AdvParser.parse(ad(uuid128(Patterns.MESHTASTIC_UUID), name("KCar_ab3c"))), db)
    check("Meshtastic service with an owner's short name is still a mesh radio", meshNamed.label == Classifier.MESH_RADIO && meshNamed.prio == 85, meshNamed.label)
    val meshNameOnly = Classifier.classifyBle("c6:22:33:44:55:68", false, AdvParser.parse(ad(name("Meshtastic_1F2E"))), db)
    check("Default Meshtastic name alone -> mesh radio, weaker and said so", meshNameOnly.label == Classifier.MESH_RADIO && meshNameOnly.bleType == Classifier.MESH_RADIO &&
        meshNameOnly.prio == 70 && meshNameOnly.facts["Mesh radio"]?.startsWith("Named in Meshtastic's default form") == true, "${meshNameOnly.label} ${meshNameOnly.facts["Mesh radio"]}")
    val shortOnly = Classifier.classifyBle("c6:22:33:44:55:69", false, AdvParser.parse(ad(name("Bob_ab3c"))), db)
    check("'<name>_xxxx' alone is not a mesh radio (could be anything)", shortOnly.label != Classifier.MESH_RADIO && shortOnly.bleType != Classifier.MESH_RADIO, shortOnly.label)
    val meshLike = Classifier.classifyBle("c6:22:33:44:55:6a", false, AdvParser.parse(ad(name("Meshtastic_ab3cd"))), db)
    check("Five hex digits is not the default form", meshLike.label != Classifier.MESH_RADIO, meshLike.label)
    val otherSvc = Classifier.classifyBle("c6:22:33:44:55:6b", false, AdvParser.parse(ad(uuid128("6ba1b218-15a8-461f-9fa8-5dcae273eafe"))), db)
    check("A different custom service is not a mesh radio", otherSvc.label != Classifier.MESH_RADIO, otherSvc.label)
    check("A mesh radio is not a tracker", Classifier.MESH_RADIO !in Classifier.TRACKERS)
    val dultMesh = Classifier.classifyBle("c6:22:33:44:55:6c", true, AdvParser.parse(ad(uuids(0xFCB2), uuid128(Patterns.MESHTASTIC_UUID), name("Meshtastic_ab3c"))), db)
    check("A tracker named Meshtastic_xxxx (even with the service) stays a tracker", dultMesh.category == Category.TRACKER && dultMesh.bleType == Classifier.DULT, "${dultMesh.label} ${dultMesh.bleType}")
    val tileMesh = Classifier.classifyBle("c6:22:33:44:55:6d", true, AdvParser.parse(ad(svcData(0xFEED, 1, 2), name("Meshtastic_ab3c"))), db)
    check("Tile named Meshtastic_xxxx stays a Tile", tileMesh.bleType == Classifier.TILE, tileMesh.bleType)

    val ib = IntArray(23).also { it[0] = 0x02; it[1] = 0x15; it[22] = 0xC5 } // measured power -59
    val ibeacon = Classifier.classifyBle("c4:22:33:44:55:66", true, AdvParser.parse(ad(mfr(0x004C, *ib))), db)
    check("iBeacon measured power -> ref -59", ibeacon.ref == -59 && ibeacon.label == "iBeacon", "${ibeacon.ref} ${ibeacon.label}")

    val appearance = Classifier.classifyBle("c5:22:33:44:55:66", true, AdvParser.parse(ad(0x19 to bytes(0xC1, 0x00))), db)
    check("Appearance 0x00C1 -> watch", appearance.category == Category.WEARABLE && appearance.label.contains("Watch"), appearance.label)

    // ---- Classifier: Wi-Fi
    fun wifi(bssid: String, ssid: String, caps: String = "[WPA2-PSK-CCMP][RSN-PSK-CCMP][ESS]", ie: WifiIeInfo? = null) =
        Classifier.classifyWifi(bssid, ssid, 2437, caps, ie, 4, 20, false, db)

    check("Flock-XXXXXX SSID -> POLICE", wifi("02:aa:bb:cc:dd:ee", "Flock-1A2B3C").category == Category.POLICE)
    check("Flock Camera net. -> POLICE", wifi("06:aa:bb:cc:dd:ee", "Flock Camera net.").category == Category.POLICE)
    check("Flock OUI BSSID -> POLICE", wifi("b4:1e:52:01:02:03", "x").category == Category.POLICE)
    check("Flock exact default MAC 70 pts", wifi("00:03:7f:50:00:01", "").findings.any { it.points == 70 })
    // Name words must be whole words: neighbours' networks are not cameras or cars
    for (n in listOf("Penguin_5G", "Club Penguin", "Flockhart Family")) {
        val h = wifi("02:aa:bb:cc:dd:01", n)
        check("\"$n\" is not a Flock camera", h.category != Category.POLICE && h.findings.none { it.points >= 50 }, "${h.category} ${h.findings}")
    }
    check("FlockSafety word still -> POLICE", wifi("02:aa:bb:cc:dd:02", "FlockSafety-Cam").category == Category.POLICE)
    check("Flock word still -> POLICE", wifi("02:aa:bb:cc:dd:02", "Flock Cam 2").category == Category.POLICE)
    check("Penguin-<serial> SSID still -> POLICE", wifi("02:aa:bb:cc:dd:02", "Penguin-1234567890").category == Category.POLICE)
    for (n in listOf("Stanford_Guest", "Oxford Apartments", "Clifford", "Rhonda's WiFi", "Campbell Family", "Camden 2.4", "Cambridge Inn", "Charlotte", "Carlos", "Ernest Home", "Wizards Den", "Camry", "Camaro Club", "Huerta", "Despy", "Kasandra", "Lincolnshire")) {
        val h = wifi("02:aa:bb:cc:dd:03", n)
        check("\"$n\" is not a car or camera", h.category != Category.VEHICLE && h.category != Category.CAMERA_IOT && h.findings.none { "Camera/IoT-style" in it.text }, "${h.category} ${h.label} ${h.findings}")
    }
    for (n in listOf("Ford SYNC", "Ford_SYNC", "FordPass", "FordWiFi-1234", "MyFord Touch", "Honda HFT", "MyHonda", "2019Honda", "LincolnWiFi", "Lincoln-MKZ", "Lincoln_Navigator", "MyLincoln", "OBDII", "WiFi_OBDII", "VeepeakOBD", "Veepeak-OBD2")) check("\"$n\" still -> VEHICLE", wifi("02:aa:bb:cc:dd:04", n).category == Category.VEHICLE, n)
    for (n in listOf("Wyze Cam v3", "WyzeCam", "IPCAM-1234", "Cam_2", "BackyardCams", "CamHi", "Dashcam", "Camera_Front", "Arlo-5G", "MyArlo", "NETGEAR_ARLO", "SpyCam", "Mini_Spy", "Nest-Hub", "Google_Nest", "GoogleNest", "WiZ_Bulb", "Hue Bridge", "Hue_Bridge", "HueBridge", "Philips_hue")) {
        val h = wifi("02:aa:bb:cc:dd:05", n)
        check("\"$n\" still camera/IoT or car", h.category == Category.CAMERA_IOT || h.category == Category.VEHICLE, "${h.category} ${h.label}")
    }
    val cp = wifi("00:30:44:aa:bb:cc", "IBR900-1b2")
    check("Cradlepoint IBR900 default name -> VEHICLE, not police", cp.category == Category.VEHICLE && cp.label.startsWith("Fleet vehicle router"), "${cp.category} ${cp.label} ${cp.findings}")
    val sierra = wifi("00:a0:d5:aa:bb:cc", "AirLink")
    check("Sierra Wireless router alone -> VEHICLE", sierra.category == Category.VEHICLE, "${sierra.category} ${sierra.label}")
    val sheriff = wifi("00:30:44:aa:bb:01", "PCSO-24")
    check("Fleet router named PCSO-24 -> Police vehicle", sheriff.category == Category.POLICE && sheriff.label == "Police vehicle", "${sheriff.category} ${sheriff.label}")
    val cobb = wifi("00:30:44:aa:bb:02", "CCPD 1234")
    check("Fleet router named CCPD 1234 -> Police vehicle", cobb.category == Category.POLICE && cobb.label == "Police vehicle", "${cobb.category} ${cobb.label}")
    val medic = wifi("00:a0:d5:aa:bb:03", "Medic 12")
    check("Medic 12 -> EMS vehicle (police/EMS mode)", medic.category == Category.POLICE && medic.label.startsWith("Ambulance"), "${medic.category} ${medic.label}")
    val engine = wifi("00:a0:d5:aa:bb:04", "Engine 5")
    check("Engine 5 -> Fire truck", engine.category == Category.POLICE && engine.label == "Fire truck", "${engine.category} ${engine.label}")
    val bus = wifi("00:a0:d5:aa:bb:05", "MARTA Bus 1234")
    check("MARTA bus router -> commercial fleet, not police", bus.category == Category.VEHICLE && bus.label.startsWith("Commercial"), "${bus.category} ${bus.label}")
    val ups = wifi("00:30:44:aa:bb:06", "UPS-Truck-55")
    check("UPS truck -> not police", ups.category != Category.POLICE, "${ups.category} ${ups.label}")
    for (home in listOf("Leo's iPhone", "Marshall-Acton", "Fire TV-1234", "Miso_net", "PAW Patrol Tablet", "Echo Dot-7F", "Lasso 5G", "Engineering Lab")) {
        val h = wifi("a4:2b:b0:11:22:33", home)
        check("Home network \"$home\" -> not police", h.category != Category.POLICE, "${h.category} ${h.label} ${h.findings}")
    }
    check("iPhone hotspot -> PHONE", wifi("6a:11:22:33:44:55", "Kevin's iPhone").label == "iPhone hotspot")
    check("myChevrolet -> VEHICLE", wifi("6a:11:22:33:44:56", "myChevrolet 5821").category == Category.VEHICLE)
    check("VIOFO -> dash cam", wifi("6a:11:22:33:44:57", "VIOFO_A129_PRO").label == "Dash cam")
    check("TELLO -> DRONE", wifi("60:60:1f:00:00:01", "TELLO-5F2A1B").category == Category.DRONE)
    check("Costello / Avatar_5G / PhantomTruck are not drones", wifi("f8:e4:3b:00:00:02", "Costello").category != Category.DRONE &&
        wifi("f8:e4:3b:00:00:03", "Avatar_5G").category != Category.DRONE && wifi("f8:e4:3b:00:00:04", "PhantomTruck").category != Category.DRONE)
    check("DJI_Avata / FPV-cam / Phantom 4 are", wifi("f8:e4:3b:00:00:05", "DJI_Avata").category == Category.DRONE &&
        wifi("f8:e4:3b:00:00:06", "FPV-cam").category == Category.DRONE && wifi("60:60:1f:00:00:07", "Phantom 4").category == Category.DRONE)
    val esp = wifi("dc:4f:22:12:34:56", "ESP_C1A2B3", "[ESS]")
    check("ESP SSID -> camera/IoT + camera finding", esp.category == Category.CAMERA_IOT && esp.findings.any { it.points == 30 }, "${esp.category} ${esp.findings}")

    // WPS information element: HP printer over Wi-Fi Direct
    fun tlv(t: Int, v: ByteArray) = bytes(t shr 8, t and 0xFF, v.size shr 8, v.size and 0xFF) + v
    val wps = bytes(0x00, 0x50, 0xF2, 0x04) + tlv(0x1021, "HP".toByteArray()) + tlv(0x1023, "OfficeJet Pro 9015".toByteArray()) +
        tlv(0x1054, bytes(0x00, 0x03, 0x00, 0x50, 0xF2, 0x04, 0x00, 0x01))
    val ieInfo = WifiIe.parse(listOf(Ie(221, wps), Ie(221, bytes(0xFA, 0x0B, 0xBC, 0x0D, 0x00))))
    check("WPS parse maker/model/category", ieInfo.wpsManufacturer == "HP" && ieInfo.wpsModel == "OfficeJet Pro 9015" && ieInfo.wpsCategory == 3, "${ieInfo.wpsManufacturer} ${ieInfo.wpsModel} ${ieInfo.wpsCategory}")
    check("Remote ID vendor IE detected", ieInfo.remoteId)
    val printer = wifi("8a:11:22:33:44:55", "DIRECT-4B-HP OfficeJet Pro 9015", ie = WifiIe.parse(listOf(Ie(221, wps))))
    check("WPS printer label", printer.category == Category.CAMERA_IOT && printer.label.contains("OfficeJet"), printer.label)

    // ---- Distance + Kalman
    val dev = Device("aa:bb:cc:dd:ee:ff", Kind.BLE, t0).apply { category = Category.PHONE }
    repeat(10) { dev.addReading(-60 + (if (it % 2 == 0) 4 else -4), t0 + it * 500L) }
    check("Kalman smooths +/-4 dB noise", kotlin.math.abs(dev.kalman.x + 60) < 2.5, dev.kalman.x)
    val est = Distance.estimate(dev, Env.INDOOR, t0 + 5000)
    check("Phone at -60 indoor ~1 m", est.meters in 0.7..1.4, est.meters)
    check("Range brackets estimate", est.lo < est.meters && est.hi > est.meters, "${est.lo} ${est.hi}")
    dev.rttMeters = 7.2; dev.rttStd = 0.6; dev.rttAt = t0 + 4000
    val rtt = Distance.estimate(dev, Env.INDOOR, t0 + 5000)
    check("RTT overrides RSSI", rtt.meters == 7.2 && rtt.source.contains("RTT"), rtt)
    val car = Distance.meters(-60.0, -70.0, Env.CAR); val open = Distance.meters(-60.0, -70.0, Env.OPEN)
    check("Car profile compensates body loss", car < open, "$car $open")
    val ap = Device("10:20:30:40:50:60", Kind.WIFI, t0).apply { frequency = 2437 }
    repeat(5) { ap.addReading(-60, t0 + it * 1000L) }
    val apEst = Distance.estimate(ap, Env.INDOOR, t0 + 5000)
    check("2.4 GHz AP at -60 ~ 10-25 m indoor", apEst.meters in 10.0..25.0, apEst.meters)

    // ---- Store, scoring, alerts
    val store = DeviceStore()
    val tag = store.upsert("f1:22:33:44:55:66", Kind.BLE, t0).apply {
        category = Category.TRACKER; bleType = Classifier.FINDMY_SEPARATED
        findings = listOf(Finding(40, Classifier.FINDMY_SEPARATED)); addReading(-62, t0)
    }
    val cop = store.upsert("00:25:df:12:34:56", Kind.BLE, t0).apply {
        category = Category.POLICE; findings = axon.findings; addReading(-75, t0)
    }
    var alerts = store.rescore(t0)
    check("Axon alerts immediately", alerts.contains(cop) && cop.level == Level.HIGH, "${cop.score} ${cop.flags}")
    check("Separated AirTag MEDIUM + alert", tag.level == Level.MEDIUM && alerts.contains(tag), tag.score)
    val t12 = t0 + 12 * 60_000L
    for (m in 1..11) { tag.addReading(-62, t0 + m * 60_000L); cop.addReading(-75, t0 + m * 60_000L) } // heard every minute
    tag.addReading(-61, t12); cop.addReading(-76, t12)
    alerts = store.rescore(t12)
    check("No duplicate alerts", alerts.isEmpty(), alerts.map { it.key })
    check("Tracker persistence -> HIGH", tag.level == Level.HIGH && tag.flags.any { "stayed with you for 12 min" in it }, tag.flags)
    store.setTrusted(tag.key, true); store.rescore(t12 + 1000)
    check("Marked as mine -> 0", tag.score == 0)

    // ---- Snapshot / export / JSON
    val views = store.active(t12 + 1000).map { Snapshot.view(it, Env.INDOOR, t12 + 1000, null, null) }
    check("Placeholder angle 0..360 and stable", views.all { it.angle in 0f..360f } && Snapshot.hashAngle("a") == Snapshot.hashAngle("a"))
    val snap = Snapshot(t12, true, "warn \"x\"", views, store.timeline.toList(), Env.INDOOR, "", "", 1, 33.92, -84.84, 5.0, null, 0)
    val js = Exporter.snapshotJson(snap)
    val back = MiniJson.parse(js) as Map<*, *>
    check("Snapshot JSON round-trips", (back["devices"] as List<*>).size == views.size && back["warning"] == "warn \"x\"")
    java.io.File("/tmp/snapshot.json").writeText(js)
    check("CSV header + rows", Exporter.devicesCsv(views).trim().lines().size == views.size + 1)

    // ---- ALPR / geo
    val overpass = """{"version":0.6,"elements":[
      {"type":"node","id":101,"lat":33.9230,"lon":-84.8410,"tags":{"man_made":"surveillance","surveillance:type":"ALPR","manufacturer":"Flock Safety","operator":"Paulding County Sheriff","direction":"270"}},
      {"type":"node","id":102,"lat":33.9400,"lon":-84.8410,"tags":{"man_made":"surveillance","surveillance:type":"gunshot_detector"}}]}"""
    val alprs = AlprLogic.parse(overpass)
    check("Overpass parse", alprs.size == 2 && alprs[0].manufacturer == "Flock Safety" && alprs[0].direction == "270", alprs)
    val me = 33.9212 to -84.8410 // ~200 m south of camera 101
    val hits = AlprLogic.hits(alprs, me.first, me.second)
    check("ALPR distance ~200 m due north", kotlin.math.abs(hits[0].dist - 200) < 5 && Geo.cardinal(hits[0].bearing) == "N", "${hits[0].dist} ${hits[0].bearing}")
    check("Alert when driving toward it", AlprLogic.shouldAlert(hits[0], 15.0, 5.0))
    check("No alert when driving away", !AlprLogic.shouldAlert(hits[0], 15.0, 180.0))
    check("No alert walking at 200 m", !AlprLogic.shouldAlert(hits[0], 1.0, 0.0))
    check("Overpass query has both types", AlprLogic.overpassQuery(33.9, -84.8).let { "ALPR" in it && "gunshot_detector" in it })
    run {
        // Diagnostics network test: the Overpass fallback must count as reachable and be named, never shown as FAILED.
        val hosts = AlprLogic.OVERPASS_HOSTS
        check("Overpass host order: main server first, kumi fallback second", hosts.size == 2 && "overpass-api.de" in hosts[0] && "kumi" in hosts[1], hosts)
        val probe = AlprLogic.probeUrl(hosts[1])
        check("probe URL is a tiny query on the interpreter path the download uses, not /api/status",
            probe.startsWith("https://overpass.kumi.systems/api/interpreter?data=") && "node%281%29" in probe && "status" !in probe, probe)
        check("probe host ignores the query string", AlprLogic.Probe(probe, 1, 1, null).host == "overpass.kumi.systems")
        val main = AlprLogic.Probe(AlprLogic.probeUrl(hosts[0]), 210, 634, null)
        val mainDown = AlprLogic.Probe(AlprLogic.probeUrl(hosts[0]), 15003, 0, "HTTP 502")
        val fb = AlprLogic.Probe(probe, 480, 640, null)
        val fbDown = AlprLogic.Probe(probe, 15001, 0, "Connection reset")
        val a = AlprLogic.probeLine(listOf(main))
        check("probe: main server OK, tiny answers read in bytes", a.first && a.second == "OK in 210 ms (634 B)", a)
        check("probe: bigger answers read in KB", AlprLogic.probeLine(listOf(AlprLogic.Probe(hosts[0], 50, 20 * 1024 + 300, null))).second == "OK in 50 ms (20 KB)")
        val b = AlprLogic.probeLine(listOf(mainDown, fb))
        check("probe: fallback OK is reachable", b.first, b)
        check("probe: fallback OK names the fallback and the main failure, no FAILED",
            b.second.startsWith("OK via fallback overpass.kumi.systems in 480 ms") && "overpass-api.de failed after 15003 ms: HTTP 502" in b.second && "FAILED" !in b.second, b)
        val c = AlprLogic.probeLine(listOf(mainDown, fbDown))
        check("probe: both down is FAILED and names both", !c.first && c.second.startsWith("FAILED: ") && "overpass-api.de" in c.second && "overpass.kumi.systems failed after 15001 ms: Connection reset" in c.second, c)
        val d = AlprLogic.probeLine(listOf(AlprLogic.Probe(UpdateCheck.LATEST_URL, 300, 2, "HTTP 403")))
        check("probe: single-server failure reads exactly as before", !d.first && d.second == "FAILED after 300 ms: HTTP 403", d)
        check("probe host strips scheme and path", AlprLogic.Probe("https://tiles.openfreemap.org/planet/latest/14/1/2.pbf", 1, 1, null).host == "tiles.openfreemap.org")
    }
    run {
        // A proxy / overloaded server can answer HTTP 200 with HTML; the parser throws on it, so the download must reject it first
        check("overpass body: JSON object is accepted", AlprLogic.notJsonReason("{\"elements\":[]}") == null)
        check("overpass body: leading whitespace is fine", AlprLogic.notJsonReason("\n  {\"elements\":[]}") == null)
        val html = AlprLogic.notJsonReason("<!DOCTYPE html>\n<html><head><title>502 Bad Gateway</title></head></html>")
        check("overpass body: HTML is rejected with a reason", html != null && html.startsWith("not JSON (starts with \"<!DOCTYPE html> <html>"), html)
        check("overpass body: empty is rejected", AlprLogic.notJsonReason("  ") == "empty answer")
        check("overpass body: the parser really throws on HTML (why the guard exists)", runCatching { AlprLogic.parse("<html>") }.isFailure)
    }
    check("angleDiff wraps", Geo.angleDiff(350.0, 10.0) == 20.0)
    check("ALPR view title", Snapshot.alprView(hits[0], t0).title == "Flock Safety ALPR (mapped)")

    // ---- Locator v2: joint position + transmit power
    val rnd = java.util.Random(7)
    val proj = LocalProj(33.9200, -84.8400)
    fun simulate(points: List<Pair<Double, Double>>, devX: Double, devY: Double, trueP0: Double, priorP0: Double, sigmaDb: Double = 3.0): LocTrack {
        val tr = LocTrack()
        var t = 0L
        for ((px, py) in points) {
            val d = kotlin.math.hypot(devX - px, devY - py).coerceAtLeast(1.0)
            repeat(3) {
                val rssi = trueP0 - 10 * 2.6 * kotlin.math.log10(d) + rnd.nextGaussian() * sigmaDb
                Locator.add(tr, proj.lat(py), proj.lon(px), rssi, t, 3.0); t += 700
            }
        }
        Locator.estimate(tr, priorP0, 8.0, Env.INDOOR, t)
        return tr
    }
    fun errOf(tr: LocTrack, x: Double, y: Double) = kotlin.math.hypot(proj.x(tr.estLon) - x, proj.y(tr.estLat) - y)
    val loop = (0 until 40).map { val a = it * Math.PI * 2 / 40; 25 * kotlin.math.cos(a) to 25 * kotlin.math.sin(a) }
    val tr1 = simulate(loop, 35.0, 22.0, -60.0, -60.0)
    fun altErrOf(tr: LocTrack, x: Double, y: Double) = tr.altLat?.let { kotlin.math.hypot(proj.x(tr.altLon!!) - x, proj.y(it) - y) } ?: 999.0
    check("Locator: walk loop -> located, or truth is one of two candidate spots (<8 m)",
        (tr1.located && errOf(tr1, 35.0, 22.0) < 8.0) || (tr1.ambiguous && minOf(errOf(tr1, 35.0, 22.0), altErrOf(tr1, 35.0, 22.0)) < 8.0),
        "located=${tr1.located} amb=${tr1.ambiguous} best=${"%.1f".format(errOf(tr1, 35.0, 22.0))} alt=${"%.1f".format(altErrOf(tr1, 35.0, 22.0))}")
    // Device inside the loop (walking around the block it's in) with known power class
    val trIn = simulate(loop, 6.0, -4.0, -60.0, -60.0)
    check("Locator: device inside your loop", (trIn.located && errOf(trIn, 6.0, -4.0) < 6.0) || (trIn.ambiguous && minOf(errOf(trIn, 6.0, -4.0), altErrOf(trIn, 6.0, -4.0)) < 6.0),
        "loc=${trIn.located} amb=${trIn.ambiguous} err=${"%.1f".format(errOf(trIn, 6.0, -4.0))}")
    // Device transmits 12 dB stronger than assumed. On a pure loop that's mathematically ambiguous
    // (a point and its mirror inside the loop give identical patterns): must NOT claim a location.
    val tr2 = simulate(loop, 35.0, 22.0, -48.0, -60.0)
    val altErr = tr2.altLat?.let { kotlin.math.hypot(proj.x(tr2.altLon!!) - 35, proj.y(it) - 22) } ?: 999.0
    check("Locator: loop + unknown power -> never confidently wrong", (tr2.ambiguous && minOf(errOf(tr2, 35.0, 22.0), altErr) < 10) ||
        (tr2.located && errOf(tr2, 35.0, 22.0) <= tr2.errM + 3) || (!tr2.located && !tr2.ambiguous), "loc=${tr2.located} amb=${tr2.ambiguous} best=${errOf(tr2, 35.0, 22.0)} alt=$altErr")
    // Realistic walk: down a street, turn the corner, walk back on the next street -> learns power and position
    val zig = (0..25).map { it * 4.0 - 50 to 0.0 } + (0..10).map { 50.0 to it * 4.0 } + (0..25).map { 50 - it * 4.0 to 40.0 }
    val tr3 = simulate(zig, 18.0, 62.0, -48.0, -60.0)
    check("Locator: realistic walk learns unknown transmit power (<10 m)", tr3.located && errOf(tr3, 18.0, 62.0) < 10.0, "loc=${tr3.located} amb=${tr3.ambiguous} err=${"%.1f".format(errOf(tr3, 18.0, 62.0))} ±${tr3.errM.toInt()} p0=${tr3.p0}")
    check("Locator: error radius covers truth", !tr3.located || errOf(tr3, 18.0, 62.0) <= tr3.errM + 3, "true=${errOf(tr3, 18.0, 62.0)} reported=${tr3.errM}")
    val still = simulate(List(20) { 0.0 to 0.0 }, 35.0, 22.0, -60.0, -60.0)
    check("Locator: standing still = not located", !still.located)
    val line = simulate((0..40).map { it * 4.0 - 80 to 0.0 }, 10.0, 30.0, -60.0, -60.0)
    check("Locator: straight road flags side ambiguity", line.ambiguous || !line.located || line.errM >= 25, "amb=${line.ambiguous} loc=${line.located} err=${line.errM}")
    check("Locator: ambiguous result keeps the other side", !line.ambiguous || line.altLat != null)
    check("Locator: memory capped", simulate((0..300).map { (it % 20) * 4.0 to (it / 20) * 4.0 }, 30.0, 30.0, -60.0, -60.0).obs.size <= Locator.MAX_OBS)
    // RTT ranges pin an access point precisely even with few RSSI samples
    val trR = LocTrack(); var tt = 0L
    for ((px, py) in loop.take(12)) {
        val d = kotlin.math.hypot(20.0 - px, -15.0 - py)
        Locator.addRtt(trR, proj.lat(py), proj.lon(px), d + rnd.nextGaussian() * 0.8, 0.8, tt, 2.0); tt += 1000
        Locator.add(trR, proj.lat(py), proj.lon(px), -40 - 26 * kotlin.math.log10(d), tt, 2.0)
    }
    Locator.estimate(trR, -30.0, 8.0, Env.INDOOR, tt)
    check("Locator: Wi-Fi RTT pins AP (<3 m)", trR.located && errOf(trR, 20.0, -15.0) < 3.0, "err=${"%.2f".format(errOf(trR, 20.0, -15.0))} ±${trR.errM}")

    // Hold hysteresis: a located device is not taken off the map by one "moving" verdict (a wall, a truck),
    // only by one that persists; a plain poor estimate keeps the spot for the 30 s hold.
    run {
        val th = LocTrack()
        Locator.settlePublic(th, true, 33.92, -84.84, 12.0, 100_000L)
        check("Locator hold: good fix shows", th.located)
        th.moving = true; Locator.settlePublic(th, false, 0.0, 0.0, 0.0, 103_000L)
        check("Locator hold: one moving verdict keeps the marker", th.located)
        th.moving = false; Locator.settlePublic(th, false, 0.0, 0.0, 0.0, 106_000L)
        check("Locator hold: poor estimate keeps the marker", th.located)
        th.moving = false; Locator.settlePublic(th, true, 33.92, -84.84, 12.0, 108_000L)
        check("Locator hold: a good fix clears the moving timer", th.movingSince == 0L)
        th.moving = true; Locator.settlePublic(th, false, 0.0, 0.0, 0.0, 110_000L)
        th.moving = true; Locator.settlePublic(th, false, 0.0, 0.0, 0.0, 116_000L)
        check("Locator hold: still shown 6 s into a moving verdict", th.located)
        th.moving = true; Locator.settlePublic(th, false, 0.0, 0.0, 0.0, 123_000L)
        check("Locator hold: persistent moving verdict (13 s) takes it down", !th.located)
        // Moving verdicts with "no idea" estimates in between still count as one persisting verdict
        val tl = LocTrack()
        Locator.settlePublic(tl, true, 33.92, -84.84, 12.0, 0L)
        tl.moving = true; Locator.settlePublic(tl, false, 0.0, 0.0, 0.0, 10_000L)
        tl.moving = false; Locator.settlePublic(tl, false, 0.0, 0.0, 0.0, 14_000L)
        tl.moving = true; Locator.settlePublic(tl, false, 0.0, 0.0, 0.0, 18_000L)
        tl.moving = false; Locator.settlePublic(tl, false, 0.0, 0.0, 0.0, 21_000L)
        tl.moving = true; Locator.settlePublic(tl, false, 0.0, 0.0, 0.0, 23_000L)
        check("Locator hold: moving verdicts interleaved with blank estimates still take it down", !tl.located)
        // A one-off verdict long ago is not linked to a new one
        val to = LocTrack().apply { longHold = true }
        Locator.settlePublic(to, true, 33.92, -84.84, 12.0, 0L)
        to.moving = true; Locator.settlePublic(to, false, 0.0, 0.0, 0.0, 5_000L)
        to.moving = false; Locator.settlePublic(to, false, 0.0, 0.0, 0.0, 10_000L)
        Locator.add(to, 33.9201, -84.8401, -70.0, 60_000L, 3.0)
        to.moving = true; Locator.settlePublic(to, false, 0.0, 0.0, 0.0, 61_000L)
        check("Locator hold: an old one-off verdict does not count toward a new one", to.located && to.movingSince == 61_000L)

        val tq = LocTrack()
        Locator.settlePublic(tq, true, 33.92, -84.84, 12.0, 0L)
        Locator.settlePublic(tq, false, 0.0, 0.0, 0.0, 29_000L)
        check("Locator hold: poor estimates keep the spot for 30 s", tq.located)
        Locator.settlePublic(tq, false, 0.0, 0.0, 0.0, 31_000L)
        check("Locator hold: gone after the hold", !tq.located)
        // Devices that can move (fitted on recent readings only) never get more than the 30 s hold
        val te = LocTrack()
        Locator.add(te, 33.92, -84.84, -60.0, 0L, 3.0)
        Locator.settlePublic(te, true, 33.92, -84.84, 12.0, 1_000L)
        Locator.estimate(te, -60.0, 8.0, Env.OPEN, 5_000L, 120_000L)
        check("Locator hold: phone, too few readings keeps a good spot briefly", te.located)
        Locator.add(te, 33.92, -84.84, -60.0, 39_000L, 3.0)
        Locator.estimate(te, -60.0, 8.0, Env.OPEN, 40_000L, 120_000L)
        check("Locator hold: phone, gone after 30 s even while heard and standing still", !te.located)
        // Fixed gear: still being heard and nothing says it moved: the spot stays well past 30 s, but not forever
        val tk = LocTrack().apply { longHold = true }
        Locator.settlePublic(tk, true, 33.92, -84.84, 12.0, 0L)
        Locator.add(tk, 33.9201, -84.8401, -70.0, 50_000L, 3.0)
        Locator.settlePublic(tk, false, 0.0, 0.0, 0.0, 60_000L)
        check("Locator hold: still heard keeps the spot past 30 s", tk.located)
        Locator.add(tk, 33.9202, -84.8402, -70.0, 80_000L, 3.0)
        Locator.settlePublic(tk, false, 0.0, 0.0, 0.0, 95_000L)
        check("Locator hold: heard-hold ends after 90 s", !tk.located)
        // A poor fit that lands somewhere else entirely (or finds a second candidate) is not "nothing new"
        val td = LocTrack().apply { longHold = true }
        Locator.settlePublic(td, true, 33.92, -84.84, 12.0, 0L)
        Locator.add(td, 33.9201, -84.8401, -70.0, 40_000L, 3.0)
        Locator.settlePublic(td, false, 33.9205, -84.8405, 30.0, 41_000L) // ~70 m away: disagrees
        check("Locator hold: a fit elsewhere ends the hold at 30 s", !td.located)
        val ta = LocTrack().apply { longHold = true }
        Locator.settlePublic(ta, true, 33.92, -84.84, 12.0, 0L)
        Locator.add(ta, 33.9201, -84.8401, -70.0, 40_000L, 3.0)
        ta.ambiguous = true; ta.altLat = 33.9205; ta.altLon = -84.8405
        Locator.settlePublic(ta, false, 33.92001, -84.84001, 30.0, 41_000L)
        check("Locator hold: an ambiguous fit ends the hold at 30 s", !ta.located)
        // Standing still: nothing new is learned, so fixed gear keeps a good spot as long as it is heard...
        val ts = LocTrack().apply { longHold = true }
        Locator.add(ts, 33.92, -84.84, -60.0, 0L, 3.0)
        Locator.settlePublic(ts, true, 33.9202, -84.8402, 12.0, 1_000L)
        for (t in 15_000L..300_000L step 15_000L) Locator.add(ts, 33.92, -84.84, -60.0 + (t / 15_000 % 3), t, 3.0)
        Locator.settlePublic(ts, false, 33.9202, -84.8402, 30.0, 150_000L)
        Locator.estimate(ts, -60.0, 8.0, Env.OPEN, 305_000L, longHold = true)
        check("Locator hold: standing still keeps a heard fixed device's spot (5 min)", ts.located && ts.obs.size == 1 && ts.spotSeq == ts.spotSeqAtGood)
        // The same for a device not known to stay put (an unknown BLE gadget, police gear): 30 s only
        val tu = LocTrack()
        Locator.add(tu, 33.92, -84.84, -60.0, 0L, 3.0)
        Locator.settlePublic(tu, true, 33.9202, -84.8402, 12.0, 1_000L)
        for (t in 15_000L..60_000L step 15_000L) Locator.add(tu, 33.92, -84.84, -60.0, t, 3.0)
        Locator.estimate(tu, -60.0, 8.0, Env.OPEN, 61_000L)
        check("Locator hold: not known to stay put -> 30 s hold even while heard and standing still", !tu.located)
        // ...but not forever, and a persistent "moving" verdict still takes it down
        ts.moving = true; Locator.settlePublic(ts, false, 33.9202, -84.8402, 30.0, 306_000L)
        check("Locator hold: standing still, one moving verdict is ignored", ts.located)
        ts.moving = true; Locator.settlePublic(ts, false, 33.9202, -84.8402, 30.0, 320_000L)
        check("Locator hold: standing still, persistent moving verdict takes it down", !ts.located)
        val tz = LocTrack().apply { longHold = true }
        Locator.add(tz, 33.92, -84.84, -60.0, 0L, 3.0)
        Locator.settlePublic(tz, true, 33.9202, -84.8402, 12.0, 1_000L)
        Locator.add(tz, 33.92, -84.84, -60.0, 11 * 60_000L, 3.0)
        Locator.settlePublic(tz, false, 0.0, 0.0, 0.0, 11 * 60_000L + 1)
        check("Locator hold: standing still ends after 10 min without a good fix", !tz.located)
        // The real thing for a phone: walk past it (located), stop, then it walks away while still heard.
        // Its old spot must not stay on the map (fitted on recent readings only, 30 s hold at most).
        var locatedAtStart = 0; var staleShownFor = 0L
        for (seed in 1..6) {
            val r2 = java.util.Random(seed.toLong())
            val tp = LocTrack(); var t = 0L; var lastEst = 0L
            fun hear(px: Double, py: Double, dx: Double, dy: Double) {
                val d = kotlin.math.hypot(dx - px, dy - py).coerceAtLeast(1.0)
                val rssi = -60.0 - 10 * 2.6 * kotlin.math.log10(d) + r2.nextGaussian() * 4
                if (rssi > -100) Locator.add(tp, proj.lat(py), proj.lon(px), rssi, t, 3.0, Env.INDOOR)
                if (t - lastEst >= 6_000) { lastEst = t; Locator.estimate(tp, -60.0, 8.0, Env.INDOOR, t, 120_000L) }
            }
            for ((px, py) in loop) repeat(3) { hear(px, py, 6.0, -4.0); t += 700 }
            val (sx, sy) = loop.last()
            val tWalk = t
            while (t < tWalk + 20_000) { hear(sx, sy, 6.0, -4.0); t += 2_000 } // stop for 20 s
            val t0 = t
            if (tp.located) locatedAtStart++ else continue
            while (t < t0 + 150_000) { // the phone walks off at 1.3 m/s while its spot is on the map
                val s = (t - t0) / 1000.0
                hear(sx, sy, 6.0 + 1.3 * s * 0.7, -4.0 + 1.3 * s * 0.7)
                if (tp.located && s > 60) staleShownFor = maxOf(staleShownFor, (s - 60).toLong())
                t += 2_000
            }
        }
        check("Locator hold: walk-away scenario exercised (phone on the map when it starts walking)", locatedAtStart >= 2, "located at start in $locatedAtStart of 6 seeds")
        check("Locator hold: phone that walks away loses its old spot within 60 s", staleShownFor == 0L, "stale for ${staleShownFor}s more")
    }

    // ---- GPS Kalman filter
    val pf = PositionFilter()
    val g0 = LocalProj(33.9, -84.8)
    var tn = 0L
    var maxJit = 0.0
    for (k in 0 until 30) { // standing still with 5 m GPS noise
        pf.update(PositionFilter.Fix(g0.lat(rnd.nextGaussian() * 4), g0.lon(rnd.nextGaussian() * 4), 5.0, 0.0, 0.3, null, null, tn)); tn += 1_000_000_000L
        if (k > 5) pf.current()?.let { maxJit = maxOf(maxJit, kotlin.math.hypot(g0.x(it.lon), g0.y(it.lat))) }
    }
    check("GPS filter: steadies a stationary fix (<3.5 m wander)", maxJit < 3.5, "%.2f".format(maxJit))
    // Highway: 31 m/s heading 60°, 1 Hz fixes with 4 m noise
    val pf2 = PositionFilter(); tn = 0L
    val sp = 31.0; val hd = Math.toRadians(60.0)
    var worst = 0.0
    for (k in 0 until 40) {
        val tx = sp * kotlin.math.sin(hd) * k; val ty = sp * kotlin.math.cos(hd) * k
        pf2.update(PositionFilter.Fix(g0.lat(ty + rnd.nextGaussian() * 3), g0.lon(tx + rnd.nextGaussian() * 3), 4.0, sp + rnd.nextGaussian() * 0.3, 0.5, 60.0 + rnd.nextGaussian(), 2.0, tn))
        // Position halfway to the next fix (what the map shows between fixes)
        if (k > 5) pf2.at(tn + 500_000_000L)?.let {
            val ex = sp * kotlin.math.sin(hd) * (k + 0.5); val ey = sp * kotlin.math.cos(hd) * (k + 0.5)
            worst = maxOf(worst, kotlin.math.hypot(g0.x(it.lon) - ex, g0.y(it.lat) - ey))
        }
        tn += 1_000_000_000L
    }
    check("GPS filter: predicts between fixes at 70 mph (<5 m)", worst < 5.0, "%.2f".format(worst))
    check("GPS filter: course + speed", pf2.current()?.let { kotlin.math.abs(it.speed - 31) < 1.5 && kotlin.math.abs(it.course!! - 60) < 3 } == true, pf2.current()?.let { "${it.speed} ${it.course}" })
    // Reception-time interpolation: where were we 2.5 s ago?
    val backPos = pf2.at(tn - 3_500_000_000L)
    val bx = sp * kotlin.math.sin(hd) * 36.5; val by = sp * kotlin.math.cos(hd) * 36.5
    check("GPS filter: position at exact reception time (<4 m)", backPos != null && kotlin.math.hypot(g0.x(backPos.lon) - bx, g0.y(backPos.lat) - by) < 4.0)
    // A single wild jump is rejected
    val beforeJump = pf2.current()!!
    pf2.update(PositionFilter.Fix(g0.lat(5000.0), g0.lon(5000.0), 4.0, 31.0, 0.5, 60.0, 2.0, tn))
    check("GPS filter: rejects a single 5 km jump", kotlin.math.hypot(g0.x(pf2.current()!!.lon) - g0.x(beforeJump.lon), g0.y(pf2.current()!!.lat) - g0.y(beforeJump.lat)) < 60)

    // ---- Highway drive past a roadside AP: Wi-Fi results arrive 0-3 s after reception.
    //      Tagging them with the reception-time position (v2) vs. the arrival-time position (old).
    val roadPf = PositionFilter(); tn = 0L
    val apX = 900.0; val apY = 45.0
    val trNew = LocTrack(); val trOld = LocTrack()
    for (k in 0 until 70) {
        val ux = 31.0 * k; val uy = if (k > 35) (k - 35) * 6.0 else 0.0 // road bends after the AP
        roadPf.update(PositionFilter.Fix(g0.lat(uy + rnd.nextGaussian() * 2), g0.lon(ux + rnd.nextGaussian() * 2), 3.0, 31.0, 0.5, if (k > 35) 79.0 else 90.0, 2.0, tn))
        if (k % 2 == 0 && k > 2) {
            val delay = (rnd.nextDouble() * 3.0 * 1e9).toLong()
            val rxT = tn - delay
            val rxPos = roadPf.at(rxT)!!
            val rx = g0.x(rxPos.lon); val ry = g0.y(rxPos.lat)
            val d = kotlin.math.hypot(apX - rx, apY - ry).coerceAtLeast(1.0)
            if (d < 300) {
                val rssi = -30 - 26 * kotlin.math.log10(d) + rnd.nextGaussian() * 3
                Locator.add(trNew, rxPos.lat, rxPos.lon, rssi, rxT / 1_000_000, 3.0)
                val nowPos = roadPf.current()!!
                Locator.add(trOld, nowPos.lat, nowPos.lon, rssi, tn / 1_000_000, 3.0)
            }
        }
        tn += 1_000_000_000L
    }
    Locator.estimate(trNew, -30.0, 8.0, Env.OPEN, tn / 1_000_000); Locator.estimate(trOld, -30.0, 8.0, Env.OPEN, tn / 1_000_000)
    val eNew = kotlin.math.hypot(g0.x(trNew.estLon) - apX, g0.y(trNew.estLat) - apY)
    val eOld = kotlin.math.hypot(g0.x(trOld.estLon) - apX, g0.y(trOld.estLat) - apY)
    val eNewAlt = trNew.altLat?.let { kotlin.math.hypot(g0.x(trNew.altLon!!) - apX, g0.y(it) - apY) }
    println("   highway AP: reception-time tagging ${"%.0f".format(eNew)} m (located=${trNew.located} ±${trNew.errM.toInt()} amb=${trNew.ambiguous} alt=${eNewAlt?.toInt()}) vs arrival-time ${"%.0f".format(eOld)} m")
    check("Highway: reception-time tagging beats arrival-time tagging", eNew < eOld || minOf(eNew, eNewAlt ?: 999.0) < 20, "new=$eNew old=$eOld")
    check("Highway: never claims a location it can't back up", !trNew.located || eNew <= trNew.errM + 5, "err=$eNew claimed=${trNew.errM}")

    // ---- Street map parse
    val mapJson = """{"elements":[
      {"type":"way","id":1,"tags":{"highway":"primary","name":"Main St"},"geometry":[{"lat":33.9200,"lon":-84.8400},{"lat":33.9210,"lon":-84.8400}]},
      {"type":"way","id":2,"tags":{"building":"yes","building:levels":"3"},"geometry":[{"lat":33.9201,"lon":-84.8401},{"lat":33.9201,"lon":-84.8402},{"lat":33.9202,"lon":-84.8402},{"lat":33.9201,"lon":-84.8401}]},
      {"type":"way","id":3,"tags":{"natural":"water"},"geometry":[{"lat":33.93,"lon":-84.84},{"lat":33.931,"lon":-84.84},{"lat":33.931,"lon":-84.841}]},
      {"type":"way","id":4,"tags":{"highway":"footway"},"geometry":[{"lat":33.9200,"lon":-84.8400},{"lat":33.9200,"lon":-84.8410}]}]}"""
    val md = MapData.parse(mapJson, 33.9200, -84.8400, 0)
    check("Map parse roads/buildings/areas", md.roads.size == 2 && md.buildings.size == 1 && md.areas.size == 1, "${md.roads.size} ${md.buildings.size} ${md.areas.size}")
    check("Road geometry in meters (111 m north)", kotlin.math.abs(md.roads.first { it.cls == 0 }.pts[3] - 111.2f) < 0.5f, md.roads.first { it.cls == 0 }.pts.toList())
    check("Building height from levels", kotlin.math.abs(md.buildings[0].heightM - 9.6f) < 0.01f, md.buildings[0].heightM)
    check("Minor roads drawn first", md.roads.first().cls == 4)
    check("Map query covers roads+buildings", MapData.query(33.9, -84.8).let { "highway" in it && "building" in it && "out geom" in it })
    check("Map JSON for HUD parses", (MiniJson.parse(Exporter.mapJson(md)) as Map<*, *>)["roads"].let { (it as List<*>).size == 2 })

    // ---- Camera direction
    check("Direction 270", Geo.parseDirection("270") == 270.0)
    check("Direction NE", Geo.parseDirection("ne") == 45.0)
    check("Direction range 350-10 -> 0", Geo.parseDirection("350-10") == 0.0, Geo.parseDirection("350-10"))
    check("Direction list takes first", Geo.parseDirection("90;180") == 90.0)
    check("Direction junk -> null", Geo.parseDirection("toward road") == null)
    check("Direction 1e999 (infinite) -> null, never NaN", Geo.parseDirection("1e999") == null && Geo.parseDirection("NaN") == null)
    check("JSON nesting past the cap is rejected, not a stack overflow", try { MiniJson.parse("[".repeat(100_000)); false } catch (e: IllegalArgumentException) { true } catch (e: StackOverflowError) { false })
    check("JSON 64 levels still parse", (MiniJson.parse("[".repeat(60) + "]".repeat(60)) as List<*>).size == 1)
    check("Tile sniff: gzip and protobuf layer bodies are tiles; HTML, JSON and empty are not",
        VectorTile.looksLikeTile(byteArrayOf(0x1f, 0x8b.toByte(), 8)) && VectorTile.looksLikeTile(byteArrayOf(0x1a, 0x05, 0x0a)) &&
            !VectorTile.looksLikeTile("<!DOCTYPE html>".toByteArray()) && !VectorTile.looksLikeTile("{\"error\":1}".toByteArray()) && !VectorTile.looksLikeTile(ByteArray(0)))
    check("CSV: a cell starting with = + - @ cannot become a spreadsheet formula",
        Exporter.devicesCsv(emptyList()).startsWith("kind") && Exporter.csvCell("=HYPERLINK(\"x\")") == "\"'=HYPERLINK(\"\"x\"\")\"" && Exporter.csvCell("-5 Guest") == "\"'-5 Guest\"" && Exporter.csvCell("Sam's WiFi") == "\"Sam's WiFi\"", Exporter.csvCell("=HYPERLINK(\"x\")"))

    // ---- Richer details
    val pods = Classifier.classifyBle("4a:11:22:33:44:56", true, AdvParser.parse(ad(0x01 to bytes(0x1A), mfr(0x004C, 0x07, 0x19, 0x01, 0x14, 0x20, 0x55, 0x89, 0x45, 0x00))), db)
    check("AirPods battery decoded", pods.facts["Battery"]?.startsWith("buds 80% · 90% · case 50%") == true && pods.facts["Battery"]!!.contains("charging"), pods.facts["Battery"])
    check("BLE flags decoded", pods.facts["BLE flags"] == "discoverable, BLE + Classic", pods.facts["BLE flags"])
    val nearby = Classifier.classifyBle("5b:22:33:44:55:67", true, AdvParser.parse(ad(mfr(0x004C, 0x10, 0x05, 0x1B, 0x18, 0, 0, 0))), db)
    check("Apple activity decoded", nearby.facts["Apple activity"]?.startsWith("recently used") == true, nearby.facts["Apple activity"])
    val url = Classifier.classifyBle("c6:22:33:44:55:66", true, AdvParser.parse(ad(svcData(0xFEAA, 0x10, 0xEB, 0x03, 'g'.code, 'o'.code, 'o'.code, '.'.code, 'g'.code, 'l'.code, 0x00, 'x'.code))), db)
    check("Eddystone URL decoded", url.facts["Beacon URL"] == "https://goo.gl/x" || url.facts["Beacon URL"] == "https://goo.gl.com/x", url.facts["Beacon URL"])
    val tlm = Classifier.classifyBle("c7:22:33:44:55:66", true, AdvParser.parse(ad(svcData(0xFEAA, 0x20, 0x00, 0x0B, 0xB8, 0x16, 0x80, 0, 0, 0, 10, 0x00, 0x0D, 0x2F, 0x00))), db)
    check("Eddystone TLM decoded", tlm.facts["Beacon telemetry"]?.contains("3.00 V") == true && tlm.facts["Beacon telemetry"]!!.contains("22.5 °C"), tlm.facts["Beacon telemetry"])
    val estUuid = IntArray(23).also { val u = "B9407F30F5F8466EAFF925556B57FE6D"; it[0] = 0x02; it[1] = 0x15; for (k in 0 until 16) it[2 + k] = u.substring(k * 2, k * 2 + 2).toInt(16); it[22] = 0xC5 }
    check("iBeacon vendor from UUID", Classifier.classifyBle("c8:22:33:44:55:66", true, AdvParser.parse(ad(mfr(0x004C, *estUuid))), db).facts["iBeacon UUID"]?.endsWith("(Estimote)") == true)
    check("Fast Pair model ID", Classifier.classifyBle("c9:22:33:44:55:66", true, AdvParser.parse(ad(svcData(0xFE2C, 0x2D, 0x7A, 0x23))), db).facts["Fast Pair model ID"]?.startsWith("0x2D7A23") == true)
    val ies = WifiIe.parse(listOf(Ie(11, bytes(12, 0, 87, 0, 0)), Ie(7, "US ".toByteArray()), Ie(70, bytes(0x73)), Ie(54, bytes(1, 2, 3)),
        Ie(127, bytes(0, 0, 0x08)), Ie(221, bytes(0x50, 0x6F, 0x9A, 0x10, 0)), Ie(133, ByteArray(10) + "LOBBY-AP-02".toByteArray() + ByteArray(5))))
    check("Wi-Fi BSS load", ies.stations == 12 && ies.channelUtil == 34, "${ies.stations} ${ies.channelUtil}")
    check("Wi-Fi country / 11k / 11v / 11r / Passpoint / AP name", ies.country == "US" && ies.rrm && ies.bssTransition && ies.fastRoaming && ies.passpoint && ies.apName == "LOBBY-AP-02", "${ies.country} ${ies.apName}")
    val apc = Classifier.classifyWifi("00:1a:2b:3c:4d:5e", "Corp", 5180, "[RSN-PSK-CCMP]", ies, 6, 80, false, db)
    check("Wi-Fi detail facts", apc.facts["Connected clients"] == "12 · channel busy 34%" && apc.facts["AP name"] == "LOBBY-AP-02" && apc.facts["Roaming support"]!!.contains("802.11r"), apc.facts)
    val hdb = HistoryDb(); val day = 86_400_000L
    hdb.touch("WIFI:aa", 1_700_000_000_000L); hdb.touch("WIFI:aa", 1_700_000_000_000L + 3600_000); hdb.touch("WIFI:aa", 1_700_000_000_000L + 2 * day)
    check("History counts distinct days", hdb.map["WIFI:aa"]!!.days == 2)
    val hdb2 = HistoryDb().apply { load(hdb.dump().lineSequence()) }
    check("History round-trips", hdb2.map["WIFI:aa"]?.days == 2)
    val mdB = MapData.parse("""{"elements":[{"type":"way","tags":{"building":"house","addr:housenumber":"123","addr:street":"Main St"},"geometry":[{"lat":33.92,"lon":-84.84},{"lat":33.92,"lon":-84.8398},{"lat":33.9202,"lon":-84.8398},{"lat":33.9202,"lon":-84.84},{"lat":33.92,"lon":-84.84}]}]}""", 33.92, -84.84, 0)
    val inB = mdB.buildingAt(mdB.proj.x(-84.8399), mdB.proj.y(33.9201))
    check("Building lookup + address label", inB?.label == "123 Main St · house" && mdB.buildingAt(-100.0, -100.0) == null, inB?.label)
    check("ALPR alert distance grows with speed", AlprLogic.shouldAlert(AlprHit(alprs[0], 800.0, 10.0), 33.0, 5.0) && !AlprLogic.shouldAlert(AlprHit(alprs[0], 800.0, 10.0), 10.0, 5.0))

    // ---- Update check
    val rel = UpdateCheck.parse("""{"tag_name":"build-7","html_url":"https://github.com/x","assets":[{"name":"AirScope.apk","url":"https://api.github.com/repos/a/b/releases/assets/9","browser_download_url":"https://github.com/a/b/releases/download/build-7/AirScope.apk"}]}""")
    check("Release parse", rel?.build == 7 && rel.apiAssetUrl?.endsWith("/assets/9") == true, rel?.build)

    // ---- Vendor DB
    check("OUI lookup", db.oui("00:30:44:12:34:56") == "Cradlepoint, Inc" && db.oui("ff:ff:ff:00:00:00") == null)
    check("shortVendor", VendorDb.shortVendor("Shenzhen Minew Technologies Co., Ltd.") == "Shenzhen Minew", VendorDb.shortVendor("Shenzhen Minew Technologies Co., Ltd."))
    check("Query parse", HudServer.parseQuery("k=abc%20d&x=1") == mapOf("k" to "abc d", "x" to "1"))

    // ---- Review fixes
    // Tracker seen in the morning and again 5 h later: not "stayed with you"
    val st2 = DeviceStore()
    val tileTag = st2.upsert("d1:22:33:44:55:77", Kind.BLE, t0).apply {
        category = Category.TRACKER; bleType = Classifier.FINDMY_SEPARATED; findings = listOf(Finding(40, Classifier.FINDMY_SEPARATED))
    }
    for (m in 0..5) tileTag.addReading(-70, t0 + m * 60_000L)
    val later = t0 + 5 * 3_600_000L
    tileTag.addReading(-70, later); st2.rescore(later)
    check("Tracker gap resets presence", tileTag.flags.none { "stayed with you" in it }, tileTag.flags)

    // Malformed HUD request must not throw (it used to crash the whole app)
    val q = runCatching { HudServer.parseQuery("k=%&x=1&y=%zz") }
    check("HUD bad escape survives", q.isSuccess && q.getOrNull()?.get("x") == "1", q.exceptionOrNull())

    // Crafted drone Remote ID with nested message packs finishes instantly
    val nested = ByteArray(2 + 3 * 80) { i -> when { i == 0 -> 0x0D; i == 1 -> 0; (i - 2) % 3 == 0 -> 0xF0.toByte().toInt(); (i - 2) % 3 == 1 -> 25; else -> 9 }.toByte() }
    val tRid = System.nanoTime(); RemoteId.parseBle(nested); val ridMs = (System.nanoTime() - tRid) / 1e6
    check("Nested Remote ID packs can't hang", ridMs < 50, ridMs)

    // GPS gap at highway speed (tunnel): the first fix after it is trusted, no speed spike, no lag
    val gp = PositionFilter(); var gt = 0L
    val gg = LocalProj(33.9, -84.8)
    var gxy = 0.0
    for (k in 0..30) { gp.update(PositionFilter.Fix(gg.lat(0.0), gg.lon(gxy), 4.0, 30.0, 0.5, 90.0, 2.0, gt)); gxy += 30.0; gt += 1_000_000_000L }
    gxy += 30.0 * 19; gt += 19_000_000_000L // 20 s without GPS
    gp.update(PositionFilter.Fix(gg.lat(0.0), gg.lon(gxy), 4.0, 30.0, 0.5, 90.0, 2.0, gt))
    val after = gp.current()!!
    val lagM = Geo.distanceM(after.lat, after.lon, gg.lat(0.0), gg.lon(gxy))
    check("After a 20 s GPS gap: on the new fix, sane speed", lagM < 6 && after.speed < 34, "lag=${"%.1f".format(lagM)} m speed=${"%.1f".format(after.speed)}")
    val mid = gp.at(gt - 10_000_000_000L)
    check("Inside a GPS gap: uncertain, not trusted", mid == null || mid.accM > 20, mid?.accM)
    val ahead = gp.at(gt + 5_000_000_000L)!!
    check("5 s past the last fix at 30 m/s: uncertainty grows with speed", ahead.accM > 40, ahead.accM)

    // GPS that reports speed 0 (or no speed) while you drive: the filter must follow the real movement
    for ((label, spd) in listOf("speed=0" to 0.0, "no speed" to null)) {
        val zp = PositionFilter(); var zt = 0L; var zx = 0.0
        val zr = java.util.Random(5)
        for (k in 0..19) { // stopped for 20 s, then 31 m/s east
            zp.update(PositionFilter.Fix(gg.lat(zr.nextGaussian() * 2), gg.lon(zx + zr.nextGaussian() * 2), 4.0, if (spd == null) null else 0.0, null, null, null, zt)); zt += 1_000_000_000L
        }
        var worst = 0.0
        for (k in 0..29) {
            zx += 31.0
            zp.update(PositionFilter.Fix(gg.lat(zr.nextGaussian() * 2), gg.lon(zx + zr.nextGaussian() * 2), 4.0, spd, null, null, null, zt)); zt += 1_000_000_000L
            if (k >= 4) { val c = zp.current()!!; worst = maxOf(worst, Geo.distanceM(c.lat, c.lon, gg.lat(0.0), gg.lon(zx))) }
        }
        val zc = zp.current()!!
        check("Driving with GPS $label: follows (speed ${"%.0f".format(zc.speed)} m/s, worst ${"%.0f".format(worst)} m)", zc.speed in 25.0..37.0 && worst < 15, "speed=${zc.speed} worst=$worst")
    }

    // ---- Heading
    // Row-major device->world rotation matrices. Flat, top edge pointing east: device Y = world X.
    val flatEast = floatArrayOf(0f, 1f, 0f, -1f, 0f, 0f, 0f, 0f, 1f)
    check("Heading flat: top edge east = 90", kotlin.math.abs(HeadingMath.lookAzimuth(flatEast)!! - 90.0) < 0.5, HeadingMath.lookAzimuth(flatEast))
    // Upright portrait facing north: device Y = up, device Z (screen) = south, so the back camera looks north
    val uprightNorth = floatArrayOf(1f, 0f, 0f, 0f, 0f, -1f, 0f, 1f, 0f)
    val un = HeadingMath.lookAzimuth(uprightNorth)!!
    check("Heading upright: back camera north = 0", Geo.angleDiff(un, 0.0) < 0.5, un)
    // Tilted 45 deg toward you, looking west: top and camera agree
    val c45 = (Math.sqrt(0.5)).toFloat()
    val tiltWest = floatArrayOf(0f, -c45, c45, 1f, 0f, 0f, 0f, c45, c45)
    check("Heading 45° tilt looking west = 270", Geo.angleDiff(HeadingMath.lookAzimuth(tiltWest)!!, 270.0) < 0.5, HeadingMath.lookAzimuth(tiltWest))
    check("Turn guidance right", HeadingMath.turn(90.0, 30.0, 10.0) == "↻ turn right 60°", HeadingMath.turn(90.0, 30.0, 10.0))
    check("Turn guidance left across north", HeadingMath.turn(350.0, 20.0, 10.0) == "↺ turn left 30°", HeadingMath.turn(350.0, 20.0, 10.0))
    check("Turn guidance ahead within accuracy", HeadingMath.turn(100.0, 92.0, 12.0).contains("ahead"))
    check("Turn guidance behind", HeadingMath.turn(185.0, 2.0, 10.0).contains("behind"))
    check("Clock position", HeadingMath.clock(90.0, 0.0) == 3 && HeadingMath.clock(355.0, 0.0) == 12 && HeadingMath.clock(270.0, 0.0) == 9)
    check("Magnetic interference", HeadingMath.interference(80.0, 48.0) && !HeadingMath.interference(50.0, 48.0))
    check("Circular blend wraps", Geo.angleDiff(HeadingMath.blend(350.0, 10.0, 0.5), 0.0) < 0.01)
    check("Smoothing: fast turns follow quicker", HeadingMath.smoothAlpha(120.0, 0.02) > HeadingMath.smoothAlpha(2.0, 0.02) * 5)
    check("Course accuracy improves with speed", HeadingMath.courseAccuracy(30.0, 3.0) < 3 && HeadingMath.courseAccuracy(1.0, 3.0) > 30)
    check("16-point cardinal", Geo.cardinal16(247.0) == "WSW" && Geo.cardinal16(359.0) == "N")

    // ---- Route prediction: follows the road through a bend instead of going straight
    run {
        val rp = LocalProj(33.92, -84.84)
        // Road east for 800 m, then bends north for 1500 m; a side street branches south at x=400
        val main = floatArrayOf(-200f, 0f, 400f, 0f, 800f, 0f) // segment 1
        val north = floatArrayOf(800f, 0f, 820f, 300f, 820f, 1500f) // segment 2 starts where 1 ends
        val side = floatArrayOf(400f, 0f, 400f, -600f)
        fun road(pts: FloatArray, cls: Int) = MapData.Road(cls, null, pts, pts.filterIndexed { i, _ -> i % 2 == 0 }.minOrNull()!!, pts.filterIndexed { i, _ -> i % 2 == 1 }.minOrNull()!!,
            pts.filterIndexed { i, _ -> i % 2 == 0 }.maxOrNull()!!, pts.filterIndexed { i, _ -> i % 2 == 1 }.maxOrNull()!!)
        val md = MapData(33.92, -84.84, listOf(road(main, 1), road(north, 1), road(side, 2)), emptyList(), emptyList(), 0L, 3000.0)
        val pred = RoutePredictor.predict(listOf(md), rp.lat(0.0), rp.lon(0.0), 90.0, 1800.0)
        val end = pred.main.last()
        val ex = rp.x(end[1]); val ey = rp.y(end[0])
        check("Route prediction follows the bend north", ex in 780.0..860.0 && ey > 800, "end=(%.0f, %.0f)".format(ex, ey))
        check("Route prediction notes the side street", pred.branches.any { rp.y(it[0]) < -100 }, pred.branches.size)
        val straight = RoutePredictor.predict(emptyList(), 33.92, -84.84, 0.0, 1000.0)
        check("No map loaded: extends straight ahead", straight.main.isNotEmpty() && Geo.distanceM(33.92, -84.84, straight.main.last()[0], straight.main.last()[1]) in 950.0..1050.0)
        check("Route tiles cover the path", RoutePredictor.tiles(pred).isNotEmpty())
    }

    // ---- Tile manager: disk cache, back-off, offline area (fake network)
    run {
        val dir = java.nio.file.Files.createTempDirectory("tiles").toFile()
        var calls = 0
        var fail = true
        val TILE = ByteArray(16) { 1 }.also { it[0] = 0x1a } // a body that passes looksLikeTile (protobuf layer tag)
        val tm = TileManager(dir, { url -> calls++; if (fail) throw java.io.IOException("HTTP 503") else TILE }, threads = 1)
        val ids = Tiles.around(33.92, -84.84, 500.0, 14)
        fun waitFor(cond: () -> Boolean) { val t0 = System.currentTimeMillis(); while (!cond() && System.currentTimeMillis() - t0 < 5000) Thread.sleep(20) }
        tm.request(ids); waitFor { tm.stats.failed >= ids.size }
        check("Tiles: failure recorded for diagnostics", tm.stats.failed >= 1 && tm.stats.lastError == "HTTP 503", tm.stats.lastError)
        val before = calls
        tm.request(ids); Thread.sleep(200)
        check("Tiles: failed tiles back off (no hammering)", calls == before, "$before -> $calls")
        fail = false
        run {
            val dirH = java.nio.file.Files.createTempDirectory("tiles-html").toFile()
            var n = 0
            val tmH = TileManager(dirH, { n++; "<!DOCTYPE html><title>Login</title>".toByteArray() }, threads = 1)
            tmH.request(listOf(Tiles.TileId(14, 4000, 6000))); waitFor { tmH.stats.failed >= 1 }; Thread.sleep(50)
            check("Tiles: an HTTP 200 login page is not saved as a tile", n == 1 && dirH.walkTopDown().none { it.isFile } && tmH.stats.failed == 1 && tmH.stats.lastError?.startsWith("not a tile") == true, "${tmH.stats.failed} ${tmH.stats.lastError} ${dirH.walkTopDown().filter { it.isFile }.toList()}")
        }
        val tm2 = TileManager(dir, { calls++; TILE }, threads = 2)
        tm2.request(ids); waitFor { ids.all { tm2.cached(it) != null } }
        check("Tiles: downloaded tiles saved to disk", ids.all { tm2.onDisk(it) } && tm2.cached(ids[0]) != null)
        val c0 = calls
        val tm3 = TileManager(dir, { calls++; TILE }, threads = 2)
        tm3.request(ids); waitFor { tm3.stats.fromDisk >= ids.size }
        check("Tiles: second run loads from the phone, no network", calls == c0 && tm3.stats.fromDisk >= ids.size, "${calls - c0} downloads")
        // Counters are bumped by several threads at once: an increment must never be lost (CI saw 15 of 16 once).
        // A dozen tiles on four threads is a guard, not a sure repro: the lost-update window is tiny.
        run {
            val dir2 = java.nio.file.Files.createTempDirectory("tiles2").toFile()
            val many = Tiles.around(33.92, -84.84, 2500.0, 14)
            val a = TileManager(dir2, { TILE }, threads = 4)
            a.request(many); waitFor { a.stats.downloaded >= many.size && many.all { a.onDisk(it) } }
            val b = TileManager(dir2, { TILE }, threads = 4)
            b.request(many); waitFor { b.stats.fromDisk >= many.size }
            check("Tiles: ${many.size} parallel loads counted exactly", a.stats.downloaded == many.size && b.stats.fromDisk == many.size, "${a.stats.downloaded} downloaded, ${b.stats.fromDisk} from disk")
            dir2.deleteRecursively()
        }
        var last = 0; var outOfOrder = 0
        // Pair up the offline downloads so two tiles finish at the same moment (the ordering race needs that).
        val pair = java.util.concurrent.CyclicBarrier(2)
        val tm4 = TileManager(dir, { calls++; try { pair.await(300, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (e: Exception) { pair.reset() }; TILE }, threads = 2)
        val failed = tm4.downloadArea(33.92, -84.84, 3000.0, { d, _, _ -> if (d <= last) outOfOrder++; last = d }, { false })
        check("Offline area: every tile saved", failed == 0 && last == Tiles.around(33.92, -84.84, 3000.0, 14).size, "$failed failed, $last done")
        check("Offline area: progress reported in order", outOfOrder == 0, "$outOfOrder steps went backwards")
        dir.deleteRecursively()
    }

    // ---- Placement stays steady: a located device must not blink off or jump between estimates
    run {
        val sp = LocalProj(33.92, -84.84)
        val trk = LocTrack()
        val rr = java.util.Random(21)
        var t = 0L
        var blinks = 0; var wasLoc = false; var maxJump = 0.0; var prevLat = 0.0; var prevLon = 0.0
        for (k in 0..240) { // 80 s loop walk around a device at (20, 10) with noisy readings
            val a = k / 40.0 * 2 * Math.PI / 3
            val x = 30 * Math.sin(a); val y = 30 * Math.sin(2 * a) // figure-8 (crosses the middle: no mirror twin)
            val d = Math.hypot(20 - x, 10 - y).coerceAtLeast(1.0)
            val rssi = -60 - 10 * 2.2 * Math.log10(d) + rr.nextGaussian() * 5
            Locator.add(trk, sp.lat(y), sp.lon(x), rssi, t, 3.0, Env.OPEN)
            if (k % 2 == 0) {
                Locator.estimate(trk, -60.0, 8.0, Env.OPEN, t)
                if (trk.located) {
                    if (wasLoc) maxJump = maxOf(maxJump, Geo.distanceM(prevLat, prevLon, trk.estLat, trk.estLon))
                    prevLat = trk.estLat; prevLon = trk.estLon
                } else if (wasLoc) blinks++
                wasLoc = trk.located
            }
            t += 333
        }
        check("Placement: once located it stays on (no blinking)", blinks == 0, "blinks=$blinks")
        check("Placement: shown spot moves smoothly (max step < 6 m)", maxJump < 6.0, "maxJump=%.1f".format(maxJump))
        check("Placement: ends located near truth", trk.located && Geo.distanceM(trk.estLat, trk.estLon, sp.lat(10.0), sp.lon(20.0)) < 15, trk.located)
    }

    // ---- Scan radius gate: noisy distance around the edge must not flicker
    run {
        val rr = java.util.Random(9)
        var inR = true; var flips = 0; var prev = true
        for (k in 0 until 400) { inR = RadiusGate.next(inR, 100 + rr.nextGaussian() * 8, 100.0); if (inR != prev) flips++; prev = inR }
        check("Radius gate: ±8 m noise at the edge flips at most once", flips <= 1, "flips=$flips")
        check("Radius gate: clearly outside leaves", !RadiusGate.next(true, 130.0, 100.0) && RadiusGate.next(false, 85.0, 100.0))
    }

    // ---- Search / watch rules
    run {
        val st = DeviceStore()
        val fl = st.upsert("aa:bb:cc:11:22:33", Kind.WIFI, t0).apply { name = "Flock-ABC123"; vendor = "Flock Safety"; category = Category.POLICE; addReading(-70, t0) }
        val ph = st.upsert("c1:22:33:44:55:99", Kind.BLE, t0).apply { name = "Pixel 8"; category = Category.PHONE; addReading(-70, t0) }
        check("Search: name", DeviceFilter.matches(fl, "flock") && !DeviceFilter.matches(ph, "flock"))
        check("Search: MAC fragment", DeviceFilter.matches(ph, "55:99"))
        check("Search: category prefix", DeviceFilter.matches(fl, "cat:pol") && !DeviceFilter.matches(ph, "cat:pol"))
        check("Search: multi-word = all", DeviceFilter.matches(fl, "flock safety") && !DeviceFilter.matches(fl, "flock pixel"))
        st.watchRules = listOf("pixel")
        st.rescore(t0)
        check("Watch rule marks matching device", ph.priority == 1 && ph.flags.any { "watch list" in it } && fl.priority == 0, "${ph.priority} ${ph.flags}")
        check("Watched device alerts even at LOW", Heuristics.wantsAlert(ph))
        st.watchRules = emptyList(); st.rescore(t0 + 1000)
        check("Rule removed -> priority cleared", ph.priority == 0)
        // Alerts outside the scan radius are not used up; a new session re-arms them
        run {
            val st3 = DeviceStore(); st3.sessionStart = t0
            st3.watchRules = listOf("pixel")
            val p3 = st3.upsert("c1:22:33:44:55:98", Kind.BLE, t0).apply { name = "Pixel 8"; category = Category.PHONE; addReading(-70, t0) }
            val a1 = st3.rescore(t0) { false }
            check("rescore: a device that wants an alert but is out of radius is NOT marked alerted", a1.isEmpty() && !p3.alerted, "${p3.alerted}")
            val a2 = st3.rescore(t0 + 1000) { true }
            check("rescore: it alerts once it comes into radius", a2 == listOf(p3) && p3.alerted)
            check("rescore: and not again", st3.rescore(t0 + 2000) { true }.isEmpty())
            st3.sessionStart = t0 + 3 * 3_600_000L
            st3.upsert("c1:22:33:44:55:98", Kind.BLE, t0 + 3 * 3_600_000L + 1000).addReading(-70, t0 + 3 * 3_600_000L + 1000)
            check("rescore: a new scan session re-arms the alert", !p3.alerted && st3.rescore(t0 + 3 * 3_600_000L + 2000) { true } == listOf(p3), "${p3.alerted}")
        }
    }

    // ---- Heading fusion (gyro + gated compass + GPS course)
    run {
        val hf = HeadingFusion()
        var tn = 1_000_000_000L
        fun step(gyro: Double, compass: Double, ok: Boolean, secs: Double = 1.0) {
            val n = (secs * 50).toInt()
            repeat(n) { hf.onGyro(gyro, tn); if (it % 3 == 0) hf.onCompass(compass, tn, ok, 8.0); tn += 20_000_000L }
        }
        // gyro's arbitrary zero is 100 deg off true north; compass is right and the field is clean
        step(10.0, 110.0, true, 3.0)
        check("Fusion: settles on the compass", Geo.angleDiff(hf.facing!!, 110.0) < 2, hf.facing)
        // Walk next to a car: compass swings 80 deg, but the field fails the Earth check -> ignored
        step(10.0, 190.0, false, 5.0)
        check("Fusion: magnetic disturbance ignored (no swing)", Geo.angleDiff(hf.facing!!, 110.0) < 2 && hf.source == HeadingFusion.Source.GYRO, "${hf.facing} ${hf.source}")
        // Turn 45 deg right while the compass is still blocked: the gyro follows
        step(55.0, 250.0, false, 1.0)
        check("Fusion: turning tracked by gyro while compass blocked", Geo.angleDiff(hf.facing!!, 155.0) < 2, hf.facing)
        check("Fusion: accuracy widens while blocked", hf.accuracy > 4, hf.accuracy)
        // Field clean again: back to compass, no jump if it agrees
        step(55.0, 155.0, true, 3.0)
        check("Fusion: compass trusted again when clean", Geo.angleDiff(hf.facing!!, 155.0) < 2 && hf.source == HeadingFusion.Source.COMPASS, "${hf.facing} ${hf.source}")
        // Wrap-around: gyro 350 + offset -> near north
        step(350.0, 95.0, true, 6.0)
        check("Fusion: wraps across north", Geo.angleDiff(hf.facing!!, 95.0) < 3, hf.facing)
        // Driving hysteresis: 10 m/s for 4 s -> driving; brief slowdown to 4 m/s doesn't drop it
        repeat(40) { hf.onCourse(70.0, 10.0, 2.0, tn); tn += 100_000_000L }
        check("Fusion: driving detected after 3 s", hf.driving && Geo.angleDiff(hf.mapHeading!!, 70.0) < 0.1, "${hf.driving} ${hf.mapHeading}")
        repeat(30) { hf.onCourse(70.0, 4.0, 5.0, tn); tn += 100_000_000L }
        check("Fusion: stop-and-go doesn't flip out of driving", hf.driving)
        repeat(100) { hf.onCourse(null, 0.5, 90.0, tn); tn += 100_000_000L }
        check("Fusion: stopped 10 s -> walking mode", !hf.driving)
        check("Earth field check: car body / magnet", !HeadingFusion.earthField(80.0, 47.0, 62.0, 62.0, 1.0) &&
            !HeadingFusion.earthField(47.0, 47.0, 30.0, 62.0, 1.0) && HeadingFusion.earthField(48.0, 47.0, 60.0, 62.0, 1.0))
    }


    // ---- Names: owner from a device's own name
    run {
        fun o(n: String) = Names.owner(n)
        check("owner: Sarah's AirPods", o("Sarah's AirPods") == "Sarah", o("Sarah's AirPods"))
        check("owner: curly apostrophe", o("Mike\u2019s iPhone") == "Mike")
        check("owner: James' iPhone", o("James' iPhone") == "James", o("James' iPhone"))
        check("owner: no apostrophe keeps the word as typed", o("Sarahs iPhone") == "Sarahs" && o("James iPhone") == "James" && o("Chris iPad") == "Chris", o("James iPhone"))
        check("owner: hyphen form", o("Anna-Pixel 8") == "Anna", o("Anna-Pixel 8"))
        check("owner: Spanish", o("iPhone de Juan") == "Juan", o("iPhone de Juan"))
        check("owner: German", o("MacBook Pro von Anna Schmidt") == "Anna Schmidt", o("MacBook Pro von Anna Schmidt"))
        check("owner: ALL CAPS normalized", o("JOHN'S GALAXY S23") == "John", o("JOHN'S GALAXY S23"))
        check("owner: two names", o("Mary Ann's iPad") == "Mary Ann", o("Mary Ann's iPad"))
        check("owner: home network", o("Taylor's WiFi") == "Taylor")
        check("no owner: McDonald's", o("McDonald's Free WiFi") == null, o("McDonald's Free WiFi"))
        check("no owner: Mike's Bar", o("Mike's Bar WiFi") == null, o("Mike's Bar WiFi"))
        check("no owner: Sonos Speaker", o("Sonos Speaker") == null, o("Sonos Speaker"))
        check("no owner: Galaxy Buds", o("Galaxy Buds2") == null && o("Beats Studio Buds") == null, o("Beats Studio Buds"))
        check("no owner: DIRECT-roku", o("DIRECT-roku-123") == null && o("TP-Link_1234") == null)
        check("no owner: Guest's WiFi", o("Guest's WiFi") == null)
        check("no owner: product name", o("Bose QC35 II") == null && o("AirPods Pro") == null)
        check("no owner: bare SSID", o("NETGEAR42") == null && o("xfinitywifi") == null)
        check("no owner: chains", o("Starbucks WiFi") == null && o("Hilton's Guest WiFi") == null, o("Starbucks WiFi"))
        check("owner: first name that is also a chain, on a phone", o("Sam's iPhone") == "Sam" && o("Wendy's AirPods") == "Wendy" && o("Ben's Pixel 8") == "Ben"
            && o("Harry's Apple Watch") == "Harry" && o("Sams iPhone") == "Sams" && Names.ownerFromHostname("Sam-MacBook-Pro") == "Sam", o("Sam's iPhone"))
        check("no owner: same name on a network", o("Sam's WiFi") == null && o("Wendy's Guest WiFi") == null && o("Sam's Club WiFi") == null
            && o("Ben & Jerry's WiFi") == null && o("Denny's Hotspot") == null && o("Carl's Home") == null
            && o("Sams WiFi") == null && o("Sam-WiFi") == null && o("Wendy's TV") == null && o("Sam's Car Wash") == null, o("Sam's WiFi"))
        check("no owner: business named after its owner", o("Tom's Car Wash") == null && o("Bob's Phone Shop") == null && o("Joe's TV Repair") == null
            && o("Mike's Bike Rentals") == null && o("Anna's Watch Store") == null && o("Carlos' Car Audio Sales") == null
            && o("Tom-Car-Wash") == null && Names.ownerFromHostname("Toms-Car-Wash") == null, o("Tom's Car Wash"))
        check("owner: own things keep their owner", o("Tom's Car") == "Tom" && o("Anna's Watch") == "Anna" && o("Bob's Phone") == "Bob"
            && o("Sarah's Home WiFi") == "Sarah" && o("Tom's Car WiFi") == "Tom" && o("Lisa's Laptop") == "Lisa"
            && o("Mike's TV Sound Bar") == "Mike" && o("Tom's Home Outlet") == "Tom", o("Tom's Car"))
        check("owner: chain first name, other forms", o("WiFi de Sam") == null && o("Wendys WiFi") == null && o("Ben's iPhone Hotspot") == "Ben"
            && o("iPhone de Sam") == "Sam" && o("Wendys iPad") == "Wendys", o("Ben's iPhone Hotspot"))
        for (bad in listOf("Living-Room-TV", "Kitchen-Echo", "Bedroom-TV", "Work-Laptop", "Old-iPhone", "Test-Phone", "Kids' iPad",
            "The Smith's House", "TV de la sala", "iPad de casa", "House of Pizza", "My iPhone", "Family Room Apple TV", "Garage-Speaker"))
            check("no owner: $bad", o(bad) == null && Names.ownerFromHostname(bad) == null, o(bad) ?: Names.ownerFromHostname(bad))
        check("hostname: Johns-MacBook-Pro", Names.ownerFromHostname("Johns-MacBook-Pro.local") == "Johns", Names.ownerFromHostname("Johns-MacBook-Pro.local"))
        check("hostname: sarahs-iphone", Names.ownerFromHostname("sarahs-iphone") == "Sarahs" && Names.ownerFromHostname("Chris-iPhone") == "Chris" && Names.ownerFromHostname("Lucas-iPad") == "Lucas")
        check("hostname: iPhone-de-Juan", Names.ownerFromHostname("iPhone-de-Juan") == "Juan", Names.ownerFromHostname("iPhone-de-Juan"))
        check("hostname: DESKTOP-ABC123 -> none", Names.ownerFromHostname("DESKTOP-ABC123") == null && Names.ownerFromHostname("Galaxy-S23") == null)
        val d = Device("aa:bb:cc:dd:ee:ff", Kind.BLE, t0).also { it.name = "Sarah's AirPods"; it.owner = "Sarah" }
        check("search owner:sar", DeviceFilter.matches(d, "owner:sar") && DeviceFilter.matches(d, "owner:") && !DeviceFilter.matches(d, "owner:mike"))
        check("search plain owner word", DeviceFilter.matches(d, "sarah"))
    }

    // ---- DeviceStore: linking a device across random-address changes
    run {
        val st = DeviceStore()
        st.sessionStart = t0
        fun seen(mac: String, at: Long): Device = st.upsert(mac, Kind.BLE, at).also {
            it.name = "Sarah's AirPods"; it.vendor = "Apple"; it.label = "Apple AirPods Pro 2"; it.randomAddr = true
            it.addReading(-60, at)
        }
        val a = seen("4a:00:00:00:00:01", t0)
        a.followM = 500.0; a.priority = 1; st.priorities[a.key] = 1; a.trusted = true; st.trustedKeys += a.key
        a.alerted = true; a.alertedFollowing = true
        for (i in 1..20) seen("4a:00:00:00:00:01", t0 + i * 10_000)        // present 200 s
        val b = seen("4a:00:00:00:00:02", t0 + 215_000)                     // address rotates 15 s after the last reading
        var linked = st.linkRotated(t0 + 216_000)
        check("link: not yet (old still counts as active)", linked.isEmpty() && st.devices.size == 2)
        linked = st.linkRotated(t0 + 250_000)                                // old gone > 30 s
        check("link: merged into the new address", linked.size == 1 && linked[0].first === a && linked[0].second === b, linked.size)
        check("link: old address removed", st.devices.size == 1 && st.devices.containsKey(b.key))
        check("link: presence carried over", b.presentSince == t0 && b.firstSeen == t0, "${b.presentSince - t0}")
        check("link: follow + priority carried over", b.followM >= 500.0 && b.priority == 1, "${b.followM} ${b.priority}")
        check("link: alias kept", b.aliases == listOf("4a:00:00:00:00:01"), b.aliases)
        check("link: the alerts already given (nearby and following) carry over, so a rotation never re-alerts", b.alerted && b.alertedFollowing)
        check("link: timeline entry", st.timeline.any { it.tag == "LINK" })
        // Two devices with the same name both active: nothing gets linked
        val st2 = DeviceStore(); st2.sessionStart = t0
        fun seen2(mac: String, at: Long) = st2.upsert(mac, Kind.BLE, at).also { it.name = "Galaxy Buds2"; it.vendor = "Samsung"; it.randomAddr = true; it.addReading(-60, at) }
        seen2("5a:00:00:00:00:01", t0); seen2("5a:00:00:00:00:02", t0); seen2("5a:00:00:00:00:03", t0 + 20_000)
        seen2("5a:00:00:00:00:02", t0 + 60_000)
        check("link: ambiguous names stay separate", st2.linkRotated(t0 + 70_000).isEmpty() && st2.devices.size == 3)
        // Two same-named devices both go quiet, one new address appears: nobody gets merged (which one would it be?)
        val st5 = DeviceStore(); st5.sessionStart = t0
        fun seen5(mac: String, at: Long) = st5.upsert(mac, Kind.BLE, at).also { it.name = "Galaxy Buds2"; it.vendor = "Samsung"; it.randomAddr = true; it.addReading(-60, at) }
        val mine = seen5("6a:00:00:00:00:01", t0).also { it.trusted = true; st5.trustedKeys += it.key }
        seen5("6a:00:00:00:00:02", t0)
        seen5("6a:00:00:00:00:01", t0 + 30_000); seen5("6a:00:00:00:00:02", t0 + 32_000)
        val n5 = seen5("6a:00:00:00:00:03", t0 + 50_000)
        check("link: two quiet twins + one newcomer -> no merge", st5.linkRotated(t0 + 100_000).isEmpty() && st5.devices.size == 3 && !n5.trusted && mine.trusted)
        // A default product name never passes "mine" on to a possible stranger
        val st6 = DeviceStore(); st6.sessionStart = t0
        fun seen6(mac: String, at: Long) = st6.upsert(mac, Kind.BLE, at).also { it.name = "Galaxy Buds2"; it.vendor = "Samsung"; it.randomAddr = true; it.addReading(-60, at) }
        seen6("7a:00:00:00:00:01", t0).also { it.trusted = true; it.alerted = true }
        seen6("7a:00:00:00:00:01", t0 + 30_000)
        val n6 = seen6("7a:00:00:00:00:02", t0 + 50_000)
        check("link: default name links presence but not 'mine'", st6.linkRotated(t0 + 100_000).size == 1 && n6.presentSince == t0 && !n6.trusted && !n6.alerted, "${n6.trusted} ${n6.alerted}")
        check("link: personal name carries 'mine' + watch to the new key", b.trusted && b.key in st.trustedKeys && st.priorities[b.key] == 1 && st.choicesChanged, "${st.trustedKeys} ${st.priorities}")
        // A public (fixed) address is never linked
        val st3 = DeviceStore(); st3.sessionStart = t0
        val p1 = st3.upsert("00:25:df:00:00:01", Kind.BLE, t0).also { it.name = "AXON_CAMERA"; it.randomAddr = false; it.addReading(-60, t0) }
        st3.upsert("00:25:df:00:00:02", Kind.BLE, t0 + 10_000).also { it.name = "AXON_CAMERA"; it.randomAddr = false; it.addReading(-60, t0 + 10_000) }
        check("link: public addresses never linked", DeviceStore.fingerprint(p1) == null && st3.linkRotated(t0 + 60_000).isEmpty())
        // Wi-Fi hotspot with a randomized BSSID
        val st4 = DeviceStore(); st4.sessionStart = t0
        fun hs(mac: String, at: Long, cat: Category = Category.PHONE, nm: String = "Mike's iPhone") = st4.upsert(mac, Kind.WIFI, at).also { it.name = nm; it.category = cat; it.security = "[WPA2-PSK-CCMP][ESS]"; it.randomAddr = true; it.addReading(-50, at) }
        hs("f2:11:22:33:44:55", t0); hs("f2:11:22:33:44:55", t0 + 60_000)
        hs("f2:11:22:33:44:66", t0 + 100_000)
        // mesh / guest network with local BSSIDs passed one after another: separate access points, never chained
        hs("f2:aa:00:00:00:01", t0, Category.NETWORK, "xfinitywifi"); hs("f2:aa:00:00:00:02", t0 + 100_000, Category.NETWORK, "xfinitywifi")
        check("link: hotspot BSSID rotation, mesh APs untouched", st4.linkRotated(t0 + 200_000).size == 1 && st4.devices.size == 3, st4.devices.keys)
    }

    // ---- The Wi-Fi network the phone is joined to is not a stranger's hotspot following you
    run {
        val t1 = t0 + 20 * 60_000
        fun hotspot(mac: String) = Device(mac, Kind.WIFI, t0).also {
            it.name = "AndroidWifi"; it.category = Category.PHONE; it.security = "[ESS]"; it.randomAddr = true
            it.followM = 1500.0; it.addReading(-60, t1); it.presentSince = t0 // next to you for 20 min
        }
        val stranger = hotspot("02:15:b2:00:00:01"); val mine = hotspot("02:15:b2:00:00:02")
        Heuristics.setJoined("02:15:B2:00:00:02", t1) // as Android reports it (upper case): matched case-insensitively
        Heuristics.score(stranger, listOf(stranger, mine), t1); Heuristics.score(mine, listOf(stranger, mine), t1)
        check("joined: a stranger's open hotspot that moves with you is HIGH", stranger.level == Level.HIGH &&
            stranger.flags.any { it.startsWith("Mobile hotspot nearby") } && stranger.flags.any { it.startsWith("Hotspot moving with you") }, "${stranger.score} ${stranger.flags}")
        check("joined: the one you're on drops the nearby/moving points, keeps the open-network fact", mine.level < Level.HIGH &&
            mine.score < stranger.score && "The Wi-Fi network this phone is joined to" in mine.flags && "Open network (no encryption)" in mine.flags &&
            mine.flags.none { it.startsWith("Mobile hotspot nearby") || it.startsWith("Hotspot moving with you") }, "${mine.score} ${mine.flags}")
        // Evil-twin logic still applies to the joined network: a secured copy of its name nearby is still noted
        val twin = Device("00:11:22:33:44:99", Kind.WIFI, t0).also { it.name = "AndroidWifi"; it.security = "[WPA2-PSK-CCMP][ESS]"; it.addReading(-60, t1) }
        Heuristics.score(mine, listOf(mine, twin), t1)
        check("joined: evil-twin check still runs on the joined network", mine.flags.any { it.startsWith("Same name as a secured network") } && mine.level == Level.HIGH, "${mine.score} ${mine.flags}")
        // Left the network (Wi-Fi dropped, or switched to mobile data): for a while it is still the network you were on
        Heuristics.setJoined(null, t1)
        Heuristics.score(mine, listOf(mine), t1 + 3 * 60_000)
        check("joined: 3 min after leaving, still not a stranger's hotspot", mine.level < Level.HIGH &&
            "The Wi-Fi network this phone was joined to until 3 min ago" in mine.flags && mine.flags.none { it.startsWith("Mobile hotspot nearby") || it.startsWith("Hotspot moving with you") }, "${mine.score} ${mine.flags}")
        Heuristics.score(mine, listOf(mine), t1 + 20_000)
        check("joined: just left reads 'moments ago'", "The Wi-Fi network this phone was joined to until moments ago" in mine.flags, "${mine.flags}")
        Heuristics.score(stranger, listOf(stranger, mine), t1 + 3 * 60_000)
        check("joined: the grace is for that one network only", stranger.level == Level.HIGH && stranger.flags.none { it.startsWith("The Wi-Fi network this phone was") }, "${stranger.flags}")
        Heuristics.score(mine, listOf(mine), t1 + Heuristics.JOINED_GRACE_MS)
        check("joined: after the grace the points come back", mine.level == Level.HIGH && mine.flags.none { it.startsWith("The Wi-Fi network this phone") }, "${mine.score} ${mine.flags}")
        // Joining another network does not forget the grace of the one just left
        Heuristics.setJoined("02:15:b2:00:00:02", t1 + 4 * 60_000); Heuristics.setJoined("aa:bb:cc:dd:ee:01", t1 + 5 * 60_000)
        Heuristics.score(mine, listOf(mine), t1 + 6 * 60_000)
        check("joined: switching to another network leaves the old one its grace", "The Wi-Fi network this phone was joined to until 1 min ago" in mine.flags, "${mine.flags}")
        Heuristics.setJoined(null, t1 + 6 * 60_000)
        Heuristics.score(mine, listOf(mine), t1 + 40 * 60_000)
        check("joined: a later leave is the one that counts; long ago -> HIGH again", mine.level == Level.HIGH, "${mine.flags}")
    }

    // ---- LanParser: mDNS + SSDP announcements
    run {
        fun lbl(vararg labels: String): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            for (l in labels) { out.write(l.length); out.write(l.toByteArray()) }
            out.write(0)
            return out.toByteArray()
        }
        fun u16(v: Int) = bytes(v shr 8, v and 0xFF)
        fun rr(name: ByteArray, type: Int, data: ByteArray) = name + u16(type) + u16(0x8001) + bytes(0, 0, 0x11, 0x94) + u16(data.size) + data
        val host = lbl("Johns-MacBook-Pro", "local")
        val svcType = lbl("_airplay", "_tcp", "local")
        val inst = lbl("Living Room TV", "_airplay", "_tcp", "local")
        val txtData = run { val s1 = "model=AppleTV6,2".toByteArray(); val s2 = "deviceid=AA:BB".toByteArray(); bytes(s1.size) + s1 + bytes(s2.size) + s2 }
        val pkt = u16(0) + u16(0x8400) + u16(0) + u16(4) + u16(0) + u16(0) +
            rr(host, 1, bytes(192, 168, 1, 23)) +
            rr(svcType, 12, inst) +
            rr(inst, 33, u16(0) + u16(0) + u16(7000) + host) +
            rr(inst, 16, txtData)
        val m = LanParser.parseMdns(pkt)
        check("mdns: parsed", m != null && m.response)
        check("mdns: host A record", m!!.hosts["Johns-MacBook-Pro"] == "192.168.1.23", m.hosts)
        check("mdns: service instance", m.services.size == 1 && m.services[0].instance == "Living Room TV" && m.services[0].type == "airplay", m.services.map { it.instance + "/" + it.type })
        check("mdns: SRV + TXT", m.services[0].port == 7000 && m.services[0].host == "Johns-MacBook-Pro" && m.services[0].txt["model"] == "AppleTV6,2", m.services[0].txt)
        check("mdns: garbage safe", LanParser.parseMdns(bytes(1, 2, 3)) == null && LanParser.parseMdns(ByteArray(40) { 0xC0.toByte() }) == null)
        // compression pointer: second record's name points at offset of the host name
        val pkt2 = u16(0) + u16(0x8400) + u16(0) + u16(2) + u16(0) + u16(0) + rr(host, 1, bytes(10, 0, 0, 5)) + rr(bytes(0xC0, 12), 28, ByteArray(16).also { it[0] = 0xfe.toByte(); it[1] = 0x80.toByte(); it[15] = 1 })
        val m2 = LanParser.parseMdns(pkt2)
        check("mdns: compression pointer", m2 != null && m2.hosts["Johns-MacBook-Pro"] == "10.0.0.5", m2?.hosts)
        val dir = LanDirectory()
        dir.onMdns("192.168.1.23", m, t0)
        val e = dir.entries["192.168.1.23"]
        check("lan: entry from mDNS", e != null && e.host == "Johns-MacBook-Pro" && "Living Room TV" in e.names && e.model == "AppleTV6,2", e?.what())
        check("lan: owner from hostname", e!!.owner == "Johns", e.owner)
        check("lan: name match", dir.matching("living room tv", t0) === e && dir.matching("Johns MacBook Pro", t0) === e && dir.matching("Kitchen", t0) == null)
        check("lan: generic / stale / ambiguous names don't match", dir.matching("iPhone", t0) == null && dir.matching("living room tv", t0 + 11 * 60_000) == null)
        val dir2 = LanDirectory()
        dir2.onMdns("192.168.1.23", m, t0)
        dir2.onMdns("192.168.1.99", LanParser.parseMdns(u16(0) + u16(0x8400) + u16(0) + u16(1) + u16(0) + u16(0) + rr(svcType, 12, inst))!!, t0) // same friendly name, another device
        check("lan: two entries with one name -> no match", dir2.entries.size == 2 && dir2.matching("living room tv", t0) == null, dir2.entries.keys)
        check("lan: spoofed off-subnet A record makes no entry", run { val d2 = LanDirectory(); d2.onMdns("192.168.1.5", LanParser.parseMdns(pkt2)!!, t0); d2.entries.size == 1 })
        val sonyish = LanParser.parseSsdp("NOTIFY * HTTP/1.1\r\nNT: upnp:rootdevice\r\nNTS: ssdp:alive\r\nSERVER: Panasonic-UPnP/1.0\r\nUSN: uuid:1\r\nX-RINCON-BOOTSEQ: 123\r\n\r\n")!!
        check("ssdp: Panasonic is not a NAS, bootseq is not a name", LanParser.ssdpLabel(sonyish) != "NAS" && sonyish.extra.isEmpty(), LanParser.ssdpLabel(sonyish))
        val ssdp = LanParser.parseSsdp("NOTIFY * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nNT: urn:schemas-upnp-org:device:MediaRenderer:1\r\nNTS: ssdp:alive\r\nSERVER: Linux UPnP/1.0 Sonos/80.1-55014\r\nUSN: uuid:RINCON_1\r\nLOCATION: http://192.168.1.40:1400/xml/device_description.xml\r\n\r\n")
        check("ssdp: parsed", ssdp != null && ssdp.alive && ssdp.nt.contains("MediaRenderer") && LanParser.ssdpLabel(ssdp) == "Sonos speaker", ssdp?.let { LanParser.ssdpLabel(it) })
        check("ssdp: M-SEARCH ignored", LanParser.parseSsdp("M-SEARCH * HTTP/1.1\r\nST: ssdp:all\r\n") == null)
        dir.onSsdp("192.168.1.40", ssdp!!, t0)
        check("lan: entry from SSDP", dir.entries["192.168.1.40"]?.upnpType == "Sonos speaker")
        check("lan: active list", dir.active(t0 + 1000).size == 2 && dir.active(t0 + 11 * 60_000).isEmpty())
    }


    // ---- Security part 1: attack tools, grades, evil twins, following
    run {
        fun w(bssid: String, ssid: String, caps: String = "[WPA2-PSK-CCMP][RSN-PSK-CCMP][ESS]") = Classifier.classifyWifi(bssid, ssid, 2437, caps, null, 5, 20, false, db)
        val pine = w("00:13:37:aa:bb:cc", "Pineapple_BBCC")
        check("threat: Pineapple default (digits match address) + OUI", pine.attackTool && pine.label == "Wi-Fi Pineapple / Hak5 tool" && pine.findings.sumOf { it.points } >= 100, "${pine.label} ${pine.findings}")
        check("threat: Pineapple default digits match without OUI", w("a0:11:22:33:3f:2a", "Pineapple_3F2A").attackTool)
        for (fp in listOf("Pineapple Cafe", "Pineapple WiFi", "PineappleHouse-WiFi", "Pineapple 2024", "Pineapple_Face", "Pineapple House", "Marauders", "Marauders-Guest", "Marauders WiFi", "OMG Cable"))
            check("threat: '$fp' is not a tool", !w("a0:bb:cc:dd:ee:04", fp).attackTool && w("a0:bb:cc:dd:ee:04", fp).findings.none { it.points >= 40 }, w("a0:bb:cc:dd:ee:04", fp).findings)
        check("threat: 'WiFi Pineapple MK7' named", w("a0:bb:cc:dd:ee:05", "WiFi Pineapple MK7").attackTool)
        val pwned = w("aa:bb:cc:dd:ee:01", "pwned", "[ESS]")
        check("threat: deauther 'pwned'", pwned.attackTool && pwned.label == "Wi-Fi deauther (jamming tool)", pwned.label)
        // The Marauder firmware broadcasts no name of its own (portal AP "PORTAL", BLE unnamed), so a "Marauder" name is a 15-pt
        // note (below the 25-pt MEDIUM line), not a tool verdict; the finding still shows in the details and says why.
        for (m in listOf("MarauderAP", "marauder", "Marauder_1a2b", "ESP32 Marauder", "ESP32-Marauder")) {
            val r = w("aa:bb:cc:dd:ee:02", m)
            check("threat: '$m' is a note, not a tool", !r.attackTool && r.label != "ESP32 Marauder (attack tool)" &&
                r.findings.sumOf { it.points } < 25 && r.findings.any { it.points == 15 && it.text.contains("Marauder") && it.text.contains("chosen name") }, "${r.label} ${r.findings}")
        }
        check("threat: 'Marauders' stays the 10-pt mascot note", w("aa:bb:cc:dd:ee:02", "Marauders").findings.any { it.points == 10 && it.text.contains("marauder") })
        check("threat: O.MG", w("aa:bb:cc:dd:ee:03", "O.MG").attackTool)
        val free = w("aa:bb:cc:dd:ee:05", "Free WiFi", "[ESS]")
        check("threat: 'Free WiFi' is only a weak hint", !free.attackTool && free.findings.any { it.points == 10 })
        val flip = Classifier.classifyBle("80:e1:26:00:00:01", false, AdvParser.parse(ad(name("Flipper Kx9ab3"))), db)
        check("threat: Flipper Zero BLE name", flip.attackTool && flip.label == "Flipper Zero", flip.label)
        check("threat: plain 'Flipper' word alone is not", !Classifier.classifyBle("c1:00:00:00:00:01", true, AdvParser.parse(ad(name("Flipper"))), db).attackTool)
        val marBle = Classifier.classifyBle("c1:00:00:00:00:02", true, AdvParser.parse(ad(name("Marauder"))), db)
        check("threat: BLE 'Marauder' is a note, not a tool", !marBle.attackTool && marBle.label != "ESP32 Marauder (attack tool)" && marBle.findings.sumOf { it.points } < 25 && marBle.findings.any { it.points == 15 && it.text.contains("chosen name") }, "${marBle.label} ${marBle.findings}")
        check("threat: BLE Pwnagotchi (35) still counts as a tool", Classifier.classifyBle("c1:00:00:00:00:03", true, AdvParser.parse(ad(name("pwnagotchi"))), db).attackTool)
        check("threat: BLE Hak5 name still counts as a tool", Classifier.classifyBle("c1:00:00:00:00:04", true, AdvParser.parse(ad(name("Hak5 Bash Bunny"))), db).attackTool)
        // grades
        check("grade: WPA3 A, +WPS B", WifiSecurity.grade("[WPA2-SAE-CCMP][RSN-SAE-CCMP][ESS]", false).first == 'A' && WifiSecurity.grade("[RSN-SAE-CCMP][ESS]", true).first == 'B')
        check("grade: WPA3 transition mode (WPA2-PSK still accepted) B, says why; label and rank stay WPA3; not weak",
            listOf("[WPA2-PSK-CCMP][RSN-PSK+SAE-CCMP][ESS]", "[RSN-PSK-SAE-CCMP][ESS]", "[RSN-FT/PSK+PSK+FT/SAE+SAE-CCMP][ESS]").all { caps ->
                val (g, why) = WifiSecurity.grade(caps, false)
                g == 'B' && why.contains("transition") && Heuristics.securityLabel(caps) == "WPA3" && WifiSecurity.rank(caps) == 5 && !WifiSecurity.isWeak(caps, false)
            } && WifiSecurity.grade("[WPA2-PSK-CCMP][RSN-PSK+SAE-CCMP][ESS][WPS]", true).first == 'C' &&
                WifiSecurity.grade("[RSN-SAE-CCMP][RSN-SAE-GCMP-256][ESS]", false).first == 'A' &&
                WifiSecurity.grade("[RSN-SAE-H2E-CCMP][ESS]", false).first == 'A' && WifiSecurity.grade("[RSN-EAP+SAE-CCMP][ESS]", false).first == 'A')
        check("grade: WPA2 B, +WPS C", WifiSecurity.grade("[WPA2-PSK-CCMP][ESS]", false).first == 'B' && WifiSecurity.grade("[WPA2-PSK-CCMP][ESS][WPS]", true).first == 'C')
        check("grade: WPA2 TKIP-only C", WifiSecurity.grade("[WPA2-PSK-TKIP][ESS]", false).first == 'C')
        check("grade: WPA1 C weak, WEP D, open F", WifiSecurity.grade("[WPA-PSK-TKIP][ESS]", false).first == 'C' && WifiSecurity.isWeak("[WPA-PSK-TKIP][ESS]", false) &&
            WifiSecurity.grade("[WEP][ESS]", false).first == 'D' && WifiSecurity.grade("[ESS]", false).first == 'F' && !WifiSecurity.isWeak("[WPA2-PSK-CCMP][ESS]", false))
        check("grade fact present", w("aa:bb:cc:dd:ee:06", "Home").facts["Security grade"]?.startsWith("B") == true, w("aa:bb:cc:dd:ee:06", "Home").facts["Security grade"])
        // evil twin via memory: learned near home on two days
        val home = 33.75 to -84.39
        val mem = SsidMemory()
        val day = 86_400_000L
        mem.touch("HomeNet", "[WPA2-PSK-CCMP][ESS]", "00:11:22:33:44:55", 5, home.first, home.second, t0)
        check("ssid memory: not learned before 10 min", mem.known.isEmpty())
        mem.touch("HomeNet", "[WPA2-PSK-CCMP][ESS]", "00:11:22:33:44:55", 12, home.first, home.second, t0)
        mem.touch("Guest", "[WPA2-PSK-CCMP][ESS]", "00:11:22:33:44:56", 30, home.first, home.second, t0)
        check("ssid memory: learned, generic skipped", mem.known["HomeNet"]?.bestRank == 3 && mem.known["HomeNet"]?.ouis == setOf("00:11:22") && "Guest" !in mem.known)
        check("evil twin: one day only -> nothing yet", mem.findings("HomeNet", "[ESS]", "a4:77:88:99:aa:bb", home.first, home.second).isEmpty())
        mem.touch("HomeNet", "[WPA2-PSK-CCMP][ESS]", "00:11:22:33:44:55", 12, home.first, home.second, t0 + day)
        val twin = mem.findings("HomeNet", "[ESS]", "a4:77:88:99:aa:bb", home.first, home.second)
        check("evil twin: known WPA2 network now open from another block", twin.any { it.points == 45 } && twin.any { it.points == 15 }, twin)
        check("evil twin: same network far away (10 km) -> nothing", mem.findings("HomeNet", "[ESS]", "a4:77:88:99:aa:bb", home.first + 0.09, home.second).isEmpty())
        check("evil twin: no position -> nothing", mem.findings("HomeNet", "[ESS]", "a4:77:88:99:aa:bb", null, null).isEmpty())
        check("evil twin: same network, same block, same security -> nothing", mem.findings("HomeNet", "[WPA2-PSK-CCMP][ESS]", "00:11:22:ff:ff:ff", home.first, home.second).isEmpty())
        check("evil twin: unknown name -> nothing", mem.findings("Other", "[ESS]", "00:11:22:ff:ff:ff", home.first, home.second).isEmpty())
        mem.touch("Caf\u00e9 \ud83d\ude00\ttab\nline", "[ESS]", "00:aa:bb:cc:dd:ee", 20, home.first, home.second, t0)
        val mem2 = SsidMemory(); mem2.load(mem.dump())
        check("ssid memory: round trip incl. tab/newline/emoji", mem2.known["HomeNet"]?.let { it.bestRank == 3 && it.ouis == setOf("00:11:22") && it.days == 2 } == true && mem2.known.containsKey("Caf\u00e9 \ud83d\ude00\ttab\nline") && mem2.known.size == 2, mem2.known.keys)
        mem2.expire(t0 + 62 * day)
        check("ssid memory: expiry", mem2.known.isEmpty() && mem2.dirty)
        Heuristics.ssidMemory = mem; Heuristics.myLat = home.first; Heuristics.myLon = home.second
        val st = DeviceStore(); st.sessionStart = t0
        val ap = st.upsert("a4:77:88:99:aa:bb", Kind.WIFI, t0).also { it.name = "HomeNet"; it.security = "[ESS]"; it.addReading(-60, t0) }
        Heuristics.score(ap, listOf(ap), t0)
        check("evil twin: scored + tagged + alerts", "evil-twin" in ap.secTags && "weak-wifi" in ap.secTags && ap.level >= Level.MEDIUM && Heuristics.wantsAlert(ap), "${ap.secTags} ${ap.score} ${ap.flags}")
        Heuristics.alertLevel = 0
        check("evil twin: no alert at 'critical only'", !Heuristics.wantsAlert(ap))
        Heuristics.alertLevel = 1
        Heuristics.ssidMemory = null; Heuristics.myLat = null; Heuristics.myLon = null
        // open + secured under one name at the same time: noted, no alert by itself
        val sec = st.upsert("00:11:22:33:44:77", Kind.WIFI, t0).also { it.name = "Venue"; it.security = "[WPA2-PSK-CCMP][ESS]"; it.addReading(-60, t0) }
        val opn = st.upsert("00:11:22:33:44:78", Kind.WIFI, t0).also { it.name = "Venue"; it.security = "[ESS]"; it.addReading(-60, t0) }
        Heuristics.score(opn, listOf(sec, opn), t0)
        check("venue portal: noted, tagged weak only, no alert", opn.flags.any { "guest portal" in it } && "evil-twin" !in opn.secTags && !Heuristics.wantsAlert(opn), opn.flags)
        val wps = st.upsert("00:11:22:33:44:66", Kind.WIFI, t0).also { it.name = "Shop"; it.security = "[WPA2-PSK-CCMP][ESS][WPS]"; it.wps = true; it.addReading(-60, t0) }
        Heuristics.score(wps, listOf(wps), t0)
        check("WPS: noted, not weak", wps.flags.any { "WPS" in it } && "weak-wifi" !in wps.secTags && wps.level == Level.LOW, wps.flags)
        // attack tool device alerts at MEDIUM
        val tool = st.upsert("00:13:37:aa:bb:cc", Kind.WIFI, t0).also { it.name = "Pineapple_BBCC"; it.security = "[ESS]"; it.addReading(-60, t0)
            val c = w(it.id, it.name, it.security); it.findings = c.findings; it.attackTool = c.attackTool; it.category = c.category; it.label = c.label }
        Heuristics.score(tool, listOf(tool), t0)
        check("attack tool: HIGH + tagged + alert", "attack-tool" in tool.secTags && tool.level == Level.HIGH && Heuristics.wantsAlert(tool), "${tool.score} ${tool.secTags}")
        // following: only repeated appearances far apart; riding along is not enough; crowds never
        fun ble(mac: String, cat: Category, label: String = "", f: Double = 0.0, n: Int = 1, spread: Double = 0.0) =
            st.upsert(mac, Kind.BLE, t0).also { it.category = cat; it.label = label; it.addReading(-70, t0); it.followM = f; it.sightings = n; it.sightSpreadM = spread }
        val fol = ble("d1:00:00:00:00:01", Category.PHONE, n = 3, spread = 2500.0)
        Heuristics.score(fol, listOf(fol), t0)
        check("following: 3 sightings 2.5 km apart -> tagged, MEDIUM, alert", "following" in fol.secTags && fol.level >= Level.MEDIUM && Heuristics.wantsAlert(fol), "${fol.score} ${fol.flags}")
        check("following text says km, not \"k m\"", fol.flags.any { "2.5 km apart" in it } && fol.flags.none { "k m" in it }, fol.flags)
        check("fmtDistUnit", fmtDistUnit(350.0) == "350 m" && fmtDistUnit(1500.0) == "1.5 km" && fmtDistUnit(4.2) == "4.2 m")
        check("fmtDistRange under 1 km", fmtDistRange(300.0, 400.0) == "300–400 m" && fmtDistRange(4.2, 9.9) == "4.2–9.9 m", fmtDistRange(300.0, 400.0))
        check("fmtDistRange past 1 km says km, not \"1.1k–1.3k\"", fmtDistRange(1100.0, 1300.0) == "1.1–1.3 km", fmtDistRange(1100.0, 1300.0))
        check("fmtDistRange straddling 1 km keeps both units", fmtDistRange(900.0, 1200.0) == "900 m–1.2 km", fmtDistRange(900.0, 1200.0))
        check("fmtDistRange edges", fmtDistRange(999.0, 1000.0) == "999 m–1.0 km" && fmtDistRange(1000.0, 1000.0) == "1.0–1.0 km", fmtDistRange(999.0, 1000.0))
        check("fmtDistRange never leaves a bare k", listOf(fmtDistRange(1100.0, 1300.0), fmtDistRange(900.0, 1200.0), fmtDistRange(2500.0, 4000.0)).none { Regex("\\dk\\b").containsMatchIn(it) })
        val unknown = ble("d1:00:00:00:00:05", Category.NETWORK, "Unknown BLE device", n = 4, spread = 5000.0)
        Heuristics.score(unknown, listOf(unknown), t0)
        check("following: unknown BLE device counts", "following" in unknown.secTags, unknown.flags)
        val pass = ble("d1:00:00:00:00:02", Category.WEARABLE, f = 2100.0)
        Heuristics.score(pass, listOf(pass), t0)
        check("following: passenger at 2.1 km -> noted, no tag, no alert", "following" !in pass.secTags && !Heuristics.wantsAlert(pass) && pass.flags.any { "moved with you" in it }, "${pass.score} ${pass.flags}")
        val commuters = (1..6).map { ble("d2:00:00:00:00:0$it", Category.PHONE, f = 3000.0, n = 3, spread = 2000.0) }
        for (c in commuters) Heuristics.score(c, commuters, t0)
        check("following: 6 commuters on a train -> no tags", commuters.none { "following" in it.secTags } && commuters.none { Heuristics.wantsAlert(it) }, commuters[0].flags)
        val beacon = ble("d1:00:00:00:00:03", Category.NETWORK, "Eddystone beacon", f = 2500.0, n = 3, spread = 2500.0)
        Heuristics.score(beacon, listOf(beacon), t0)
        check("following: beacons/APs never count", "following" !in beacon.secTags)
        val once = ble("d1:00:00:00:00:04", Category.PHONE, n = 2, spread = 2500.0)
        Heuristics.score(once, listOf(once), t0)
        check("following: two sightings is not enough", "following" !in once.secTags && !Heuristics.wantsAlert(once), once.flags)
        // search + mode
        val v = Snapshot.view(tool, Env.OPEN, t0, null, null)
        check("sec: search + SECURITY chip", DeviceFilter.matches(tool, "sec:attack") && DeviceFilter.matches(tool, "sec:") && !DeviceFilter.matches(tool, "sec:follow") &&
            DeviceFilter.matchesView(v, "sec:attack") && !DeviceFilter.matchesView(v, "sec:follow") && DeviceFilter.matchesView(v, "cat:net pineapple") &&
            Mode.SECURITY.matches(v) && !Mode.SECURITY.matches(Snapshot.view(wps, Env.OPEN, t0, null, null)))
    }


    // ---- Security part 2: places baseline, disruption watch, BLE spam, report
    run {
        val day = 86_400_000L
        val pl = Places()
        val home0 = pl.add("  Home  ", 33.75, -84.39)
        check("places: at/not at, name normalized", pl.at(33.7505, -84.39) === home0 && pl.at(33.76, -84.39) == null && pl.at(null, null) == null && home0.name == "Home")
        val home = pl.add("Home", 33.75, -84.39); check("places: same name replaces", pl.places.size == 1 && pl.places[0] === home)
        fun dev(mac: String, cat: Category = Category.CAMERA_IOT, name: String = "", random: Boolean = false, since: Long = t0 - 10 * 60_000, rssi: Int = -60) =
            Device(mac, Kind.BLE, since).also { it.name = name; it.category = cat; it.randomAddr = random; it.vendor = "Acme"; it.presentSince = since; it.addReading(rssi, t0) }
        val cam = dev("00:aa:bb:cc:dd:01")
        val visitor = dev("4a:aa:bb:cc:dd:02", Category.PHONE, random = true)
        val named = dev("4a:aa:bb:cc:dd:03", Category.WEARABLE, "Sarah's AirPods", random = true)
        val phone = dev("00:aa:bb:cc:dd:04", Category.PHONE)
        check("places: only fixed gear with a fixed address is eligible", Places.identity(cam) == "BLE:00:aa:bb:cc:dd:01" && Places.identity(visitor) == null && Places.identity(named) == null && Places.identity(phone) == null)
        // Three local days, 30+ minutes each: learning, nothing is "new"
        var t = t0
        var alerts = 0
        for (d in 0 until 3) for (m in 0 until 31) { t = t0 + d * day + m * 60_000; alerts += pl.learn(pl.at(33.75, -84.39), listOf(cam, named, phone), t).size }
        check("places: learning days give no alerts", alerts == 0 && home.learned && home.known.size == 1 && home.days == 3, "${home.days} ${home.known.keys}")
        // Short visit (10 min) on day 4 does not count as a day but still learns
        // Day 4: a new fixed device appears, present 5 min, strong -> new here; weak neighbour gear and phones never
        t = t0 + 3 * day + 61_000
        val hub = dev("00:aa:bb:cc:dd:09", since = t - 5 * 60_000)
        val weak = dev("00:aa:bb:cc:dd:0a", since = t - 5 * 60_000, rssi = -88)
        val fresh = pl.learn(pl.at(33.75, -84.39), listOf(cam, named, visitor, hub, weak, phone), t)
        check("places: new fixed device flagged", fresh == listOf(hub) && hub.placeNote.startsWith("Never seen at Home") && hub.newAtPlace && cam.placeNote.isEmpty() && visitor.placeNote.isEmpty() && weak.placeNote.isEmpty(), "${fresh.size} ${hub.placeNote} ${weak.placeNote}")
        val again = pl.learn(pl.at(33.75, -84.39), listOf(hub), t + 61_000)
        check("places: not flagged twice, note kept for the session", again.isEmpty() && hub.placeNote.startsWith("Never seen"))
        pl.learn(null, listOf(hub, cam), t + 122_000)
        check("places: leaving keeps the 'new here' note", hub.placeNote.startsWith("Never seen"))
        val passer = dev("00:aa:bb:cc:dd:10", since = t + 180_000 - 30_000)
        check("places: passer-by (present < 3 min) ignored", pl.learn(pl.at(33.75, -84.39), listOf(passer), t + 182_000).isEmpty() && passer.placeNote.isEmpty())
        Heuristics.score(hub, listOf(hub), t)
        check("places: new-here scores MEDIUM + alerts", "new-here" in hub.secTags && hub.level >= Level.MEDIUM && Heuristics.wantsAlert(hub), "${hub.score}")
        val pl2 = Places(); pl2.load(pl.dump())
        check("places: round trip", pl2.places.size == 1 && pl2.places[0].name == "Home" && pl2.places[0].known.keys == home.known.keys && pl2.places[0].days == home.days && pl2.places[0].minutesToday == home.minutesToday)
        pl.remove("home")
        check("places: remove (case-insensitive)", pl.places.isEmpty() && pl.dirty)

        val dw = DisruptionWatch()
        var n: String? = null
        for (i in 0 until 6) n = dw.onScan(8, 3, 0.3, t0 + i * 8_000)
        check("disruption: steady networks -> nothing", n == null)
        n = dw.onScan(0, 3, 0.3, t0 + 48_000); val n2 = dw.onScan(0, 3, 0.3, t0 + 70_000)
        check("disruption: two fresh empty scans while still -> event once", n == null && n2 != null && n2.contains("8 nearby"), n2)
        check("disruption: no repeat within 10 min", dw.onScan(0, 3, 0.3, t0 + 100_000) == null)
        val dw2 = DisruptionWatch()
        for (i in 0 until 6) dw2.onScan(8, 3, 1.4, t0 + i * 8_000)
        check("disruption: walking (lift, basement) -> nothing", dw2.onScan(0, 3, 1.4, t0 + 48_000) == null && dw2.onScan(0, 3, 1.4, t0 + 70_000) == null)
        val dw3 = DisruptionWatch()
        for (i in 0 until 6) dw3.onScan(8, 3, 0.0, t0 + i * 8_000)
        check("disruption: Bluetooth also silent (shielding) -> nothing", dw3.onScan(0, 0, 0.0, t0 + 48_000) == null && dw3.onScan(0, 0, 0.0, t0 + 70_000) == null)
        val dw4 = DisruptionWatch()
        for (i in 0 until 6) dw4.onScan(8, 3, 0.0, t0 + i * 8_000)
        dw4.onScan(0, 3, 0.0, t0 + 48_000); dw4.skipped()
        check("disruption: a stale read in between resets the evidence", dw4.onScan(0, 3, 0.0, t0 + 70_000) == null)
        val dw5 = DisruptionWatch()
        check("disruption: 3 connection drops in 10 min -> event", dw5.onConnectionLost(0.0, t0) == null && dw5.onConnectionLost(0.0, t0 + 60_000) == null && dw5.onConnectionLost(0.0, t0 + 120_000) != null)
        check("disruption: drops while moving ignored", DisruptionWatch().let { it.onConnectionLost(1.0, t0) == null && it.onConnectionLost(1.0, t0) == null && it.onConnectionLost(1.0, t0) == null })

        val bs = BleSpamWatch()
        val popup = AdvParser.parse(ad(mfr(0x004C, 0x07, 0x19, 0x01, 0x0E, 0x20, 0x55)))
        check("spam: pop-up kinds", bs.isPopupKind(popup) && bs.isPopupKind(AdvParser.parse(ad(mfr(0x004C, 0x0F, 0x05, 0x01)))) && bs.isPopupKind(AdvParser.parse(ad(svcData(0xFE2C, 0x2C, 0xFE, 0x13)))) &&
            !bs.isPopupKind(AdvParser.parse(ad(mfr(0x004C, 0x10, 0x05, 0x01)))) && !bs.isPopupKind(AdvParser.parse(ad(svcData(0xFE2C, 0, 1, 2, 3, 4, 5, 6)))))
        val st = DeviceStore(); st.sessionStart = t0
        // 20 one-shot packets within 4 s: each device heard exactly once
        for (i in 0 until 20) { val d = st.upsert("5e:00:00:00:00:${"%02x".format(i)}", Kind.BLE, t0 + i * 200); d.addReading(-70 + i % 5, t0 + i * 200); bs.onNewPopupDevice(d.key, -70 + i % 5, t0 + i * 200) }
        check("spam: nothing before the one-shot check (5 s)", bs.check(t0 + 4_000) { st.devices[it] } == null && !bs.flooding)
        val ev = bs.check(t0 + 9_000) { st.devices[it] }
        check("spam: one-shot flood -> event with strongest signal", ev != null && ev.contains("20 one-shot") && ev.contains("-66 dBm") && bs.flooding, ev)
        check("spam: no second event for 5 min", bs.check(t0 + 12_000) { st.devices[it] } == null)
        // 20 real earbuds that keep advertising: not a flood
        val bs2 = BleSpamWatch(); val st2 = DeviceStore(); st2.sessionStart = t0
        for (i in 0 until 20) { val d = st2.upsert("5f:00:00:00:00:${"%02x".format(i)}", Kind.BLE, t0 + i * 200); d.addReading(-60, t0 + i * 200); bs2.onNewPopupDevice(d.key, -60, t0 + i * 200) }
        for (i in 0 until 20) for (k in 1..5) st2.devices["BLE:5f:00:00:00:00:${"%02x".format(i)}"]!!.addReading(-60, t0 + i * 200 + k * 1500)
        check("spam: 20 real earbuds (still advertising) are not a flood", bs2.check(t0 + 9_000) { st2.devices[it] } == null && !bs2.flooding)
        val bs3 = BleSpamWatch(); bs3.quietUntil = t0 + 30_000
        for (i in 0 until 20) bs3.onNewPopupDevice("x$i", -60, t0 + i * 200)
        check("spam: first 30 s after a scan start ignored", bs3.check(t0 + 9_000) { null } == null)

        val log = SecurityLog()
        log.add("BLE-SPAM", "x", t0, 1.0, 2.0); log.add("WIFI-DISRUPT", "y", t0 + 1, null, null)
        val view = Snapshot.view(hub, Env.INDOOR, t, null, null)
        val rep = Exporter.securityReport(t, log.snapshot, listOf(view), t0, 33.75 to -84.39)
        check("report: events + flagged device", rep.contains("== Events (2) ==") && rep.contains("WIFI-DISRUPT  y") && rep.contains("@ 1.00000, 2.00000") && rep.contains("new-here") && rep.contains("Never seen at Home"), rep.take(400))
    }

    // ---- Trip report (v3.1): plain words from what the session kept, "unknown" where it cannot tell
    run {
        val od = Odometer()
        check("odometer: nothing before a fix", od.distanceOrNull == null)
        od.add(33.9212, -84.8410, 5.0)
        for (k in 0 until 50) od.add(33.9212 + (k % 3) * 0.00002, -84.8410, 5.0) // ~2 m jitter while standing still
        check("odometer: standing still adds nothing", od.metres == 0.0 && od.distanceOrNull == 0.0, od.metres)
        var la = 33.9212
        for (k in 0 until 100) { la += 0.0001; od.add(la, -84.8410, 8.0) } // 100 steps of ~11 m north
        check("odometer: a 1.1 km walk adds up", od.metres > 1050 && od.metres < 1150, od.metres)
        val before = od.metres
        od.add(la + 0.01, -84.8410, 150.0) // a 1 km jump with a 150 m error circle: not trusted
        check("odometer: a rough fix is ignored", od.metres == before, od.metres)
        od.reset()
        check("odometer: reset -> unknown again", od.distanceOrNull == null)

        val t = 1_700_000_000_000L
        fun row(title: String, cat: Category, kind: Kind = Kind.BLE, sightings: Int = 1, score: Int = 0, tags: List<String> = emptyList(),
                follow: Double = 0.0, days: Int = 0, grade: Char? = null, tracker: Boolean = false, place: String = "", spread: Double = 0.0,
                yours: Boolean = false, fixed: Boolean = false) =
            Trip.Row(title, kind, cat, sightings, score, tags, follow, days, grade, place, tracker, spread, yours, fixed)
        val rows = listOf(
            row("Sarah's iPhone", Category.PHONE), row("Galaxy Buds2", Category.WEARABLE, days = 3),
            row("AirTag", Category.TRACKER, score = 55, sightings = 3, spread = 2100.0, tags = listOf("following"), follow = 0.0, tracker = true),
            row("Tile", Category.TRACKER, days = 1, tracker = true),
            row("HomeNet", Category.NETWORK, Kind.WIFI, days = 4, grade = 'A', fixed = true), row("xfinitywifi", Category.NETWORK, Kind.WIFI, days = 1, grade = 'F', fixed = true),
            row("Linksys", Category.NETWORK, Kind.WIFI, days = -1, grade = 'D', fixed = true),
            row("ESP32 Marauder", Category.NETWORK, Kind.WIFI, score = 60, tags = listOf("attack-tool"), days = 1, grade = 'F', fixed = true),
            row("Ring Doorbell", Category.CAMERA_IOT, sightings = 3, days = 2, place = "Never seen at Home before", tags = listOf("new-here"), fixed = true),
            row("Hue Bridge", Category.CAMERA_IOT, days = 2, place = "Usual here; also known from Work", fixed = true),
            row("Toyota", Category.VEHICLE, follow = 2100.0),
            row("My Pixel Watch", Category.WEARABLE, follow = 3400.0, yours = true),
        )
        val log = SecurityLog(); log.add("BLE-SPAM", "flood", t + 60_000, null, null); log.add("BLE-SPAM", "flood", t + 120_000, null, null)
        val cams = listOf(Trip.Camera("Flock Safety ALPR", t + 10 * 60_000, 102.0), Trip.Camera("Flock Safety ALPR", t + 20 * 60_000, 1200.0))
        val inp = Trip.Input(t, t + 51 * 60_000, 3400.0, rows, log.snapshot, cams, listOf(Trip.Stop("Home", 20)))
        val rep = Trip.build(inp)
        val txt = rep.text
        check("trip: header with duration and distance", txt.contains("(51 min)") && txt.contains("Distance: about 3.4 km by GPS"), txt.lines().take(2))
        check("trip: places line", txt.contains("Places: Home 20 min"))
        check("trip: device counts by category", txt.contains("Devices: 12 heard") && txt.contains("networks & other 4") && txt.contains("trackers 2"), txt)
        check("trip: today / known / can't tell, honestly", txt.contains("3 first heard today, 4 known from earlier days; 4 use random addresses, 1 were heard too briefly to check, so AirScope can't tell"), txt)
        check("trip: came back", txt.contains("Came back after a 3+ min gap: AirTag (3×), Ring Doorbell (3×)"), txt)
        check("trip: followed you = appeared across places, not the current stretch", txt.contains("Followed you: 1 device") && txt.contains("AirTag · TRACK · appeared 3× up to 2.1 km apart · score 55") && !txt.contains("with you for 0 m"), txt)
        check("trip: trackers heard; the following one is not called 'moved with you for 0 m'", txt.contains("Trackers heard: 2 (AirTag, Tile)") && !txt.contains("None of them moved"), txt)
        check("trip: your own gear is not 'moved with you'", !txt.contains("Pixel Watch"), txt)
        check("trip: security section counts and lists, 'Usual here' gear is not new", txt.contains("Security: 4 findings") && txt.contains("Attack / audit tool: ESP32 Marauder (score 60)") &&
            txt.contains("New at a marked place: Ring Doorbell · Never seen at Home before") && !txt.contains("Hue Bridge") && txt.contains("Bluetooth pairing spam ×2"), txt)
        check("trip: access points by grade, weak is not only WEP", txt.contains("Wi-Fi access points: 4 · grades A 1, D 1, F 2") && txt.contains("2 open, 1 weak (WEP, old WPA, or WPS on): don't"), txt)
        check("trip: camera alerts with time and distance, not 'passed'", txt.contains("Mapped cameras alerted: 2 (ahead or nearby") && txt.contains("Flock Safety ALPR · 102 m") && txt.contains("· 1.2 km") && !txt.contains("passed"), txt)
        check("trip: headline", rep.headline == "51 min · 3.4 km · 12 devices · 1 followed you · 2 camera alerts · 4 security findings", rep.headline)
        check("trip: minutes", rep.minutes == 51 && !rep.live)
        check("trip: nothing is called certain", txt.endsWith("\"unknown\" means AirScope could not tell."))

        // A tracker that rides along without a gap never gets the "following" tag (that needs 3 far-apart appearances), but it is the thing to say
        val rider = Trip.build(Trip.Input(t, t + 20 * 60_000, 5000.0, listOf(row("AirTag", Category.TRACKER, score = 35, follow = 5000.0, tracker = true)), emptyList(), emptyList(), emptyList()))
        check("trip: a tracker riding along 5 km is reported, not 'none stayed with you'", rider.text.contains("AirTag moved with you for 5.0 km · score 35: if it isn't yours, look for it") &&
            rider.text.contains("see the tracker line below") && !rider.text.contains("None of them") && rider.headline.contains("1 tracker moved with you"), rider.text + rider.headline)
        val short = Trip.build(Trip.Input(t, t + 9 * 60_000, 600.0, listOf(row("HomeNet", Category.NETWORK, Kind.WIFI, days = 4, grade = 'A', fixed = true)), emptyList(), emptyList(), emptyList()))
        check("trip: under 2 km the report says it is too short to judge following, not 'nothing followed you'",
            short.text.contains("Followed you: too short a trip to judge") && short.headline.contains("too short to judge following") && !short.text.contains("Followed you: nothing."), short.text + short.headline)
        val quiet = Trip.build(Trip.Input(t, t + 3 * 60_000, null, listOf(row("HomeNet", Category.NETWORK, Kind.WIFI, days = 4, grade = 'A', fixed = true), row("Tile", Category.TRACKER, tracker = true)), emptyList(), emptyList(), emptyList()))
        check("trip: no GPS -> distance, following and cameras unknown", quiet.text.contains("Distance: unknown (no precise GPS fix") && quiet.text.contains("Followed you: unknown.") &&
            quiet.text.contains("Mapped cameras: no alert (no GPS fix") && !quiet.text.contains("None of them") && quiet.headline == "3 min · 2 devices · following unknown (no GPS)", quiet.text + quiet.headline)
        val clear = Trip.build(Trip.Input(t, t + 3 * 60_000, 2800.0, listOf(row("HomeNet", Category.NETWORK, Kind.WIFI, days = 4, grade = 'A', fixed = true)), emptyList(), emptyList(), emptyList(), cameraAlerts = false))
        check("trip: quiet trip, camera alerts off", clear.text.contains("Followed you: nothing.") && clear.text.contains("Security: nothing to report.") && clear.text.contains("Mapped cameras: alerts were off") &&
            clear.headline == "3 min · 2.8 km · 1 device · nothing followed you", clear.headline)
        val noMap = Trip.build(Trip.Input(t, t + 3 * 60_000, 800.0, listOf(row("HomeNet", Category.NETWORK, Kind.WIFI, days = 4, grade = 'A', fixed = true)), emptyList(), emptyList(), emptyList(), cameraMap = false))
        check("trip: camera map never loaded -> cameras unknown, not 'no alert'", noMap.text.contains("Mapped cameras: unknown (no camera map data was available, not even a saved copy") && !noMap.text.contains("within range of your track"), noMap.text)
        val noMapLive = Trip.build(Trip.Input(t, t + 60_000, 100.0, emptyList(), emptyList(), emptyList(), emptyList(), live = true, cameraMap = false))
        check("trip: live report with no map data yet says 'yet'", noMapLive.text.contains("Mapped cameras: unknown (no camera map data yet"), noMapLive.text)
        val noMapNoGps = Trip.build(Trip.Input(t, t + 3 * 60_000, null, listOf(row("HomeNet", Category.NETWORK, Kind.WIFI, days = 4, grade = 'A', fixed = true)), emptyList(), emptyList(), emptyList(), cameraMap = false))
        check("trip: no GPS wording wins over no map", noMapNoGps.text.contains("Mapped cameras: no alert (no GPS fix"), noMapNoGps.text)
        val noMapOff = Trip.build(Trip.Input(t, t + 3 * 60_000, 800.0, emptyList(), emptyList(), emptyList(), emptyList(), cameraAlerts = false, cameraMap = false))
        check("trip: alerts-off wording wins over no map", noMapOff.text.contains("Mapped cameras: alerts were off"), noMapOff.text)
        val crowd = (1..6).map { row("Phone $it", Category.PHONE, follow = 2500.0) }
        val bus = Trip.build(Trip.Input(t, t + 30 * 60_000, 50.0, crowd, emptyList(), emptyList(), emptyList(), live = true))
        check("trip: a crowd moving with you is not following", bus.text.contains("6 devices moved with you at once (a bus, train or group), which is not following") && bus.text.contains("Distance: you stayed put"), bus.text)
        check("trip: live report says so far", bus.live && bus.text.startsWith("Trip so far · ") && !bus.text.contains("earlier days"))
        val two = Trip.build(Trip.Input(t, t + 30 * 60_000, 9000.0, crowd.take(2) + row("Nest Cam", Category.CAMERA_IOT, follow = 9000.0, fixed = true), emptyList(), emptyList(), emptyList()))
        check("trip: a couple of passengers are named; fixed gear never 'moves with you'", two.text.contains("2 devices moved with you (Phone 1, Phone 2): a passenger's or your own") && !two.text.contains("Nest Cam"), two.text)
        val oneOpen = Trip.build(Trip.Input(t, t + 3 * 60_000, 800.0, listOf(row("xfinitywifi", Category.NETWORK, Kind.WIFI, days = 1, grade = 'F', fixed = true)), emptyList(), emptyList(), emptyList()))
        check("trip: one open network reads without a '0 weak'", oneOpen.text.contains("  1 open: don't send") && oneOpen.text.contains("networks & other 1"), oneOpen.text)
        check("trip: heard count survives a capped row list", Trip.headline(Trip.Input(t, t + 60_000, null, crowd, emptyList(), emptyList(), emptyList(), heard = 2500)).contains("2500 devices"))
        check("trip: worth it = something heard or a minute", !Trip.worthIt(Trip.Input(t, t + 30_000, null, emptyList(), emptyList(), emptyList(), emptyList())) &&
            Trip.worthIt(Trip.Input(t, t + 61_000, null, emptyList(), emptyList(), emptyList(), emptyList())) && Trip.worthIt(Trip.Input(t, t + 1000, null, crowd, emptyList(), emptyList(), emptyList())))
        check("trip: durations", Trip.duration(30_000) == "under a minute" && Trip.duration(59 * 60_000) == "59 min" && Trip.duration(120 * 60_000) == "2 h" && Trip.duration(135 * 60_000) == "2 h 15 min")
    }

    // ---- status line: one honest sentence at the top of the screen
    run {
        fun item(cat: Category, kind: Kind = Kind.BLE, level: Level = Level.LOW, tags: List<String> = emptyList(), follow: Double = 0.0,
                 dist: Double = 20.0, yours: Boolean = false, inRadius: Boolean = true, hotspot: Boolean = false, tracker: Boolean = false, camera: Boolean = kind == Kind.MAP) =
            StatusLine.Item(kind, cat, level, tags, follow, dist, yours, inRadius, hotspot, tracker, camera)
        fun facts(items: List<StatusLine.Item>, env: Env = Env.INDOOR, fix: Boolean = true, place: String? = null, moved: Double? = 5000.0, scanning: Boolean = true, known: Boolean = true) =
            StatusLine.Facts(scanning, items, env, fix, place, moved, known)
        val phones = (1..4).map { item(Category.PHONE) }
        val idle = StatusLine.build(facts(phones, scanning = false))
        check("status: idle says it is not listening", idle.text == StatusLine.idle().text && idle.text.startsWith("Not listening") && idle.tone == StatusLine.Tone.CALM, idle.text)
        val empty = StatusLine.build(facts(emptyList(), moved = null, fix = false, known = false))
        check("status: nothing heard yet, no setting claimed without a fix", empty.text == "Listening: nothing heard yet.", empty.text)
        val quiet = StatusLine.build(facts(phones))
        check("status: quiet indoors, nothing flagged", quiet.text == "Indoors, quiet: 4 devices; nothing flagged as following you." && quiet.tone == StatusLine.Tone.CALM, quiet.text)
        val young = StatusLine.build(facts(phones, moved = 1200.0))
        check("status: under 2 km covered the all-clear says so far (the engine needs 3 sightings 1.5 km apart)", young.text.endsWith("nothing following you so far."), young.text)
        val noGps = StatusLine.build(facts(phones, fix = false, moved = null, known = false))
        check("status: no GPS = no setting claimed and following can't be judged", noGps.text == "Listening, quiet: 4 devices; no GPS, so following can't be judged.", noGps.text)
        val manual = StatusLine.build(facts(phones, env = Env.CAR, known = false))
        check("status: a hand-picked distance model is not announced as a setting", manual.text.startsWith("Listening, quiet"), manual.text)
        val one = StatusLine.build(facts(listOf(item(Category.PHONE)), env = Env.OPEN))
        check("status: singular device", one.text == "Outside, quiet: 1 device; nothing flagged as following you.", one.text)
        val busy = (1..23).map { item(Category.PHONE) }
        val cams = listOf(item(Category.POLICE, Kind.MAP, dist = 120.0), item(Category.POLICE, Kind.MAP, dist = 480.0), item(Category.POLICE, Kind.MAP, dist = 2500.0))
        val road = StatusLine.build(facts(busy + cams, env = Env.CAR))
        check("status: on the road counts mapped cameras within 500 m, not mapped rows as devices",
            road.text == "On the road, busy: 23 devices; 2 cameras within 500 m; nothing flagged as following you." && road.tone == StatusLine.Tone.WATCH, road.text)
        val oneCam = StatusLine.build(facts(busy + cams.take(1), env = Env.CAR))
        check("status: a single camera", oneCam.text.contains("a camera within 500 m"), oneCam.text)
        val shots = StatusLine.build(facts(busy + item(Category.POLICE, Kind.MAP, dist = 100.0, camera = false), env = Env.CAR))
        check("status: a mapped gunshot detector is not called a camera", !shots.text.contains("camera") && shots.tone == StatusLine.Tone.CALM, shots.text)
        val emptyCam = StatusLine.build(facts(cams.take(1), env = Env.CAR))
        check("status: nothing heard yet still mentions a camera", emptyCam.text == "On the road: nothing heard yet; a camera within 500 m." && emptyCam.tone == StatusLine.Tone.WATCH, emptyCam.text)
        val crowd = (1..45).map { item(Category.PHONE) }
        val home = StatusLine.build(facts(crowd, place = "Home"))
        check("status: a marked place names itself; 40+ is crowded", home.text == "At Home, crowded: 45 devices; nothing flagged as following you.", home.text)
        val follow = StatusLine.build(facts(phones + item(Category.PHONE, tags = listOf("following"))))
        check("status: following is red and replaces the all-clear", follow.text == "Indoors, quiet: 5 devices; one device is following you." && follow.tone == StatusLine.Tone.ALERT, follow.text)
        val yours = StatusLine.build(facts(phones + item(Category.TRACKER, follow = 3000.0, yours = true, tracker = true) + item(Category.NETWORK, Kind.WIFI, yours = true, hotspot = true), env = Env.CAR))
        check("status: your own tracker and hotspot never alert", yours.text.endsWith("nothing flagged as following you.") && yours.tone == StatusLine.Tone.CALM, yours.text)
        val tool = StatusLine.build(facts(phones + item(Category.NETWORK, Kind.WIFI, Level.HIGH, listOf("attack-tool")) + item(Category.NETWORK, Kind.WIFI, Level.HIGH, listOf("evil-twin")) + item(Category.PHONE, tags = listOf("following"))))
        check("status: two alerts shown, worst first, the rest counted", tool.text == "Indoors, quiet: 7 devices; one device is following you; an attack tool is in range and 1 more." && tool.tone == StatusLine.Tone.ALERT, tool.text)
        val rider = StatusLine.build(facts(phones + item(Category.TRACKER, follow = 1500.0, tracker = true), env = Env.CAR))
        check("status: a tracker riding along is amber with its distance", rider.text == "On the road, quiet: 5 devices; a tracker has ridden along for 1.5 km." && rider.tone == StatusLine.Tone.WATCH, rider.text)
        val nearOwner = StatusLine.build(facts(phones + item(Category.TRACKER, follow = 9000.0, tracker = false), env = Env.CAR))
        check("status: an Apple device near its owner (a passenger's) is not a tracker riding along", nearOwner.text.endsWith("nothing flagged as following you.") && nearOwner.tone == StatusLine.Tone.CALM, nearOwner.text)
        val near = StatusLine.build(facts(phones + item(Category.TRACKER, follow = 200.0, tracker = true)))
        check("status: a tracker that has not ridden 400 m is not mentioned", near.text.endsWith("nothing flagged as following you."), near.text)
        val hot = StatusLine.build(facts(phones + item(Category.NETWORK, Kind.WIFI, Level.MEDIUM, hotspot = true), env = Env.CAR))
        check("status: a hotspot moving with you", hot.text.contains("a hotspot is moving with you") && hot.tone == StatusLine.Tone.WATCH, hot.text)
        val out = StatusLine.build(facts(phones + (1..30).map { item(Category.PHONE, inRadius = false) }))
        check("status: devices outside the scan radius are not counted", out.text.startsWith("Indoors, quiet: 4 devices"), out.text)
        val both = StatusLine.build(facts(busy + cams.take(1) + item(Category.PHONE, tags = listOf("following")), env = Env.CAR))
        check("status: an alert plus a camera, no all-clear", both.text == "On the road, busy: 24 devices; one device is following you; a camera within 500 m." && both.tone == StatusLine.Tone.ALERT, both.text)
    }

    // ---- v3.3.4: the web HUD repeats the phone's sentence; one Snapshot -> Line mapping shared by screen and HUD
    run {
        val t = 1_700_000_000_000L
        fun dev(id: String, kind: Kind = Kind.BLE, rssi: Int = -60, name: String = ""): Device =
            Device(id, kind, t).apply { if (name.isNotEmpty()) this.name = name; addReading(rssi, t); addReading(rssi, t + 1000) }
        val mine = dev("aa:00:00:00:00:01").apply { trusted = true }
        val ignored = dev("aa:00:00:00:00:02").apply { priority = -1 }
        val stranger = dev("aa:00:00:00:00:03")
        val cam = AlprHit(Alpr(1, 0.0, 0.0, "ALPR", "Flock Safety", null, null), 200.0, 0.0)
        val shot = AlprHit(Alpr(2, 0.0, 0.0, "gunshot_detector", null, null, null), 150.0, 0.0)
        val views = listOf(mine, ignored, stranger).map { Snapshot.view(it, Env.OPEN, t + 1000, 33.92, -84.84) } + Snapshot.alprView(cam, t + 1000) + Snapshot.alprView(shot, t + 1000)
        val snap = Snapshot(t, true, null, views, emptyList(), Env.OPEN, "", "", 1, 33.92, -84.84, 5.0, null, 0)
        val line = StatusLine.fromSnapshot(snap, null, 5000.0, settingKnown = true)
        check("hud voice: own and ignored gear still count as devices, a gunshot detector is not a camera", line.text == "Outside, quiet: 3 devices; a camera within 500 m; nothing flagged as following you.", line.text)
        check("hud voice: tone follows the camera", line.tone == StatusLine.Tone.WATCH)
        val atHome = StatusLine.fromSnapshot(snap, "Home", null, settingKnown = false)
        check("hud voice: a marked place names itself, moved=null keeps 'so far'", atHome.text.startsWith("At Home, quiet: 3 devices;"), atHome.text)
        val idle = StatusLine.fromSnapshot(Snapshot(t, false, null, views, emptyList(), Env.OPEN, "", "", 1, null, null, 0.0, null, 0), null, null, false)
        check("hud voice: not scanning -> the idle sentence", idle.text == StatusLine.idle().text)
        val js = MiniJson.parse(Exporter.snapshotJson(snap, line, "Drive", false)) as Map<*, *>
        val voice = js["voice"] as Map<*, *>
        check("hud json: voice text + tone and mode travel with the state", voice["text"] == line.text && voice["tone"] == "WATCH" && js["mode"] == "Drive" && js["modeAuto"] == false, js.keys)
        val quoted = StatusLine.fromSnapshot(snap, "Mum's \"flat\" \\ annex", 5000.0, settingKnown = true)
        val qjs = MiniJson.parse(Exporter.snapshotJson(snap, quoted, "Home", true)) as Map<*, *>
        check("hud json: a place name with quotes and backslashes survives", ((qjs["voice"] as Map<*, *>)["text"] as String).startsWith("At Mum's \"flat\" \\ annex, quiet"), qjs["voice"])
        val plain = MiniJson.parse(Exporter.snapshotJson(snap)) as Map<*, *>
        check("hud json: without a voice the keys are null, not missing", plain.containsKey("voice") && plain["voice"] == null && plain["mode"] == null && plain["modeAuto"] == true)
    }

    // ---- v3.3 modes: Walk / Drive / Home, each with its own radius + alert level
    run {
        check("modes: a car is Drive, even at a marked place next to the road", Modes.pick(Env.CAR, atPlace = true) == ScanMode.DRIVE && Modes.pick(Env.CAR, false) == ScanMode.DRIVE)
        check("modes: a marked place is Home", Modes.pick(Env.INDOOR, true) == ScanMode.HOME && Modes.pick(Env.OPEN, true) == ScanMode.HOME)
        check("modes: anywhere else is Walk, indoors or out", Modes.pick(Env.INDOOR, false) == ScanMode.WALK && Modes.pick(Env.OPEN, false) == ScanMode.WALK && Modes.pick(Env.DENSE, false) == ScanMode.WALK)
        val fresh = Modes.migrate(emptyMap(), null)
        check("modes: a fresh install behaves as before (everything in range, alerts normal) in every mode", ScanMode.values().all { fresh[it] == ModeSettings(0, 1) }, fresh)
        val old = Modes.migrate(emptyMap(), ModeSettings(250, 0))
        check("modes: the old single radius + alert level seed every mode once, so the update changes nothing", ScanMode.values().all { old[it] == ModeSettings(250, 0) }, old)
        val mixed = Modes.migrate(mapOf(ScanMode.DRIVE to ModeSettings(0, 0)), ModeSettings(100, 1))
        check("modes: a mode already tuned keeps its own values; the rest take the seed", mixed[ScanMode.DRIVE] == ModeSettings(0, 0) && mixed[ScanMode.WALK] == ModeSettings(100, 1) && mixed[ScanMode.HOME] == ModeSettings(100, 1), mixed)
        val odd = Modes.migrate(mapOf(ScanMode.HOME to ModeSettings(99_999, 7)), null)
        check("modes: stored values are clamped to what the app accepts", odd[ScanMode.HOME] == ModeSettings(5000, 2), odd)
        check("modes: wording", Modes.describe(ScanMode.DRIVE, ModeSettings(0, 1)) == "Drive mode: everything in range, alerts normal" &&
            Modes.describe(ScanMode.HOME, ModeSettings(50, 0)) == "Home mode: within 50 m, alerts critical only" &&
            Modes.describe(ScanMode.WALK, ModeSettings(1500, 2)) == "Walk mode: within 1.5 km, alerts everything", Modes.describe(ScanMode.WALK, ModeSettings(1500, 2)))
        check("modes: the menu line says auto or pinned", Modes.menuLine(ScanMode.WALK, true, ModeSettings(0, 1)) == "Mode: Walk (auto): everything in range, alerts normal (tap to change)" &&
            Modes.menuLine(ScanMode.HOME, false, ModeSettings(50, 1)).startsWith("Mode: Home (pinned): within 50 m"), Modes.menuLine(ScanMode.WALK, true, ModeSettings(0, 1)))
        var st = true to ScanMode.WALK
        val seen = ArrayList<String>()
        repeat(4) { st = Modes.next(st.first, st.second); seen += (if (st.first) "auto" else st.second.name) }
        check("modes: tap cycle auto -> Walk -> Drive -> Home -> auto", seen == listOf("WALK", "DRIVE", "HOME", "auto"), seen)
    }

    run { // v3.3.2 alert kinds: each alert goes to the channel whose buzz says what it is
        fun cl(c: Category, b: String, tags: List<String>, followM: Double = 0.0) = AlertTones.classify(c, b, tags, followM)
        check("alert kinds: a device following you is FOLLOWING, whatever else it is", cl(Category.POLICE, "", listOf("following")) == AlertClass.FOLLOWING &&
            cl(Category.PHONE, "", listOf("following", "attack-tool")) == AlertClass.FOLLOWING)
        check("alert kinds: a tracker that has ridden along (> 400 m) is FOLLOWING", cl(Category.TRACKER, Classifier.TILE, emptyList(), 1500.0) == AlertClass.FOLLOWING)
        check("alert kinds: a tracker merely nearby is WATCH, however close or long it sat there", cl(Category.TRACKER, Classifier.TILE, emptyList()) == AlertClass.WATCH &&
            cl(Category.TRACKER, Classifier.DULT, emptyList(), 300.0) == AlertClass.WATCH)
        check("alert kinds: attack tools and evil twins are ATTACK", cl(Category.NETWORK, "", listOf("attack-tool")) == AlertClass.ATTACK &&
            cl(Category.NETWORK, "", listOf("evil-twin", "weak-wifi")) == AlertClass.ATTACK)
        check("alert kinds: police equipment and drones are CAMERA", cl(Category.POLICE, "", emptyList()) == AlertClass.CAMERA &&
            cl(Category.DRONE, "", emptyList()) == AlertClass.CAMERA)
        check("alert kinds: a watched phone, a new-here device, a weak network are WATCH", cl(Category.PHONE, "", emptyList()) == AlertClass.WATCH &&
            cl(Category.PHONE, "", listOf("new-here")) == AlertClass.WATCH && cl(Category.NETWORK, "", listOf("weak-wifi")) == AlertClass.WATCH)
        check("alert kinds: a phone that moved with you (not a tracker, no 'following' tag) is WATCH", cl(Category.PHONE, "", emptyList(), 3000.0) == AlertClass.WATCH)
        run { // through the real scorer: an AirTag very close on first sight alerts as WATCH; once it has ridden along it gets one FOLLOWING alert, and only one
            val st = DeviceStore()
            val t = 1_700_000_000_000L
            val tag = st.upsert("f1:22:33:44:55:77", Kind.BLE, t).apply {
                category = Category.TRACKER; bleType = Classifier.FINDMY_SEPARATED
                findings = listOf(Finding(40, Classifier.FINDMY_SEPARATED)); addReading(-40, t)
            }
            val a1 = st.rescore(t)
            check("alert kinds: AirTag at arm's length on first sight is HIGH but alerts as WATCH (closeness is not following)", tag.level == Level.HIGH && a1.contains(tag) && AlertTones.classify(tag) == AlertClass.WATCH && !tag.alertedFollowing, "${tag.score} ${tag.flags}")
            tag.addReading(-40, t + 60_000); check("alert kinds: no second alert while it just sits there", st.rescore(t + 60_000).isEmpty())
            tag.followM = 1200.0; tag.addReading(-40, t + 120_000)
            val a2 = st.rescore(t + 120_000)
            check("alert kinds: once it has ridden 1.2 km it gets one more alert, the FOLLOWING kind", a2 == listOf(tag) && AlertTones.classify(tag) == AlertClass.FOLLOWING && tag.alertedFollowing, tag.flags)
            tag.followM = 2500.0; tag.addReading(-40, t + 180_000)
            check("alert kinds: and only one", st.rescore(t + 180_000).isEmpty())
            st.setTrusted(tag.key, true)
            check("alert kinds: own tracker never re-alerts", st.rescore(t + 181_000).isEmpty())
        }
        check("alert kinds: BLE spam and Wi-Fi disruption events are ATTACK, anything else WATCH",
            AlertTones.eventClass("BLE-SPAM") == AlertClass.ATTACK && AlertTones.eventClass("WIFI-DISRUPT") == AlertClass.ATTACK && AlertTones.eventClass("OTHER") == AlertClass.WATCH)
        val pats = AlertClass.values().map { it.vibration.toList() }
        check("alert kinds: four different vibration patterns, each starting at once and under 2 s", pats.toSet().size == 4 &&
            AlertClass.values().all { it.vibration[0] == 0L && it.vibration.size % 2 == 0 && it.vibration.sum() < 2000 }, pats)
        check("alert kinds: pulse counts differ (3 long / 4 fast / 1 / 2)", AlertClass.values().map { it.vibration.size / 2 } == listOf(3, 4, 1, 2))
        check("alert kinds: channel ids and titles are unique and none is a retired id",
            AlertClass.values().map { it.channel }.toSet().size == 4 && AlertClass.values().map { it.title }.toSet().size == 4 &&
                AlertClass.values().none { it.channel in AlertTones.RETIRED_CHANNELS })
        check("alert kinds: each kind inherits the setting of the old channel that carried it", AlertTones.retiredChannelFor(AlertClass.CAMERA) == "police" &&
            AlertClass.values().filter { it != AlertClass.CAMERA }.all { AlertTones.retiredChannelFor(it) == "alerts" } && AlertClass.values().all { AlertTones.retiredChannelFor(it) in AlertTones.RETIRED_CHANNELS })
        check("alert kinds: sounds spread across the phone's list; too few sounds -> default for all", AlertTones.spread(4) == listOf(0, 1, 2, 3) &&
            AlertTones.spread(12) == listOf(0, 3, 6, 9) && AlertTones.spread(13) == listOf(0, 3, 6, 9) && AlertTones.spread(3) == listOf(null, null, null, null) && AlertTones.spread(0).all { it == null },
            AlertTones.spread(13))
        check("alert kinds: spread picks never repeat or run past the list", (4..40).all { n -> val p = AlertTones.spread(n).map { it!! }; p.toSet().size == 4 && p.all { it in 0 until n } })
    }

    run {
        val P = FixPolicy.Use.PRECISE; val R = FixPolicy.Use.ROUGH; val D = FixPolicy.Use.DROP
        check("fix policy: a live GPS fix is precise", FixPolicy.use("gps", 12.0, 0, null) == P && FixPolicy.use("gps", 150.0, 0, 5) == P)
        check("fix policy: a first GPS fix at ±400 m is a rough position, not thrown away", FixPolicy.use("gps", 400.0, 0, null) == R)
        check("fix policy: network location ±1.2 km shows roughly where you are", FixPolicy.use("network", 1200.0, 0, null) == R)
        check("fix policy: a rough fix never replaces a precise one that is still fresh", FixPolicy.use("network", 1200.0, 0, 10) == D && FixPolicy.use("network", 1200.0, 0, 31) == R)
        check("fix policy: a live network fix ±80 m fills in only once GPS has been quiet 10 s",
            FixPolicy.use("network", 80.0, 0, 3) == D && FixPolicy.use("network", 80.0, 0, 10) == P && FixPolicy.use("network", 80.0, 0, null) == P)
        check("fix policy: a fused fix as sharp as GPS is GPS-class; a coarse one is rough",
            FixPolicy.use("fused", 8.0, 0, 2) == P && FixPolicy.use("fused", 900.0, 0, null) == R)
        check("fix policy: last known position up to 30 min old starts you off roughly; older is dropped",
            FixPolicy.use("gps", 10.0, 600, null) == R && FixPolicy.use("gps", 10.0, 30 * 60, null) == R && FixPolicy.use("gps", 10.0, 30 * 60 + 1, null) == D)
        check("fix policy: a last known fix under 2 min old is a real fix", FixPolicy.use("gps", 10.0, 119, null) == P)
        check("fix policy: no accuracy, nonsense accuracy or worse than 5 km is nothing",
            FixPolicy.use("gps", null, 0, null) == D && FixPolicy.use("gps", 0.0, 0, null) == D && FixPolicy.use("gps", Double.NaN, 0, null) == D && FixPolicy.use("network", 5001.0, 0, null) == D)
        check("fix policy: an old position's circle grows at walking pace and never shrinks below what was reported",
            FixPolicy.agedAccuracy(10.0, 0) == 10.0 && FixPolicy.agedAccuracy(10.0, 600) == 1800.0 && FixPolicy.agedAccuracy(2000.0, 60) == 2000.0 && FixPolicy.agedAccuracy(10.0, 3600) == 5000.0)
        check("fix policy: a rough position expires after 30 min", !FixPolicy.roughExpired(30 * 60) && FixPolicy.roughExpired(30 * 60 + 1))
        check("fix policy: rough wording", FixPolicy.roughStatus(800.0, "network", 0) == "rough position ±800 m (network)" &&
            FixPolicy.roughStatus(1200.0, "gps", 720) == "last known position, 12 min ago (±1.2 km)", FixPolicy.roughStatus(1200.0, "gps", 720))
        check("fix policy: Location off is said first", FixPolicy.waitingStatus(false, true, 5, 12, 60) == "no position: Location is turned off in Settings")
        check("fix policy: first seconds just wait", FixPolicy.waitingStatus(true, false, null, null, 3) == "waiting for GPS")
        check("fix policy: after 20 s without a satellite report it says so", FixPolicy.waitingStatus(true, false, null, null, 25) == "waiting for GPS · no satellites reported yet · GPS needs open sky (network location is off on this phone, so nothing arrives indoors)")
        check("fix policy: satellites counted, network location named when it exists",
            FixPolicy.waitingStatus(true, true, 2, 9, 40) == "waiting for GPS · 2/9 satellites · GPS needs open sky; network location will fill in indoors")
        check("fix policy: 4+ satellites in use means a fix is close", FixPolicy.waitingStatus(true, false, 5, 11, 40) == "waiting for GPS · 5/11 satellites · a fix is close")
        check("fix policy: no satellites in view", FixPolicy.waitingStatus(true, false, 0, 0, 10) == "waiting for GPS · no satellites in view")
        val roughSnap = Snapshot(0, true, null, emptyList(), emptyList(), Env.INDOOR, "", "", 0, 33.9, -84.7, 800.0, null, 0, myRough = true, posStatus = "rough position ±800 m (network)")
        check("snapshot: a rough position is not a fix", !roughSnap.hasFix && roughSnap.myLat != null)
        val roughLine = StatusLine.fromSnapshot(roughSnap, null, null, settingKnown = false)
        check("status: a rough position with nothing heard yet", roughLine.text == "Listening: nothing heard yet.", roughLine.text)
        check("status: a rough position never lets following be judged (hasFix is false, as the no-GPS line uses)",
            StatusLine.build(StatusLine.Facts(true, (1..3).map { StatusLine.Item(Kind.BLE, Category.PHONE, Level.LOW) },
                Env.INDOOR, roughSnap.hasFix, null, null, false)).text.contains("no GPS, so following can't be judged"))
        val js = Exporter.snapshotJson(roughSnap, roughLine, "Walk", true)
        check("hud json: rough flag and position status travel to the HUD", js.contains("\"rough\":true") && js.contains("\"posStatus\":\"rough position ±800 m (network)\""), js.take(400))
    }

    run {
        val cells = Statewide.cells()
        check("statewide: 9 cells tile the Georgia box exactly", cells.size == 9 && cells.first()[0] == Statewide.GA_BBOX[0] && cells.first()[1] == Statewide.GA_BBOX[1] &&
            kotlin.math.abs(cells.last()[2] - Statewide.GA_BBOX[2]) < 1e-9 && kotlin.math.abs(cells.last()[3] - Statewide.GA_BBOX[3]) < 1e-9 &&
            cells.all { it[2] > it[0] && it[3] > it[1] })
        val q = Statewide.query(cells[0])
        check("statewide: query asks for surveillance, speed cameras and police stations in the cell's bbox", q.contains("[bbox:30.3500,-85.6100,31.9033,-84.0200]") &&
            q.contains("man_made\"=\"surveillance") && q.contains("highway\"=\"speed_camera") && q.contains("amenity\"=\"police") && q.endsWith("out body qt;"), q)
        val json = """{"elements":[
          {"type":"node","id":1,"lat":33.9,"lon":-84.7,"tags":{"man_made":"surveillance","surveillance:type":"ALPR","manufacturer":"Flock Safety","direction":"90"}},
          {"type":"node","id":2,"lat":33.91,"lon":-84.7,"tags":{"man_made":"surveillance","surveillance:type":"camera","operator":"GDOT","surveillance:zone":"traffic"}},
          {"type":"node","id":3,"lat":33.92,"lon":-84.7,"tags":{"man_made":"surveillance","camera:type":"dome","name":"Lobby\tcam"}},
          {"type":"node","id":4,"lat":33.93,"lon":-84.7,"tags":{"highway":"speed_camera"}},
          {"type":"node","id":5,"lat":33.94,"lon":-84.7,"tags":{"amenity":"police","name":"Dallas Police Department"}},
          {"type":"node","id":6,"lat":33.95,"lon":-84.7,"tags":{"man_made":"surveillance","surveillance:type":"gunshot_detector"}},
          {"type":"node","id":7,"lat":33.96,"lon":-84.7,"tags":{"amenity":"cafe"}},
          {"type":"node","id":8,"lat":95.0,"lon":-84.7,"tags":{"man_made":"surveillance"}},
          {"type":"node","id":9,"tags":{"man_made":"surveillance"}}
        ]}"""
        val list = Statewide.parse(json)
        check("statewide: parse keeps the six surveillance kinds, drops a cafe, a bad latitude and a node without one", list.map { it.id } == listOf(1L, 2L, 3L, 4L, 5L, 6L), list.map { it.id })
        check("statewide: types", list.map { it.type } == listOf("ALPR", "traffic", "camera", "speed_camera", "police_station", "gunshot_detector"), list.map { it.type })
        check("statewide: only ALPR, gunshot and speed cameras alert; only ALPR and speed cameras count as cameras",
            list.filter { it.alerts }.map { it.type } == listOf("ALPR", "speed_camera", "gunshot_detector") && list.filter { it.countsAsCamera }.map { it.type } == listOf("ALPR", "speed_camera"))
        check("statewide: titles", list.map { it.title() } == listOf("Flock Safety ALPR (mapped)", "Traffic camera (mapped)", "Camera (CCTV) (mapped)", "Speed camera (mapped)", "Dallas Police Department (mapped)", "gunshot detector (mapped)"), list.map { it.title() })
        check("statewide: a tab in a name cannot break the file", list[2].name == "Lobbycam", list[2].name)
        val text = Statewide.serialize(list, 1_700_000_000_000L)
        val back = Statewide.deserialize(text)
        check("statewide: file round trip", back != null && back.fetchedAt == 1_700_000_000_000L && back.list == list, back?.list?.firstOrNull()?.toString())
        check("statewide: a foreign file is rejected", Statewide.deserialize("hello\n1\t2") == null && Statewide.deserialize("") == null)
        check("statewide: a file cut short (no #end, or a wrong count) is rejected, not shown with silent holes",
            Statewide.deserialize(text.substringBeforeLast("#end")) == null && Statewide.deserialize(text.replace("#end\t6", "#end\t5")) == null)
        val nl = Statewide.parse("{\"elements\":[{\"type\":\"node\",\"id\":77,\"lat\":33.5,\"lon\":-84.5,\"tags\":{\"man_made\":\"surveillance\",\"camera:direction\":\"90\\nout\",\"operator\":\"a\\rb\"}}]}")
        check("statewide: newlines in tags cannot split a record", nl.size == 1 && nl[0].direction == "90out" && nl[0].operator == "ab" &&
            Statewide.deserialize(Statewide.serialize(nl, 5L))?.list == nl, nl.firstOrNull()?.toString())
        check("statewide: NaN latitude in the file is skipped", Statewide.deserialize("#statewide\t1\t5\n1\tcamera\tNaN\t-84\n#end\t0\n")?.list?.isEmpty() == true)
        val dup = Statewide.Index(listOf(Alpr(1, 33.9, -84.7, "camera", null, null, null), Alpr(2, 33.9, -84.7001, "camera", null, null, null), Alpr(3, 33.9, -84.7002, "camera", null, null, null)))
        check("statewide: equal latitudes at the window edge are all found", dup.near(33.9, -84.7, 50.0).size == 3)
        check("statewide: auto-fetch only when loaded, stale, idle, 6 h since the last try, unmetered and validated",
            Statewide.shouldAutoFetch(true, -1L, false, 0L, 10L * 3_600_000L, true, true) &&
                !Statewide.shouldAutoFetch(false, -1L, false, 0L, 10L * 3_600_000L, true, true) && !Statewide.shouldAutoFetch(true, -1L, true, 0L, 10L * 3_600_000L, true, true) &&
                !Statewide.shouldAutoFetch(true, -1L, false, 5L * 3_600_000L, 10L * 3_600_000L, true, true) && !Statewide.shouldAutoFetch(true, -1L, false, 0L, 10L * 3_600_000L, false, true) &&
                !Statewide.shouldAutoFetch(true, -1L, false, 0L, 10L * 3_600_000L, true, false) && !Statewide.shouldAutoFetch(true, 9L * 3_600_000L, false, 0L, 10L * 3_600_000L, true, true))
        val rx = Regex("\"remark\"\\s*:\\s*\"[^\"]*(error|timed out|timeout|out of memory)", RegexOption.IGNORE_CASE)
        check("statewide: a node's own 'remark' tag is data; the server's remark in the header is an error",
            !Statewide.serverRemark("{\"elements\":[{\"id\":1,\"tags\":{\"remark\":\"timeout on this one\"}}]}", rx) &&
                Statewide.serverRemark("{\"version\":0.6,\"remark\":\"runtime error: Query timed out\",\"elements\":[]}", rx))
        val idx = Statewide.Index(list)
        check("statewide: index finds what is within 1.2 km of a point and nothing farther", idx.near(33.9, -84.7, 1200.0).map { it.id }.sorted() == listOf(1L, 2L) &&
            idx.near(33.9, -84.7, 10.0).map { it.id } == listOf(1L) && idx.near(0.0, 0.0, 1000.0).isEmpty(), idx.near(33.9, -84.7, 1200.0).map { it.id })
        check("statewide: empty index is fine", Statewide.Index(emptyList()).near(33.9, -84.7, 5000.0).isEmpty())
        val local = listOf(Alpr(1L, 33.9001, -84.7001, "ALPR", "Flock Safety", null, "95"))
        val merged = Statewide.merge(local, list)
        check("statewide: the live 8 km copy of a node wins over the statewide one", merged.size == 6 && merged.first { it.id == 1L }.direction == "95")
        val sum = Statewide.summary(list, 1_000L, 1_000L + 3 * 24 * 3_600_000L)
        check("statewide: summary counts by kind and says how old", sum.startsWith("6 mapped in and around Georgia: ") && sum.contains("1 ALPR camera") && sum.contains("1 police station") && sum.endsWith("(OpenStreetMap, 3 days old)"), sum)
        check("statewide: stale after a week or when never fetched", Statewide.stale(0L, 1L) && Statewide.stale(-1L, 1L) && !Statewide.stale(1L, 1L + 6 * 24 * 3_600_000L) && Statewide.stale(1L, 1L + 8 * 24 * 3_600_000L))
        val cctvRow = Snapshot.alprView(AlprHit(list[2], 120.0, 90.0), 0L)
        val alprRow = Snapshot.alprView(AlprHit(list[0], 120.0, 90.0), 0L)
        check("statewide: a CCTV row is LOW / informational, an ALPR row keeps HIGH within 300 m",
            cctvRow.level == Level.LOW && cctvRow.score == 10 && cctvRow.category == Category.CAMERA_IOT && alprRow.level == Level.HIGH && alprRow.category == Category.POLICE)
        check("status: a CCTV within 500 m is not 'a camera' for the status line", !StatusLine.fromSnapshot(Snapshot(0, true, null, listOf(cctvRow, cctvRow), emptyList(), Env.OPEN, "", "", 0, 33.9, -84.7, 5.0, null, 0), null, 5000.0, true).text.contains("camera"))
    }

    println(if (failures == 0) "ALL LOGIC TESTS PASSED" else "$failures FAILURE(S)")
    if (failures > 0) throw AssertionError("$failures test failure(s)")
}
