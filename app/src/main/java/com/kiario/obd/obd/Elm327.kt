package com.kiario.obd.obd

import android.bluetooth.BluetoothSocket
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.util.UUID

object ElmProfiles {
    // Standard SPP UUID for ELM327 clones
    val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
}

class Elm327(private val socket: BluetoothSocket) : AutoCloseable {
    private val input = BufferedInputStream(socket.inputStream)
    private val output = BufferedOutputStream(socket.outputStream)

    @Synchronized
    fun send(cmd: String, timeoutMs: Long = 2000): String {
        drain()
        write(cmd)
        return readUntilPrompt(timeoutMs)
    }

    fun init(adapterName: String = "ELM327"): List<String> {
        val results = mutableListOf<String>()
        // Basic init sequence; safe for most ELM327 clones.
        // ATH0 keeps responses clean for parsing; we identify module by addressed header.
        listOf("ATZ", "ATE0", "ATL0", "ATS0", "ATH0", "ATSP0").forEach { cmd ->
            val r = send(cmd, if (cmd == "ATZ") 3000 else 1500)
            results += "$cmd -> ${r.oneLine()}"
        }
        return results
    }

    fun readVoltage(): String = send("ATRV", 1500).oneLine()

    private fun write(cmd: String) {
        val bytes = (cmd.trim() + "\r").toByteArray(Charsets.US_ASCII)
        output.write(bytes)
        output.flush()
    }

    private fun drain() {
        try {
            while (input.available() > 0) input.read()
        } catch (_: IOException) { }
    }

    private fun readUntilPrompt(timeoutMs: Long): String {
        val sb = StringBuilder()
        val end = System.currentTimeMillis() + timeoutMs
        val buf = ByteArray(256)
        while (System.currentTimeMillis() < end) {
            val avail = try { input.available() } catch (_: IOException) { -1 }
            if (avail > 0) {
                val n = input.read(buf, 0, minOf(avail, buf.size))
                if (n <= 0) break
                val chunk = String(buf, 0, n, Charsets.US_ASCII)
                sb.append(chunk)
                if (sb.contains(">")) break
            } else {
                Thread.sleep(30)
            }
        }
        return sb.toString().replace("\r", "\n").trim()
    }

    override fun close() {
        try { input.close() } catch (_: Exception) {}
        try { output.close() } catch (_: Exception) {}
        try { socket.close() } catch (_: Exception) {}
    }
}

fun String.oneLine(): String = this.lines().map { it.trim() }
    .filter { it.isNotEmpty() && it != ">" && it != "OK" && it != "?" }
    .joinToString(" | ").ifEmpty { this.trim().ifEmpty { "(no response)" } }
