package com.kiario.obd.ai

import com.kiario.obd.data.ObdSnapshot
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class AiAdvisor(
    private val apiKeyProvider: () -> String,
    private val model: String = "gemini-1.5-flash"
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    fun analyze(snapshot: ObdSnapshot): String {
        val key = apiKeyProvider().trim()
        if (key.isEmpty()) return localAnalysis(snapshot) + "\n\n[AI cloud analysis disabled: set a Gemini API key in Settings for deeper analysis.]"

        val prompt = buildPrompt(snapshot)
        val body = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().put("text", prompt)))
            }))
            put("generationConfig", JSONObject().apply { put("temperature", 0.2) })
        }
        val req = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$key")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        client.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                return localAnalysis(snapshot) + "\n\n[AI request failed ${resp.code}]: ${text.take(300)}"
            }
            val json = JSONObject(text)
            val out = json.optJSONArray("candidates")
                ?.optJSONObject(0)?.optJSONObject("content")
                ?.optJSONArray("parts")?.optJSONObject(0)?.optString("text")
            return out?.takeIf { it.isNotBlank() } ?: (localAnalysis(snapshot) + "\n\n[AI returned empty response]")
        }
    }

    private fun buildPrompt(s: ObdSnapshot): String = buildString {
        appendLine("You are an automotive transmission diagnostic assistant. Be cautious and factual.")
        appendLine("Vehicle: ${s.vehicle}")
        appendLine("Task: Analyze the OBD-II data and give a troubleshooting plan.")
        appendLine()
        appendLine("DTCs:")
        if (s.dtcs.isEmpty()) appendLine("- none") else s.dtcs.forEach {
            appendLine("- [${it.module}/${it.status}] ${it.code}: ${it.description}")
        }
        appendLine()
        appendLine("Freeze frame:")
        if (s.freezeFrame.isEmpty()) appendLine("- none") else s.freezeFrame.forEach { (k,v) -> appendLine("- $k: $v") }
        appendLine()
        appendLine("Live data:")
        if (s.live.isEmpty()) appendLine("- none") else s.live.forEach { appendLine("- ${it.name}: ${it.value} ${it.unit} (${it.raw})") }
        appendLine()
        appendLine("Network topology (module ping):")
        val topo = s.topology
        if (topo == null) appendLine("- not scanned") else {
            appendLine("- Voltage: ${topo.voltage}")
            topo.modules.forEach { appendLine("- ${it.name} (${it.id}): ${it.status} :: ${it.detail}") }
            topo.suspects.forEach { appendLine("- Suspect: $it") }
        }
        if (s.notes.isNotBlank()) { appendLine(); appendLine("Driver symptoms/notes: ${s.notes}") }
        appendLine()
        appendLine("Respond with these sections:")
        appendLine("1) What the data says (cite specific codes/PIDs)")
        appendLine("2) Most likely causes (ranked, with confidence)")
        appendLine("3) Step-by-step checks (start easy/cheap: fluid level+condition, battery voltage, connectors/wiring, then sensors/solenoids/pressure tests)")
        appendLine("4) Electrical/circuit checks for any NO RESPONSE module (fuse, power, ground, connector, CAN-H/CAN-L, sensor signal) - be specific")
        appendLine("5) What NOT to do / safety & driveability risk")
        appendLine("6) If P0700 is present, explain it means TCM set a code and list which TCM-side data is missing")
        appendLine("7) A short mechanic-ready summary")
        appendLine("Rules: Do not guess part numbers. Flag anything uncertain. If data is missing (e.g. ATF temp not supported), say so. Metric+US units where relevant.")
    }

    companion object {
        fun localAnalysis(s: ObdSnapshot): String = buildString {
            appendLine("=== Local OBD Analysis (offline) ===")
            appendLine("Vehicle: ${s.vehicle}")
            appendLine()
            if (s.dtcs.isEmpty()) {
                appendLine("No DTCs reported. If symptoms exist, do a test drive while logging live data and re-scan for pending codes.")
            } else {
                appendLine("Codes found:")
                s.dtcs.forEach { appendLine("- [${it.module}/${it.status}] ${it.code}: ${it.description}") }
                appendLine()
                val codes = s.dtcs.map { it.code.uppercase() }.toSet()
                if ("P0700" in codes) {
                    appendLine("P0700 note: Generic 'TCM requested MIL'. The real fault is usually in TCM-specific codes/PIDs. Scan TCM directly and read ATF temp, input/output speed, gear, solenoid status.")
                }
                if (codes.any { it.startsWith("P071") || it.startsWith("P072") }) {
                    appendLine("Speed sensor codes: inspect input/output speed sensor connectors/wiring, tone wheel, reluctor, and compare live RPM vs input/output speed. Low/dirty ATF or internal slip can also set ratio/speed faults.")
                }
                if (codes.any { it.startsWith("P073") }) {
                    appendLine("Gear ratio codes: check ATF level/condition (burnt smell/dark), look for slip on test drive, verify line pressure/solenoid operation, inspect for internal clutch wear. Do NOT keep driving hard in limp mode.")
                }
                if (codes.any { it.startsWith("P074") || it.startsWith("P075") || it.startsWith("P076") || it.startsWith("P077") || it.startsWith("P096") }) {
                    appendLine("Solenoid/TCC codes: check trans fluid condition, harness to transmission, connector pins, TCM power/ground. Measure solenoid resistance per service manual before replacing parts.")
                }
                if (codes.any { it == "P0562" || it == "P0563" || it == "P0880" || it == "P0885" }) {
                    appendLine("Power/voltage codes: load-test battery, check alternator output, inspect TCM fuses/relay/grounds. Low voltage causes false trans faults.")
                }
            }
            appendLine()
            appendLine("Live data snapshot:")
            if (s.live.isEmpty()) appendLine("- none captured") else s.live.forEach { appendLine("- ${it.name}: ${it.value} ${it.unit}") }
            appendLine()
            appendLine("Suggested next checks (safe, in order):")
            appendLine("1. Verify battery voltage (engine off ~12.4V+, running ~13.7-14.7V).")
            appendLine("2. Check ATF level/condition per Kia procedure (correct fluid spec, warm, level surface) - note color/smell/metal.")
            appendLine("3. Inspect trans harness/connector for corrosion, bent pins, chafing.")
            appendLine("4. Test-drive and log RPM, vehicle speed, input/output speed, gear, ATF temp; note when symptom happens.")
            appendLine("5. Clear codes, re-test, see which codes return first.")
            if (s.notes.isNotBlank()) { appendLine(); appendLine("Notes: ${s.notes}") }
        }
    }
}
