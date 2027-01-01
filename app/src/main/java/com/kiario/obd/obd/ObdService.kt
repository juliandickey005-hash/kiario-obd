package com.kiario.obd.obd

import com.kiario.obd.data.Dtc
import com.kiario.obd.data.LivePid
import kotlin.math.roundToInt

class ObdService(private val elm: Elm327) {

    data class ScanResult(
        val dtcs: List<Dtc>,
        val raw: String,
        val voltage: String
    )

    fun topologyScan() = Topology(elm).scan()

    fun scanAll(): ScanResult {
        val raw = StringBuilder()
        val dtcs = mutableListOf<Dtc>()
        val voltage = runCatching { elm.readVoltage() }.getOrDefault("unknown")
        raw.appendLine("Voltage: $voltage")

        // Auto protocol
        raw.appendLine(elm.send("ATSP0", 1500).oneLine())
        // Read stored (03), pending (07), permanent (0A) from all modules
        readDtcMode("03", "stored", dtcs, raw)
        readDtcMode("07", "pending", dtcs, raw)
        readDtcMode("0A", "permanent", dtcs, raw)

        // Explicit TCM query for Kia/Hyundai (common CAN IDs 7E1 request / 7E9 response)
        // This helps on vehicles where generic scan misses TCM-specific responses.
        raw.appendLine("-- TCM direct (Kia/Hyundai CAN) --")
        elm.send("ATSH7E1", 800)
        elm.send("ATCRA7E9", 800)
        elm.send("ATFCSH7E1", 800)
        readDtcMode("03", "stored", dtcs, raw, forcedModule = "TCM")
        readDtcMode("07", "pending", dtcs, raw, forcedModule = "TCM")
        // restore defaults
        elm.send("ATAR", 800)
        elm.send("ATSH", 800)
        elm.send("ATCRA", 800)
        elm.send("ATSP0", 1000)

        val dedup = dtcs.distinctBy { "${it.module}|${it.code}|${it.status}" }
        return ScanResult(dedup, raw.toString(), voltage)
    }

    private fun readDtcMode(mode: String, status: String, out: MutableList<Dtc>, raw: StringBuilder, forcedModule: String? = null) {
        val resp = elm.send(mode, 2500)
        raw.appendLine("$mode ($status): ${resp.oneLine()}")
        if (isNoData(resp)) return
        out += parseDtcs(resp, mode, status, forcedModule)
    }

    fun clearCodes(): String {
        val pcm = elm.send("04", 3000).oneLine()
        elm.send("ATSH7E1", 800)
        val tcm = elm.send("04", 3000).oneLine()
        elm.send("ATAR", 800); elm.send("ATSP0", 1000)
        return "PCM/All: $pcm\nTCM: $tcm"
    }

    fun readLiveTransData(): List<LivePid> {
        val pids = mutableListOf<LivePid>()
        // Standard PIDs
        readPid("010C", "Engine RPM") { bytes -> // A,B
            if (bytes.size >= 2) ((bytes[0] * 256 + bytes[1]) / 4.0).roundToInt().toString() to "rpm" else null
        }?.let(pids::add)
        readPid("010D", "Vehicle speed") { bytes ->
            bytes.firstOrNull()?.let { it.toString() to "km/h" }
        }?.let(pids::add)
        readPid("0111", "Throttle position") { bytes ->
            bytes.firstOrNull()?.let { String.format("%.1f", it * 100.0 / 255.0) to "%" }
        }?.let(pids::add)
        readPid("0105", "Coolant temp") { bytes ->
            bytes.firstOrNull()?.let { (it - 40).toString() to "°C" }
        }?.let(pids::add)
        readPid("0104", "Calc engine load") { bytes ->
            bytes.firstOrNull()?.let { String.format("%.1f", it * 100.0 / 255.0) to "%" }
        }?.let(pids::add)
        readPid("221E1C", "ATF temp (Kia)", moduleHeader = "7E1") { bytes ->
            // Common Hyundai/Kia ATF temp formula: A-40 (deg C) - best-effort; may vary.
            bytes.firstOrNull()?.let { (it - 40).toString() to "°C*" }
        }?.let(pids::add)
        readPid("221E10", "Trans input speed (Kia)", moduleHeader = "7E1") { bytes ->
            if (bytes.size >= 2) ((bytes[0] * 256 + bytes[1]) / 4.0).roundToInt().toString() to "rpm*" else null
        }?.let(pids::add)
        readPid("221E11", "Trans output speed (Kia)", moduleHeader = "7E1") { bytes ->
            if (bytes.size >= 2) ((bytes[0] * 256 + bytes[1]) / 4.0).roundToInt().toString() to "rpm*" else null
        }?.let(pids::add)
        readPid("221E0A", "Current gear (Kia)", moduleHeader = "7E1") { bytes ->
            bytes.firstOrNull()?.let { it.toString() to "*" }
        }?.let(pids::add)
        return pids
    }

