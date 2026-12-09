package org.fossify.phone.helpers

import android.content.Context
import android.telephony.PhoneNumberUtils
import org.json.JSONArray
import org.json.JSONObject

data class PinnedCaller(
    val number: String,
    val normalizedKey: String,
    val name: String
)

object PinnedCallersHelper {
    private const val PREFS_NAME = "onedial_pinned_callers"
    private const val KEY_PINNED = "pinned_json"

    private fun normalizeKey(number: String): String {
        val digits = number.filter { it.isDigit() }
        return if (digits.length >= 10) digits.takeLast(10) else digits
    }

    fun getAllPinned(context: Context): List<PinnedCaller> {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PINNED, null) ?: return emptyList()
        val result = mutableListOf<PinnedCaller>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val key = obj.optString("key")
                if (key.isNotEmpty()) {
                    result.add(
                        PinnedCaller(
                            number = obj.optString("number"),
                            normalizedKey = key,
                            name = obj.optString("name")
                        )
                    )
                }
            }
        } catch (_: Exception) {
            return emptyList()
        }
        return result
    }

    fun isPinned(context: Context, number: String?): Boolean {
        if (number.isNullOrBlank()) return false
        val key = normalizeKey(number)
        if (key.isEmpty()) return false
        return getAllPinned(context).any {
            it.normalizedKey == key ||
                @Suppress("DEPRECATION")
                PhoneNumberUtils.compare(it.number, number)
        }
    }

    fun togglePin(context: Context, number: String, name: String): Boolean {
        val key = normalizeKey(number)
        if (key.isEmpty()) return false
        val current = getAllPinned(context).toMutableList()
        val existingIdx = current.indexOfFirst { it.normalizedKey == key }
        val nowPinned = if (existingIdx >= 0) {
            current.removeAt(existingIdx)
            false
        } else {
            current.add(0, PinnedCaller(number = number, normalizedKey = key, name = name.ifBlank { number }))
            true
        }
        val arr = JSONArray()
        current.forEach { p ->
            arr.put(
                JSONObject().apply {
                    put("number", p.number)
                    put("key", p.normalizedKey)
                    put("name", p.name)
                }
            )
        }
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PINNED, arr.toString())
            .apply()
        return nowPinned
    }
}
