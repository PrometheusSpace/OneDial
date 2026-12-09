package org.fossify.phone.services

import android.os.Build
import android.telecom.Call
import android.telecom.CallScreeningService
import org.fossify.commons.extensions.baseConfig
import org.fossify.commons.extensions.getMyContactsCursor
import org.fossify.commons.extensions.isNumberBlocked
import org.fossify.commons.helpers.ContactLookupResult
import org.fossify.commons.helpers.SimpleContactsHelper
import org.fossify.phone.helpers.TimedCallRulesHelper
import org.fossify.phone.helpers.TimedRuleMode

class SimpleCallScreeningService : CallScreeningService() {

    override fun onScreenCall(callDetails: Call.Details) {
        val number = callDetails.handle?.schemeSpecificPart

        // 1. Check timed Ignore (no ring) & timed Block rules first — both always logged in Call Log
        val timedRule = TimedCallRulesHelper.getActiveRule(this, number)
        if (timedRule != null) {
            when (timedRule.mode) {
                TimedRuleMode.IGNORE -> respondToCall(callDetails, isBlocked = false, isSilenced = true)
                TimedRuleMode.BLOCK -> respondToCall(callDetails, isBlocked = true, isSilenced = false)
            }
            return
        }

        // 2. Fallback to permanent blocked numbers & unknown/hidden settings (always logged in Call Log)
        when {
            number != null && isNumberBlocked(number) -> {
                respondToCall(callDetails, isBlocked = true, isSilenced = false)
            }

            number != null && baseConfig.blockUnknownNumbers -> {
                val privateCursor = getMyContactsCursor(favoritesOnly = false, withPhoneNumbersOnly = true)
                val result = SimpleContactsHelper(this).existsSync(number, privateCursor)
                respondToCall(callDetails, isBlocked = result == ContactLookupResult.NotFound, isSilenced = false)
            }

            number == null && baseConfig.blockHiddenNumbers -> {
                respondToCall(callDetails, isBlocked = true, isSilenced = false)
            }

            else -> {
                respondToCall(callDetails, isBlocked = false, isSilenced = false)
            }
        }
    }

    private fun respondToCall(callDetails: Call.Details, isBlocked: Boolean, isSilenced: Boolean) {
        val builder = CallResponse.Builder()
            .setDisallowCall(isBlocked)
            .setRejectCall(isBlocked)
            // Always keep both Ignored and Blocked calls in the Call Log
            .setSkipCallLog(false)
            .setSkipNotification(false)

        if (isSilenced && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setSilenceCall(true)
        }

        respondToCall(callDetails, builder.build())
    }
}
