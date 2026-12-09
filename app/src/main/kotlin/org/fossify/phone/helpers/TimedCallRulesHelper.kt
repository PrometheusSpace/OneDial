package org.fossify.phone.helpers

import android.content.Context
import android.os.Build
import android.telephony.PhoneNumberUtils
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

enum class TimedRuleMode {
    IGNORE,
    BLOCK
}

data class TimedCallRule(
    val number: String,
    val normalizedKey: String,
    val mode: TimedRuleMode,
    val expiresAtMs: Long // 0L = forever
) {
    fun isExpired(nowMs: Long = System.currentTimeMillis()): Boolean {
        return expiresAtMs > 0L && nowMs >= expiresAtMs
    }

    fun remainingLabel(nowMs: Long = System.currentTimeMillis()): String {
        if (expiresAtMs <= 0L) return "Forever"
        val remMs = (expiresAtMs - nowMs).coerceAtLeast(0L)
        val totalMins = (remMs / 60_000L).coerceAtLeast(1L)
        return when {
            totalMins < 60L -> "${totalMins}m left"
            totalMins < 24L * 60L -> "${totalMins / 60L}h left"
            else -> "${totalMins / (24L * 60L)}d left"
        }
    }
}

object TimedCallRulesHelper {
    private const val PREFS_NAME = "onedial_timed_call_rules"
    private const val KEY_RULES = "rules_json"

    fun normalizeNumberKey(number: String): String {
        val digits = number.filter { it.isDigit() }
        return if (digits.length >= 10) digits.takeLast(10) else digits
    }

    fun getAllActiveRules(context: Context): List<TimedCallRule> {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_RULES, null) ?: return emptyList()
        val now = System.currentTimeMillis()
        val active = mutableListOf<TimedCallRule>()
        var hadExpired = false
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val rule = TimedCallRule(
                    number = obj.optString("number"),
                    normalizedKey = obj.optString("key"),
                    mode = if (obj.optString("mode") == TimedRuleMode.IGNORE.name) TimedRuleMode.IGNORE else TimedRuleMode.BLOCK,
                    expiresAtMs = obj.optLong("expiresAtMs", 0L)
                )
                if (rule.isExpired(now)) {
                    hadExpired = true
                } else if (rule.normalizedKey.isNotEmpty()) {
                    active.add(rule)
                }
            }
        } catch (_: Exception) {
            return emptyList()
        }

        if (hadExpired) {
            saveRules(context, active)
        }
        return active
    }

    fun getActiveRule(context: Context, number: String?): TimedCallRule? {
        if (number.isNullOrBlank()) return null
        val targetKey = normalizeNumberKey(number)
        if (targetKey.isEmpty()) return null
        return getAllActiveRules(context).firstOrNull { rule ->
            rule.normalizedKey == targetKey ||
                @Suppress("DEPRECATION")
                PhoneNumberUtils.compare(rule.number, number)
        }
    }

    fun setRule(context: Context, number: String, mode: TimedRuleMode, durationMs: Long) {
        val key = normalizeNumberKey(number)
        if (key.isEmpty()) return
        val expiresAtMs = if (durationMs <= 0L) 0L else System.currentTimeMillis() + durationMs
        val current = getAllActiveRules(context)
            .filterNot { it.normalizedKey == key }
            .toMutableList()
        current.add(TimedCallRule(number = number, normalizedKey = key, mode = mode, expiresAtMs = expiresAtMs))
        saveRules(context, current)
    }

    fun removeRule(context: Context, number: String) {
        val key = normalizeNumberKey(number)
        if (key.isEmpty()) return
        val updated = getAllActiveRules(context).filterNot { it.normalizedKey == key }
        saveRules(context, updated)
    }

    private fun saveRules(context: Context, rules: List<TimedCallRule>) {
        val arr = JSONArray()
        rules.forEach { rule ->
            arr.put(
                JSONObject().apply {
                    put("number", rule.number)
                    put("key", rule.normalizedKey)
                    put("mode", rule.mode.name)
                    put("expiresAtMs", rule.expiresAtMs)
                }
            )
        }
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_RULES, arr.toString())
            .apply()
    }

    fun supportsSilenceCall(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
}
