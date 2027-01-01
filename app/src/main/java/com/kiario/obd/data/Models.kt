package com.kiario.obd.data

data class Dtc(
    val code: String,
    val status: String, // stored/pending/permanent
    val module: String, // PCM/TCM/etc
    val description: String
)

data class LivePid(
    val name: String,
    val value: String,
    val unit: String,
    val raw: String = ""
)

data class ModuleStatus(
    val name: String,
    val id: String,
    val status: String, // OK / NO RESPONSE / NO POWER SUSPECT / ERROR
    val detail: String = ""
)

data class TopologyResult(
    val voltage: String,
    val modules: List<ModuleStatus>,
    val suspects: List<String>
)

data class ObdSnapshot(
    val vehicle: String = "2014 Kia Rio 1.6L Automatic",
    val dtcs: List<Dtc> = emptyList(),
    val freezeFrame: Map<String, String> = emptyMap(),
    val live: List<LivePid> = emptyList(),
    val notes: String = "",
    val topology: TopologyResult? = null
)