    private fun readPid(cmd: String, name: String, moduleHeader: String? = null, parse: (List<Int>) -> Pair<String, String>?): LivePid? {
        return try {
            if (moduleHeader != null) {
                elm.send("ATSH$moduleHeader", 500)
                elm.send("ATCRA", 500)
            }
            val resp = elm.send(cmd, 1500)
            if (moduleHeader != null) { elm.send("ATAR", 500); elm.send("ATSP0", 500) }
            if (isNoData(resp) || resp.contains("ERROR")) return null
            val bytes = extractDataBytes(resp, cmd)
            val (v, u) = parse(bytes) ?: return null
            LivePid(name, v, u, resp.oneLine())
        } catch (_: Exception) { null }
    }

    private fun extractDataBytes(resp: String, cmd: String): List<Int> {
        // Flatten hex tokens
        val tokens = resp.replace("\r", " ").replace("\n", " ")
            .split(" ").map { it.trim() }.filter { it.matches(Regex("^[0-9A-Fa-f]{2}$")) }
            .map { it.uppercase() }
        if (tokens.isEmpty()) return emptyList()
        // Find positive response: for 01xx -> 41 xx, for 22xxxx -> 62 xxxx
        val positive = when {
            cmd.startsWith("01") -> listOf("41", cmd.substring(2, 4).uppercase())
            cmd.startsWith("22") -> listOf("62", cmd.substring(2, 4).uppercase(), cmd.substring(4, 6).uppercase())
            else -> emptyList()
        }
        val idx = if (positive.isNotEmpty()) indexOfSeq(tokens, positive) else -1
        val data = if (idx >= 0) tokens.drop(idx + positive.size) else tokens.takeLast(tokens.size.coerceAtMost(8))
        return data.mapNotNull { it.toIntOrNull(16) }
    }

    private fun indexOfSeq(list: List<String>, seq: List<String>): Int {
        if (seq.isEmpty() || seq.size > list.size) return -1
        outer@ for (i in 0..(list.size - seq.size)) {
            for (j in seq.indices) if (list[i + j] != seq[j]) continue@outer
            return i
        }
        return -1
    }

    fun readFreezeFrame(): Map<String, String> {
        val resp = elm.send("0202", 2500) // DTC that caused freeze frame / frame 02 varies; try 0200 too
        val map = linkedMapOf<String, String>()
        map["raw"] = resp.oneLine()
        val rpm = elm.send("020C", 1500); if (!isNoData(rpm)) map["RPM"] = rpm.oneLine()
        val speed = elm.send("020D", 1500); if (!isNoData(speed)) map["Speed"] = speed.oneLine()
        val load = elm.send("0204", 1500); if (!isNoData(load)) map["Load"] = load.oneLine()
        val ect = elm.send("0205", 1500); if (!isNoData(ect)) map["Coolant"] = ect.oneLine()
        return map
    }

