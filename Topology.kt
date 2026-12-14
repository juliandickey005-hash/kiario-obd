package com.kiario.obd.obd

import com.kiario.obd.data.ModuleStatus
import com.kiario.obd.data.TopologyResult

class Topology(private val elm: Elm327) {

    data class Probe(val name: String, val tx: String, val rx: String, val note: String)

    // Common Kia/Hyundai CAN modules (best-effort). A non-response can mean no power, dead circuit,
    // wrong bus, or module not fitted - we report evidence, not certainty.
    private val probes = listOf(
        Probe("PCM (Engine)", "7E0", "7E8", "Powertrain/engine control"),
        Probe("TCM (Transmission)", "7E1", "7E9", "Transmission control (A6GF1)"),
        Probe("ABS/ESC", "7D1", "7D9", "Brake/ABS module"),
        Probe("EPS (Steering)", "7D4", "7DC", "Electric power steering"),
        Probe("BCM/Body", "7A0", "7A8", "Body control"),
        Probe("Cluster", "7C6", "7CE", "Instrument cluster"),
        Probe("Airbag (SRS)", "7D0", "7D8", "Supplemental restraint"),
        Probe("A/C", "7B3", "7BB", "Climate control")
    )

    fun scan(): TopologyResult {
        val voltage = runCatching { elm.readVoltage() }.getOrDefault("unknown")
        val modules = mutableListOf<ModuleStatus>()
        val suspects = mutableListOf<String>()

        // Baseline: can we talk to PCM at all? indicates OBD/CAN bus is alive.
        elm.send("ATSP0", 1000)
        val baseline = elm.send("0100", 2000)
        val busAlive = !ObdService.isNoData(baseline)

        for (p in probes) {
            elm.send("ATSH${p.tx}", 500)
            elm.send("ATCRA${p.rx}", 500)
            val resp = elm.send("0100", 1200) // supported PIDs request as a gentle ping
            val ok = !ObdService.isNoData(resp) && !resp.uppercase().contains("ERROR")
            val status = when {
                ok -> "OK"
                busAlive -> "NO RESPONSE"
                else -> "NO POWER SUSPECT"
            }
            val detail = when {
                ok -> "Responded to 0100 (${p.note})"
                busAlive -> "No response. Possible: no power/ground, blown fuse, open CAN/wiring, dead module, or not fitted. (${p.note})"
                else -> "No response and bus baseline failed. Check DLC power/pin16, grounds, OBD fuse, adapter, ignition ON. (${p.note})"
            }
            modules += ModuleStatus(p.name, "${p.tx}/${p.rx}", status, detail)
            if (!ok) {
                val reason = if (busAlive)
                    "${p.name}: no response -> check fuse/power/ground at module, connector pins, CAN high/low continuity, then module."
                else
                    "${p.name}: no response (bus down) -> verify DLC +12V, chassis ground, OBD fuse, ignition ON."
                suspects += reason
            }
        }
        // restore defaults
        elm.send("ATAR", 500); elm.send("ATSH", 500); elm.send("ATCRA", 500); elm.send("ATSP0", 800)

        if (busAlive && modules.any { it.name.contains("PCM") && it.status == "OK" } && modules.any { it.name.contains("TCM") && it.status != "OK" }) {
            suspects.add(0, "PCM responds but TCM does not: focus on TCM power fuse/relay, TCM ground, trans harness connector, and CAN lines to TCM (not a whole-bus issue).")
        }
        if (voltage.startsWith("0") || voltage.contains("?")) {
            suspects.add("Battery/adapter voltage unknown or low - low voltage can mimic dead modules.")
        }
        return TopologyResult(voltage, modules, suspects.distinct())
    }
}
