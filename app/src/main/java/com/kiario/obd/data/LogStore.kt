package com.kiario.obd.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LogStore(private val context: Context) {
    private val dir: File get() = File(context.filesDir, "sessions").also { it.mkdirs() }

    fun save(snapshot: ObdSnapshot): File {
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val file = File(dir, "session_$ts.json")
        val json = JSONObject().apply {
            put("vehicle", snapshot.vehicle)
            put("notes", snapshot.notes)
            put("createdAt", ts)
            put("dtcs", JSONArray().also { arr ->
                snapshot.dtcs.forEach { d ->
                    arr.put(JSONObject().apply {
                        put("code", d.code); put("status", d.status); put("module", d.module); put("description", d.description)
                    })
                }
            })
            put("live", JSONArray().also { arr ->
                snapshot.live.forEach { p ->
                    arr.put(JSONObject().apply {
                        put("name", p.name); put("value", p.value); put("unit", p.unit); put("raw", p.raw)
                    })
                }
            })
            put("freezeFrame", JSONObject().also { o -> snapshot.freezeFrame.forEach { (k,v) -> o.put(k, v) } })
            snapshot.topology?.let { topo ->
                put("topology", JSONObject().apply {
                    put("voltage", topo.voltage)
                    put("modules", JSONArray().also { arr ->
                        topo.modules.forEach { m -> arr.put(JSONObject().apply {
                            put("name", m.name); put("id", m.id); put("status", m.status); put("detail", m.detail)
                        }) }
                    })
                    put("suspects", JSONArray().also { arr -> topo.suspects.forEach { arr.put(it) } })
                })
            }
        }
        file.writeText(json.toString(2))
        return file
    }

    fun list(): List<File> = dir.listFiles()?.sortedByDescending { it.name }?.take(50) ?: emptyList()

    fun exportCsv(snapshot: ObdSnapshot): File {
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val file = File(dir, "session_$ts.csv")
        file.printWriter().use { w ->
            w.println("type,module,status,code,name,value,unit,description")
            snapshot.dtcs.forEach { d ->
                w.println("DTC,${d.module},${d.status},${d.code},,,,\"${d.description.replace("\"","'")}\"")
            }
            snapshot.live.forEach { p ->
                w.println("LIVE,,,,${p.name},${p.value},${p.unit},\"${p.raw.replace("\"","'")}\"")
            }
            snapshot.freezeFrame.forEach { (k,v) ->
                w.println("FREEZE,,,,${k},\"${v.replace("\"","'")}\",,")
            }
        }
        return file
    }
}
