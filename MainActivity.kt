package com.kiario.obd.ui

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.kiario.obd.ai.AiAdvisor
import com.kiario.obd.data.LogStore
import com.kiario.obd.data.ObdSnapshot
import com.kiario.obd.databinding.ActivityMainBinding
import com.kiario.obd.obd.Elm327
import com.kiario.obd.obd.ElmProfiles
import com.kiario.obd.obd.ObdService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var elm: Elm327? = null
    private var service: ObdService? = null
    private var devices: List<android.bluetooth.BluetoothDevice> = emptyList()
    private var lastSnapshot: ObdSnapshot = ObdSnapshot()
    private val logStore by lazy { LogStore(this) }
    private var liveJob: Job? = null

    private val prefs by lazy { getSharedPreferences("kiario_obd", Context.MODE_PRIVATE) }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { refreshDevices() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.apiKeyInput.setText(prefs.getString("gemini_key", "") ?: "")

        binding.btnRefresh.setOnClickListener { ensurePermsThen { refreshDevices() } }
        binding.btnConnect.setOnClickListener { ensurePermsThen { connectSelected() } }
        binding.btnDisconnect.setOnClickListener { disconnect() }
        binding.btnScan.setOnClickListener { scan() }
        binding.btnLive.setOnClickListener { startLiveMonitor() }
        binding.btnStopLive.setOnClickListener { stopLiveMonitor() }
        binding.btnFreeze.setOnClickListener { readFreeze() }
        binding.btnClear.setOnClickListener { confirmClear() }
        binding.btnTopology.setOnClickListener { runTopology() }
        binding.btnAnalyze.setOnClickListener { analyze() }
        binding.btnSave.setOnClickListener { saveLog() }

        ensurePermsThen { refreshDevices() }
    }

    private fun ensurePermsThen(action: () -> Unit) {
        val needed = requiredPerms().filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isEmpty()) action() else permissionLauncher.launch(needed.toTypedArray())
    }

    private fun requiredPerms(): List<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    @SuppressLint("MissingPermission")
    private fun refreshDevices() {
        val mgr = getSystemService(BluetoothManager::class.java)
        val adapter = mgr?.adapter
        if (adapter == null) {
            toast("No Bluetooth adapter found")
            return
        }
        if (!adapter.isEnabled) {
            toast("Bluetooth is off - turn it on and pair your ELM327 first")
        }
        devices = try {
            adapter.bondedDevices?.toList()?.sortedBy { it.name ?: it.address } ?: emptyList()
        } catch (_: SecurityException) {
            toast("Bluetooth permission required"); emptyList()
        }
        val labels = if (devices.isEmpty()) listOf("No paired devices (pair ELM327 in Android Settings)")
        else devices.map { "${it.name ?: "Unknown"} (${it.address})" }
        binding.deviceSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
        append("Paired devices: ${devices.size}. Select your ELM327 adapter.")
    }

    @SuppressLint("MissingPermission")
    private fun connectSelected() {
        if (elm != null) { toast("Already connected"); return }
        val idx = binding.deviceSpinner.selectedItemPosition
        val device = devices.getOrNull(idx) ?: run { toast("No device selected. Pair an ELM327 first."); return }
        val name = device.name ?: device.address
        if (name.contains("BlueDriver", ignoreCase = true)) {
            AlertDialog.Builder(this)
                .setTitle("BlueDriver not supported")
                .setMessage("BlueDriver uses a proprietary Bluetooth protocol. This app works with standard ELM327-compatible adapters. You can still use the BlueDriver app itself, but this custom app needs an ELM327 dongle.")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        setStatus("Connecting to $name...")
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val adapter = getSystemService(BluetoothManager::class.java).adapter
                    adapter?.cancelDiscovery()
                    val socket = try {
                        device.createRfcommSocketToServiceRecord(ElmProfiles.SPP)
                    } catch (_: Exception) {
                        val m = device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                        m.invoke(device, 1) as android.bluetooth.BluetoothSocket
                    }
                    socket.connect()
                    val e = Elm327(socket)
                    val init = e.init(name)
                    e to init
                }
                elm = result.first
                service = ObdService(result.first)
                setStatus("Connected: $name")
                append("Connected to $name")
                result.second.forEach { append(it) }
                append("Voltage: " + runCatching { result.first.readVoltage() }.getOrDefault("?"))
            } catch (e: Exception) {
                setStatus("Connection failed")
                append("Connect failed: ${e.message}")
                runCatching { elm?.close() }
                elm = null; service = null
            }
        }
    }

    private fun disconnect() {
        stopLiveMonitor()
        lifecycleScope.launch(Dispatchers.IO) { runCatching { elm?.close() } }
        elm = null; service = null
        setStatus("Disconnected")
        append("Disconnected.")
    }

    private fun scan() {
        val svc = service ?: run { toast("Connect to ELM327 first"); return }
        setStatus("Scanning TCM/PCM...")
        lifecycleScope.launch {
            try {
                val r = withContext(Dispatchers.IO) { svc.scanAll() }
                lastSnapshot = lastSnapshot.copy(dtcs = r.dtcs)
                append("\n=== SCAN RESULT ===")
                append(r.raw)
                if (r.dtcs.isEmpty()) append("No DTCs found (stored/pending/permanent).")
                else {
                    append("Found ${r.dtcs.size} code(s):")
                    r.dtcs.forEach { append("  [${it.module}/${it.status}] ${it.code} - ${it.description}") }
                }
                setStatus("Scan complete (${r.dtcs.size} codes)")
            } catch (e: Exception) {
                append("Scan error: ${e.message}")
                setStatus("Scan error")
            }
        }
    }

    private fun startLiveMonitor() {
        val svc = service ?: run { toast("Connect to ELM327 first"); return }
        if (liveJob?.isActive == true) { toast("Live monitor already running"); return }
        append("\n=== LIVE MONITOR STARTED ===")
        setStatus("Live monitoring...")
        liveJob = lifecycleScope.launch {
            while (isActive) {
                try {
                    val live = withContext(Dispatchers.IO) { svc.readLiveTransData() }
                    lastSnapshot = lastSnapshot.copy(live = live)
                    val values = mutableMapOf<String, Float>()
                    live.forEach { p ->
                        val v = p.value.toFloatOrNull() ?: return@forEach
                        when {
                            p.name.contains("RPM", true) && !p.name.contains("Input", true) && !p.name.contains("Output", true) -> values["RPM"] = v
                            p.name.contains("Vehicle speed", true) -> values["Speed"] = v
                            p.name.contains("ATF", true) -> values["ATF°C"] = v
                            p.name.contains("Throttle", true) -> values["Throttle%"] = v
                        }
                    }
                    binding.liveGraph.addSample(values)
                    val line = live.joinToString(" | ") { "${it.name}:${it.value}${it.unit}" }
                    append("[LIVE] $line")
                } catch (e: Exception) {
                    append("Live error: ${e.message}")
                }
                delay(1200)
            }
        }
    }

    private fun stopLiveMonitor() {
        if (liveJob?.isActive == true) {
            liveJob?.cancel()
            append("Live monitor stopped.")
            setStatus("Live monitor stopped")
        }
        liveJob = null
    }

    private fun readFreeze() {
        val svc = service ?: run { toast("Connect to ELM327 first"); return }
        setStatus("Reading freeze frame...")
        lifecycleScope.launch {
            try {
                val ff = withContext(Dispatchers.IO) { svc.readFreezeFrame() }
                lastSnapshot = lastSnapshot.copy(freezeFrame = ff)
                append("\n=== FREEZE FRAME ===")
                if (ff.isEmpty()) append("No freeze frame data.")
                ff.forEach { (k, v) -> append("  $k: $v") }
                setStatus("Freeze frame read")
            } catch (e: Exception) {
                append("Freeze frame error: ${e.message}")
                setStatus("Freeze frame error")
            }
        }
    }

    private fun runTopology() {
        val svc = service ?: run { toast("Connect to ELM327 first"); return }
        setStatus("Scanning module topology...")
        append("\n=== NETWORK TOPOLOGY (best-effort) ===")
        append("Pinging common Kia modules over CAN. No response can mean no power, blown fuse, dead sensor/module, wiring/CAN fault, or module not fitted.")
        lifecycleScope.launch {
            try {
                val topo = withContext(Dispatchers.IO) { svc.topologyScan() }
                lastSnapshot = lastSnapshot.copy(topology = topo)
                append("Battery/Adapter voltage: ${topo.voltage}")
                append("Module map:")
                topo.modules.forEach { m ->
                    val mark = when (m.status) {
                        "OK" -> "[OK]"
                        "NO RESPONSE" -> "[NO RESPONSE]"
                        "NO POWER SUSPECT" -> "[NO POWER SUSPECT]"
                        else -> "[${m.status}]"
                    }
                    append("  $mark ${m.name} (${m.id}) - ${m.detail}")
                }
                append("Suspects / next checks:")
                if (topo.suspects.isEmpty()) append("  None obvious. All probed modules responded.")
                topo.suspects.forEach { append("  - $it") }
                setStatus("Topology scan complete")
            } catch (e: Exception) {
                append("Topology error: ${e.message}")
                setStatus("Topology error")
            }
        }
    }

    private fun confirmClear() {
        if (service == null) { toast("Connect to ELM327 first"); return }
        AlertDialog.Builder(this)
            .setTitle("Clear trouble codes?")
            .setMessage("This clears stored DTCs and MIL/check-engine status on supported modules. Save/photograph codes first. The underlying fault may remain and codes can return.")
            .setPositiveButton("Clear") { _, _ -> clearCodes() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun clearCodes() {
        val svc = service ?: return
        setStatus("Clearing codes...")
        lifecycleScope.launch {
            try {
                val res = withContext(Dispatchers.IO) { svc.clearCodes() }
                append("\n=== CLEAR CODES ===")
                append(res)
                append("Codes clear requested. Rescan to confirm.")
                setStatus("Clear command sent")
            } catch (e: Exception) {
                append("Clear error: ${e.message}")
                setStatus("Clear error")
            }
        }
    }

    private fun analyze() {
        val key = binding.apiKeyInput.text?.toString()?.trim().orEmpty()
        prefs.edit().putString("gemini_key", key).apply()
        val snap = lastSnapshot.copy(notes = binding.notesInput.text?.toString().orEmpty())
        lastSnapshot = snap
        binding.aiText.text = "Analyzing..."
        setStatus("Analyzing...")
        lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    AiAdvisor(apiKeyProvider = { key }).analyze(snap)
                }
                binding.aiText.text = result
                setStatus("Analysis ready")
            } catch (e: Exception) {
                val fallback = AiAdvisor.localAnalysis(snap) + "\n\n[Error: ${e.message}]"
                binding.aiText.text = fallback
                setStatus("Analysis error (showing local)")
            }
        }
    }

    private fun saveLog() {
        val snap = lastSnapshot.copy(notes = binding.notesInput.text?.toString().orEmpty())
        try {
            val f = logStore.save(snap)
            val csv = logStore.exportCsv(snap)
            append("\nSaved log: ${f.name}")
            append("Saved CSV: ${csv.name}")
            toast("Saved session log")
        } catch (e: Exception) {
            toast("Save failed: ${e.message}")
        }
    }

    private fun append(msg: String) {
        val prev = binding.outputText.text?.toString().orEmpty()
        val next = if (prev.isEmpty()) msg else prev + "\n" + msg
        binding.outputText.text = if (next.length > 20000) next.takeLast(20000) else next
    }

    private fun setStatus(s: String) { binding.statusText.text = s }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        stopLiveMonitor()
        runCatching { elm?.close() }
        super.onDestroy()
    }
}