    companion object {
        fun isNoData(resp: String): Boolean {
            val u = resp.uppercase()
            return u.contains("NO DATA") || u.contains("NODATA") || u.contains("UNABLE") ||
                u.contains("ERROR") || u.trim() == "?" || u.isBlank() || u.contains("CAN ERROR")
        }

        fun parseDtcs(resp: String, mode: String, status: String, forcedModule: String? = null): List<Dtc> {
            val tokens = resp.replace("\r", " ").replace("\n", " ")
                .split(" ").map { it.trim().uppercase() }.filter { it.matches(Regex("^[0-9A-F]{2}$")) }
            val result = mutableListOf<Dtc>()
            // Walk through frames; response byte for 03->43, 07->47, 0A->4A
            val respPrefix = when (mode) { "03" -> "43"; "07" -> "47"; "0A" -> "4A"; else -> "" }
            var i = 0
            while (i < tokens.size) {
                // detect framed response like "43 01 70 ..." or "4A 01 70 ..."
                if (tokens[i] == respPrefix) {
                    val module = forcedModule ?: guessModule(resp, i)
                    var j = i + 1
                    // skip count byte sometimes present (single-byte after 43 for some ECUs) - heuristic: if odd-looking, still try
                    // For CAN, 43 followed directly by DTC bytes
                    while (j + 1 < tokens.size) {
                        val a = tokens[j]; val b = tokens[j + 1]
                        // stop if we hit another response prefix or non-DTC-ish marker
                        if (a == respPrefix) break
                        if (a == "00" && b == "00") { j += 2; continue }
                        val code = decodeDtc(a, b)
                        if (code != null) {
                            result += Dtc(code, status, module, describeDtc(code))
                            j += 2
                        } else {
                            j += 1
                        }
                    }
                    i = j
                } else {
                    // also handle raw DTC pairs without prefix (some adapters)
                    if (i + 1 < tokens.size && respPrefix.isEmpty()) {
                        val code = decodeDtc(tokens[i], tokens[i + 1])
                        if (code != null) { result += Dtc(code, status, forcedModule ?: "ECU", describeDtc(code)); i += 2; continue }
                    }
                    i++
                }
            }
            // Fallback: scan any adjacent pair if nothing found but tokens exist
            if (result.isEmpty() && tokens.size >= 2) {
                var k = 0
                // skip header-ish bytes
                while (k + 1 < tokens.size) {
                    val code = decodeDtc(tokens[k], tokens[k + 1])
                    if (code != null && tokens[k] != "00") {
                        result += Dtc(code, status, forcedModule ?: "ECU", describeDtc(code))
                        k += 2
                    } else k++
                }
            }
            return result.distinctBy { it.code + it.status + it.module }
        }

        private fun guessModule(fullResp: String, tokenIndex: Int): String {
            val u = fullResp.uppercase()
            return when {
                u.contains("7E9") || u.contains("7E1") || u.contains("TCM") -> "TCM"
                u.contains("7E8") || u.contains("7E0") -> "PCM"
                else -> "ECU"
            }
        }

        fun decodeDtc(aHex: String, bHex: String): String? {
            val a = aHex.toIntOrNull(16) ?: return null
            val b = bHex.toIntOrNull(16) ?: return null
            if (a == 0 && b == 0) return null
            val type = when ((a shr 6) and 0x3) {
                0 -> 'P'; 1 -> 'C'; 2 -> 'B'; 3 -> 'U'; else -> return null
            }
            val d2 = (a shr 4) and 0x3
            val d3 = a and 0xF
            val d4 = (b shr 4) and 0xF
            val d5 = b and 0xF
            return "%c%d%X%X%X".format(type, d2, d3, d4, d5)
        }

        fun describeDtc(code: String): String {
            // Built-in common Kia Rio 2014 / A6GF1 transmission & related codes.
            val known = mapOf(
                "P0700" to "Transmission control system malfunction (TCM requested MIL; check TCM codes)",
                "P0705" to "Transmission range sensor (inhibitor switch) circuit malfunction",
                "P0711" to "Transmission fluid temperature sensor range/performance",
                "P0712" to "Transmission fluid temperature sensor low input",
                "P0713" to "Transmission fluid temperature sensor high input",
                "P0715" to "Input/turbine speed sensor circuit malfunction",
                "P0716" to "Input/turbine speed sensor range/performance",
                "P0717" to "Input/turbine speed sensor no signal",
                "P0720" to "Output speed sensor circuit malfunction",
                "P0721" to "Output speed sensor range/performance",
                "P0722" to "Output speed sensor no signal",
                "P0730" to "Incorrect gear ratio",
                "P0731" to "Gear 1 incorrect ratio",
                "P0732" to "Gear 2 incorrect ratio",
                "P0733" to "Gear 3 incorrect ratio",
                "P0734" to "Gear 4 incorrect ratio",
                "P0735" to "Gear 5 incorrect ratio (if applicable)",
                "P0740" to "Torque converter clutch circuit malfunction",
                "P0741" to "Torque converter clutch stuck off / performance",
                "P0742" to "Torque converter clutch stuck on",
                "P0743" to "Torque converter clutch solenoid circuit electrical",
                "P0750" to "Shift solenoid A malfunction",
                "P0755" to "Shift solenoid B malfunction",
                "P0760" to "Shift solenoid C malfunction",
                "P0765" to "Shift solenoid D malfunction",
                "P0770" to "Shift solenoid E malfunction",
                "P0748" to "Pressure control solenoid A electrical",
                "P0775" to "Pressure control solenoid B malfunction",
                "P0795" to "Pressure control solenoid C malfunction",
                "P0880" to "TCM power input signal",
                "P0885" to "TCM power relay control circuit/open",
                "P0944" to "Hydraulic pressure unit loss of pressure",
                "P0961" to "Pressure control solenoid A control circuit range/performance",
                "P0973" to "Shift solenoid A control circuit low",
                "P0974" to "Shift solenoid A control circuit high",
                "P0976" to "Shift solenoid B control circuit low",
                "P0977" to "Shift solenoid B control circuit high",
                "P2714" to "Pressure control solenoid D stuck off/performance",
                "P2766" to "Input/turbine speed sensor B circuit",
                "P2767" to "Input/turbine speed sensor B no signal",
                "P0500" to "Vehicle speed sensor malfunction (can affect shifting)",
                "P0562" to "System voltage low (can cause trans/TCM faults)",
                "P0563" to "System voltage high",
                "P0606" to "PCM/TCM processor fault",
                "P062F" to "TCM internal EEPROM error"
            )
            return known[code.uppercase()] ?: "Unknown/manufacturer-specific code - use AI analysis and service manual for $code"
        }
    }
}
