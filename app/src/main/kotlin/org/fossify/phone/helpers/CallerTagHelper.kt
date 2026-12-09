package org.fossify.phone.helpers

import android.content.Context
import android.telephony.PhoneNumberUtils
import org.json.JSONArray
import org.json.JSONObject

data class CallerTag(
    val number: String,
    val normalizedKey: String,
    val tag: String,
    val expiresAtMs: Long // 0L = forever
) {
    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean {
        return expiresAtMs > 0L && nowMs >= expiresAtMs
    }

    fun shortLabel(nowMs: Long = System.currentTimeMillis()): String {
        if (expiresAtMs <= 0L) return tag
        val remMs = (expiresAtMs - nowMs).coerceAtLeast(0L)
        val hours = (remMs / 3600_000L).coerceAtLeast(1L)
        val rem = if (hours < 24L) "${hours}h" else "${hours / 24L}d"
        return "$tag · $rem"
    }
}

object CallerTagHelper {
    private const val PREFS_NAME = "onedial_caller_tags"
    private const val KEY_TAGS = "tags_json"

    private fun normalizeKey(number: String): String {
        val digits = number.filter { it.isDigit() }
        return if (digits.length >= 10) digits.takeLast(10) else digits
    }

    fun getAllActiveTags(context: Context): List<CallerTag> {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_TAGS, null) ?: return emptyList()
        val now = System.currentTimeMillis()
        val active = mutableListOf<CallerTag>()
        var hadExpired = false
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val item = CallerTag(
                    number = obj.optString("number"),
                    normalizedKey = obj.optString("key"),
                    tag = obj.optString("tag"),
                    expiresAtMs = obj.optLong("expiresAtMs", 0L)
                )
                if (item.isExpired(now)) {
                    hadExpired = true
                } else if (item.normalizedKey.isNotEmpty() && item.tag.isNotBlank()) {
                    active.add(item)
                }
            }
        } catch (_: Exception) {
            return emptyList()
        }
        if (hadExpired) {
            saveTags(context, active)
        }
        return active
    }

    fun getActiveTag(context: Context, number: String?): CallerTag? {
        if (number.isNullOrBlank()) return null
        val key = normalizeKey(number)
        if (key.isEmpty()) return null
        return getAllActiveTags(context).firstOrNull { item ->
            item.normalizedKey == key ||
                @Suppress("DEPRECATION")
                PhoneNumberUtils.compare(item.number, number)
        }
    }

    fun setTag(context: Context, number: String, tag: String, durationMs: Long) {
        val key = normalizeKey(number)
        val trimmed = tag.trim()
        if (key.isEmpty() || trimmed.isEmpty()) return
        val expiresAtMs = if (durationMs <= 0L) 0L else System.currentTimeMillis() + durationMs
        val updated = getAllActiveTags(context)
            .filterNot { it.normalizedKey == key }
            .toMutableList()
        updated.add(CallerTag(number = number, normalizedKey = key, tag = trimmed, expiresAtMs = expiresAtMs))
        saveTags(context, updated)
    }

    fun removeTag(context: Context, number: String) {
        val key = normalizeKey(number)
        if (key.isEmpty()) return
        val updated = getAllActiveTags(context).filterNot { it.normalizedKey == key }
        saveTags(context, updated)
    }

    private fun saveTags(context: Context, tags: List<CallerTag>) {
        val arr = JSONArray()
        tags.forEach { t ->
            arr.put(
                JSONObject().apply {
                    put("number", t.number)
                    put("key", t.normalizedKey)
                    put("tag", t.tag)
                    put("expiresAtMs", t.expiresAtMs)
                }
            )
        }
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_TAGS, arr.toString())
            .apply()
    }
}
