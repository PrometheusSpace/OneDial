package org.fossify.phone.helpers

import android.content.Context
import org.fossify.phone.models.RecentCall
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class ArchivedCallEntry(
    val phoneNumber: String,
    val normalizedKey: String,
    val name: String,
    val startTS: Long,
    val duration: Int,
    val type: Int,
    val simID: Int
)

object CallHistoryArchiveHelper {
    private const val ARCHIVE_FILE = "onedial_call_history_forever.json"
    private val lock = Any()

    private fun normalizeKey(number: String): String {
        val digits = number.filter { it.isDigit() }
        return if (digits.length >= 10) digits.takeLast(10) else digits
    }

    private fun archiveFile(context: Context): File = File(context.applicationContext.filesDir, ARCHIVE_FILE)

    fun archiveCalls(context: Context, calls: List<RecentCall>) {
        if (calls.isEmpty()) return
        synchronized(lock) {
            try {
                val existing = loadAllInternal(context).associateBy { "${it.normalizedKey}_${it.startTS}_${it.type}" }.toMutableMap()
                val flatCalls = calls.flatMap { it.groupedCalls ?: listOf(it) }
                var changed = false
                for (call in flatCalls) {
                    if (call.phoneNumber.isBlank()) continue
                    val key = normalizeKey(call.phoneNumber)
                    if (key.isEmpty()) continue
                    val dedupId = "${key}_${call.startTS}_${call.type}"
                    val entry = ArchivedCallEntry(
                        phoneNumber = call.phoneNumber,
                        normalizedKey = key,
                        name = call.name,
                        startTS = call.startTS,
                        duration = call.duration,
                        type = call.type,
                        simID = call.simID
                    )
                    val prev = existing[dedupId]
                    if (prev == null || prev.name != entry.name || prev.simID != entry.simID) {
                        existing[dedupId] = entry
                        changed = true
                    }
                }
                if (changed) {
                    val sorted = existing.values.sortedByDescending { it.startTS }
                    val arr = JSONArray()
                    sorted.forEach { e ->
                        arr.put(
                            JSONObject().apply {
                                put("number", e.phoneNumber)
                                put("key", e.normalizedKey)
                                put("name", e.name)
                                put("ts", e.startTS)
                                put("dur", e.duration)
                                put("type", e.type)
                                put("sim", e.simID)
                            }
                        )
                    }
                    archiveFile(context).writeText(arr.toString())
                }
            } catch (_: Exception) {
            }
        }
    }

    fun getHistoryForNumber(context: Context, phoneNumber: String): List<ArchivedCallEntry> {
        val targetKey = normalizeKey(phoneNumber)
        if (targetKey.isEmpty()) return emptyList()
        synchronized(lock) {
            return loadAllInternal(context)
                .filter { it.normalizedKey == targetKey }
                .sortedByDescending { it.startTS }
        }
    }

    private fun loadAllInternal(context: Context): List<ArchivedCallEntry> {
        val file = archiveFile(context)
        if (!file.exists()) return emptyList()
        val result = mutableListOf<ArchivedCallEntry>()
        try {
            val arr = JSONArray(file.readText())
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val key = obj.optString("key")
                if (key.isNotEmpty()) {
                    result.add(
                        ArchivedCallEntry(
                            phoneNumber = obj.optString("number"),
                            normalizedKey = key,
                            name = obj.optString("name"),
                            startTS = obj.optLong("ts"),
                            duration = obj.optInt("dur"),
                            type = obj.optInt("type"),
                            simID = obj.optInt("sim")
                        )
                    )
                }
            }
        } catch (_: Exception) {
            return emptyList()
        }
        return result
    }
}
