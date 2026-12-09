package org.fossify.phone.fragments

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.CallLog
import android.util.AttributeSet
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import org.fossify.commons.extensions.baseConfig
import org.fossify.commons.extensions.beGone
import org.fossify.commons.extensions.beGoneIf
import org.fossify.commons.extensions.beVisible
import org.fossify.commons.extensions.getMyContactsCursor
import org.fossify.commons.extensions.hasPermission
import org.fossify.commons.extensions.isVisible
import org.fossify.commons.extensions.underlineText
import org.fossify.commons.helpers.ContactsHelper
import org.fossify.commons.helpers.MyContactsContentProvider
import org.fossify.commons.helpers.PERMISSION_READ_CALL_LOG
import org.fossify.commons.helpers.SMT_PRIVATE
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.models.contacts.Contact
import org.fossify.phone.R
import org.fossify.phone.activities.MainActivity
import org.fossify.phone.activities.SimpleActivity
import org.fossify.phone.adapters.CallRecordingsAdapter
import org.fossify.phone.adapters.RecentCallsAdapter
import org.fossify.phone.databinding.FragmentRecentsBinding
import org.fossify.phone.extensions.config
import org.fossify.phone.extensions.runAfterAnimations
import org.fossify.phone.extensions.startAddContactIntent
import org.fossify.phone.extensions.startCallWithConfirmationCheck
import org.fossify.phone.extensions.startContactDetailsIntent
import org.fossify.phone.helpers.CallRecordingsHelper
import org.fossify.phone.helpers.RecentsHelper
import org.fossify.phone.interfaces.RefreshItemsListener
import org.fossify.phone.models.CallLogItem
import org.fossify.phone.models.RecentCall

class RecentsFragment(
    context: Context, attributeSet: AttributeSet,
) : MyViewPagerFragment<MyViewPagerFragment.RecentsInnerBinding>(context, attributeSet), RefreshItemsListener {

    companion object {
        private const val FILTER_ALL = 0
        private const val FILTER_MISSED = 1
        private const val FILTER_RECORDINGS = 2
    }

    private lateinit var binding: FragmentRecentsBinding
    private var allRecentCalls = listOf<CallLogItem>()
    private var recentsAdapter: RecentCallsAdapter? = null
    private var recordingsAdapter: CallRecordingsAdapter? = null

    private var searchQuery: String? = null
    private var activeFilterMode: Int = FILTER_ALL
    private var recentsHelper = RecentsHelper(context)

    override fun onFinishInflate() {
        super.onFinishInflate()
        binding = FragmentRecentsBinding.bind(this)
        innerBinding = RecentsInnerBinding(binding)
    }

    override fun setupFragment() {
        val placeholderResId = if (context.hasPermission(PERMISSION_READ_CALL_LOG)) {
            R.string.no_previous_calls
        } else {
            R.string.could_not_access_the_call_history
        }

        binding.recentsPlaceholder.text = context.getString(placeholderResId)
        binding.recentsPlaceholder2.apply {
            underlineText()
            setOnClickListener {
                requestCallLogPermission()
            }
        }

        binding.recentsFilterAll.setOnClickListener {
            if (activeFilterMode != FILTER_ALL) {
                activeFilterMode = FILTER_ALL
                CallRecordingsHelper.stopPlayback()
                updateFilterPillUI()
                applyCurrentFilters()
            }
        }

        binding.recentsFilterMissed.setOnClickListener {
            if (activeFilterMode != FILTER_MISSED) {
                activeFilterMode = FILTER_MISSED
                CallRecordingsHelper.stopPlayback()
                updateFilterPillUI()
                applyCurrentFilters()
            }
        }

        binding.recentsFilterRecordings.setOnClickListener {
            if (activeFilterMode != FILTER_RECORDINGS) {
                activeFilterMode = FILTER_RECORDINGS
                updateFilterPillUI()
                loadAndShowRecordings()
            }
        }

        val collapseOnScroll = object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy > 12) {
                    (activity as? MainActivity)?.collapseDialpadSheet()
                }
            }
        }
        binding.recentsList.addOnScrollListener(collapseOnScroll)
        binding.recentsRecordingsList.addOnScrollListener(collapseOnScroll)

        updateFilterPillUI()
    }

    private fun updateFilterPillUI() {
        val activeColor = ContextCompat.getColor(context, android.R.color.white)
        val inactiveColor = ContextCompat.getColor(context, R.color.op_text_secondary)

        val pills = listOf(
            binding.recentsFilterAll to FILTER_ALL,
            binding.recentsFilterMissed to FILTER_MISSED,
            binding.recentsFilterRecordings to FILTER_RECORDINGS
        )
        pills.forEach { (view, mode) ->
            if (activeFilterMode == mode) {
                view.setBackgroundResource(R.drawable.bg_oneplus_segment_active)
                view.setTextColor(activeColor)
            } else {
                view.background = null
                view.setTextColor(inactiveColor)
            }
        }

        binding.recentsHeaderTitle.setText(
            if (activeFilterMode == FILTER_RECORDINGS) R.string.tab_recordings else R.string.calls
        )
    }

    private fun hasAudioReadPermission(): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }

    private fun loadAndShowRecordings() {
        binding.recentsList.beGone()
        binding.recentsPlaceholder2.beGone()
        if (!hasAudioReadPermission()) {
            binding.recentsRecordingsList.beGone()
            binding.recentsPlaceholder.text = context.getString(R.string.grant_audio_permission)
            binding.recentsPlaceholder.beVisible()
            (activity as? MainActivity)?.requestAudioPermissionForRecordings()
            return
        }

        ensureBackgroundThread {
            val items = CallRecordingsHelper.loadCallRecordings(context)
            activity?.runOnUiThread {
                if (activeFilterMode != FILTER_RECORDINGS) return@runOnUiThread
                if (items.isEmpty()) {
                    binding.recentsRecordingsList.beGone()
                    binding.recentsPlaceholder.text = context.getString(R.string.no_recordings_found)
                    binding.recentsPlaceholder.beVisible()
                } else {
                    binding.recentsPlaceholder.beGone()
                    binding.recentsRecordingsList.beVisible()
                    if (recordingsAdapter == null) {
                        recordingsAdapter = CallRecordingsAdapter(items) { recording ->
                            CallRecordingsHelper.togglePlayback(context, recording.uri) {
                                activity?.runOnUiThread {
                                    recordingsAdapter?.notifyDataSetChanged()
                                }
                            }
                        }
                        binding.recentsRecordingsList.adapter = recordingsAdapter
                    } else {
                        recordingsAdapter?.updateItems(items)
                    }
                }
            }
        }
    }

    fun onAudioPermissionResult(granted: Boolean) {
        if (activeFilterMode == FILTER_RECORDINGS) {
            if (granted) {
                loadAndShowRecordings()
            } else {
                binding.recentsPlaceholder.text = context.getString(R.string.grant_audio_permission)
                binding.recentsPlaceholder.beVisible()
            }
        }
    }

    private fun getBaseFilteredCalls(): List<CallLogItem> {
        return if (activeFilterMode == FILTER_MISSED) {
            allRecentCalls.filter { item ->
                item is RecentCall && item.type == CallLog.Calls.MISSED_TYPE
            }
        } else {
            allRecentCalls
        }
    }

    private fun applyCurrentFilters() {
        if (activeFilterMode == FILTER_RECORDINGS) {
            loadAndShowRecordings()
            return
        }
        binding.recentsRecordingsList.beGone()
        binding.recentsPlaceholder.text = context.getString(
            if (context.hasPermission(PERMISSION_READ_CALL_LOG)) R.string.no_previous_calls else R.string.could_not_access_the_call_history
        )
        if (searchQuery.isNullOrEmpty()) {
            val filtered = getBaseFilteredCalls()
            showOrHidePlaceholder(filtered.isEmpty())
            binding.recentsList.beGoneIf(filtered.isEmpty())
            recentsAdapter?.updateItems(filtered)
        } else {
            updateSearchResult()
        }
    }

    fun getLastCalledNumber(): String {
        return allRecentCalls.filterIsInstance<RecentCall>().firstOrNull()?.phoneNumber.orEmpty()
    }

    override fun setupColors(textColor: Int, primaryColor: Int, properPrimaryColor: Int) {
        binding.recentsPlaceholder.setTextColor(textColor)
        binding.recentsPlaceholder2.setTextColor(properPrimaryColor)
        binding.recentsHeaderTitle.setTextColor(textColor)

        recentsAdapter?.apply {
            updateTextColor(textColor)
            initDrawables()
        }
    }

    override fun refreshItems(invalidate: Boolean, callback: (() -> Unit)?) {
        if (invalidate) {
            allRecentCalls = emptyList()
        }

        refreshCallLog(loadAll = false) {
            binding.recentsList.runAfterAnimations {
                refreshCallLog(loadAll = true)
            }
        }
    }

    override fun onSearchClosed() {
        searchQuery = null
        applyCurrentFilters()
    }

    override fun onSearchQueryChanged(text: String) {
        searchQuery = text
        updateSearchResult()
    }

    @Suppress("UNCHECKED_CAST")
    private fun updateSearchResult() {
        ensureBackgroundThread {
            val rawQuery = searchQuery.orEmpty().trim()
            val fixedText = rawQuery.replace("\\s+".toRegex(), " ")
            val lowerQuery = fixedText.lowercase()
            val digitsOnly = fixedText.filter { it.isDigit() }

            val recentCalls = allRecentCalls
                .filterIsInstance<RecentCall>()
                .filter { call ->
                    if (activeFilterMode == FILTER_MISSED && call.type != CallLog.Calls.MISSED_TYPE) {
                        return@filter false
                    }
                    if (fixedText.isEmpty()) return@filter true

                    val nameMatch = call.name.contains(fixedText, true)
                    val numberMatch = call.doesContainPhoneNumber(fixedText) ||
                        (digitsOnly.isNotEmpty() && call.phoneNumber.filter { it.isDigit() }.contains(digitsOnly))
                    val t9Match = digitsOnly.length >= 2 && matchesT9(call.name, digitsOnly)
                    val typeMatch = when {
                        lowerQuery == "missed" || "missed".startsWith(lowerQuery) && lowerQuery.length >= 3 ->
                            call.type == CallLog.Calls.MISSED_TYPE
                        lowerQuery == "incoming" || "incoming".startsWith(lowerQuery) && lowerQuery.length >= 3 ->
                            call.type == CallLog.Calls.INCOMING_TYPE
                        lowerQuery == "outgoing" || "outgoing".startsWith(lowerQuery) && lowerQuery.length >= 3 ->
                            call.type == CallLog.Calls.OUTGOING_TYPE
                        lowerQuery == "rejected" || "blocked".startsWith(lowerQuery) && lowerQuery.length >= 3 ->
                            call.type == CallLog.Calls.REJECTED_TYPE || call.type == CallLog.Calls.BLOCKED_TYPE
                        else -> false
                    }
                    nameMatch || numberMatch || t9Match || typeMatch
                }
                .sortedWith(
                    compareByDescending<RecentCall> { it.name.startsWith(fixedText, true) }
                        .thenByDescending { digitsOnly.isNotEmpty() && it.phoneNumber.filter { c -> c.isDigit() }.startsWith(digitsOnly) }
                        .thenByDescending { it.dayCode }
                        .thenByDescending { it.startTS }
                )

            prepareCallLog(recentCalls) {
                activity?.runOnUiThread {
                    showOrHidePlaceholder(recentCalls.isEmpty())
                    binding.recentsList.beGoneIf(recentCalls.isEmpty())
                    recentsAdapter?.updateItems(it, fixedText)
                }
            }
        }
    }

    private fun matchesT9(name: String, digitsQuery: String): Boolean {
        if (name.isBlank() || digitsQuery.isEmpty()) return false
        val t9 = buildString(name.length) {
            for (ch in name.lowercase()) {
                when (ch) {
                    in 'a'..'c' -> append('2')
                    in 'd'..'f' -> append('3')
                    in 'g'..'i' -> append('4')
                    in 'j'..'l' -> append('5')
                    in 'm'..'o' -> append('6')
                    in 'p'..'s' -> append('7')
                    in 't'..'v' -> append('8')
                    in 'w'..'z' -> append('9')
                    in '0'..'9' -> append(ch)
                    ' ' -> append(' ')
                }
            }
        }
        val compact = t9.replace(" ", "")
        if (compact.contains(digitsQuery)) return true
        // Also match initials / word starts (e.g., "26" matches "Aditya Bansal")
        val words = t9.split(' ').filter { it.isNotEmpty() }
        val initials = words.map { it.first() }.joinToString("")
        return initials.contains(digitsQuery) || words.any { it.startsWith(digitsQuery) }
    }

    private fun requestCallLogPermission() {
        activity?.handlePermission(PERMISSION_READ_CALL_LOG) {
            if (it) {
                binding.recentsPlaceholder.text = context.getString(R.string.no_previous_calls)
                binding.recentsPlaceholder2.beGone()
                refreshCallLog()
            }
        }
    }

    private fun showOrHidePlaceholder(show: Boolean) {
        if (show && !binding.progressIndicator.isVisible()) {
            binding.recentsPlaceholder.beVisible()
        } else {
            binding.recentsPlaceholder.beGone()
        }
    }

    private fun gotRecents(recents: List<CallLogItem>) {
        binding.progressIndicator.hide()
        if (recents.isEmpty()) {
            binding.apply {
                showOrHidePlaceholder(true)
                recentsPlaceholder2.beGoneIf(context.hasPermission(PERMISSION_READ_CALL_LOG))
                recentsList.beGone()
            }
        } else {
            binding.apply {
                showOrHidePlaceholder(false)
                recentsPlaceholder2.beGone()
                recentsList.beVisible()
            }

            if (binding.recentsList.adapter == null) {
                recentsAdapter = RecentCallsAdapter(
                    activity = activity as SimpleActivity,
                    recyclerView = binding.recentsList,
                    refreshItemsListener = this,
                    showOverflowMenu = true,
                    itemDelete = { deleted ->
                        allRecentCalls = allRecentCalls.filter { it !in deleted }
                    },
                    itemClick = {
                        val recentCall = it as RecentCall
                        activity?.startCallWithConfirmationCheck(recentCall.phoneNumber, recentCall.name)
                    },
                    profileIconClick = {
                        val recentCall = it as RecentCall
                        val contact = findContactByCall(recentCall)
                        if (contact != null) {
                            activity?.startContactDetailsIntent(contact)
                        } else {
                            activity?.startAddContactIntent(recentCall.phoneNumber)
                        }
                    }
                )

                binding.recentsList.adapter = recentsAdapter
                recentsAdapter?.updateItems(recents)
            } else {
                recentsAdapter?.updateItems(recents)
            }
        }
    }

    private fun refreshCallLog(loadAll: Boolean = false, callback: (() -> Unit)? = null) {
        getRecentCalls(loadAll) {
            allRecentCalls = it
            if (activeFilterMode == FILTER_RECORDINGS) {
                callback?.invoke()
                return@getRecentCalls
            }
            if (searchQuery.isNullOrEmpty()) {
                val filtered = getBaseFilteredCalls()
                activity?.runOnUiThread { gotRecents(filtered) }
            } else {
                updateSearchResult()
            }

            callback?.invoke()
        }
    }

    private fun getRecentCalls(loadAll: Boolean, callback: (List<CallLogItem>) -> Unit) {
        val queryCount = if (loadAll) Int.MAX_VALUE else RecentsHelper.QUERY_LIMIT
        val existingRecentCalls = allRecentCalls.filterIsInstance<RecentCall>()

        with(recentsHelper) {
            if (context.config.groupSubsequentCalls) {
                getGroupedRecentCalls(existingRecentCalls, queryCount) {
                    prepareCallLog(it, callback)
                }
            } else {
                getRecentCalls(existingRecentCalls, queryCount) {
                    prepareCallLog(it, callback)
                }
            }
        }
    }

    private fun prepareCallLog(calls: List<RecentCall>, callback: (List<CallLogItem>) -> Unit) {
        if (calls.isEmpty()) {
            callback(emptyList())
            return
        }

        ContactsHelper(context).getContacts(showOnlyContactsWithNumbers = true) { contacts ->
            ensureBackgroundThread {
                val privateContacts = getPrivateContacts()
                val updatedCalls = updateNamesIfEmpty(
                    calls = maybeFilterPrivateCalls(calls, privateContacts),
                    contacts = contacts,
                    privateContacts = privateContacts
                )

                callback(
                    groupCallsByDate(updatedCalls)
                )
            }
        }
    }

    private fun getPrivateContacts(): ArrayList<Contact> {
        val privateCursor = context.getMyContactsCursor(favoritesOnly = false, withPhoneNumbersOnly = true)
        return MyContactsContentProvider.getContacts(context, privateCursor)
    }

    private fun maybeFilterPrivateCalls(calls: List<RecentCall>, privateContacts: List<Contact>): List<RecentCall> {
        val ignoredSources = context.baseConfig.ignoredContactSources
        return if (SMT_PRIVATE in ignoredSources) {
            val privateNumbers = privateContacts.flatMap { it.phoneNumbers }.map { it.value }
            calls.filterNot { it.phoneNumber in privateNumbers }
        } else {
            calls
        }
    }

    private fun updateNamesIfEmpty(calls: List<RecentCall>, contacts: List<Contact>, privateContacts: List<Contact>): List<RecentCall> {
        if (calls.isEmpty()) return mutableListOf()

        val contactsWithNumbers = contacts.filter { it.phoneNumbers.isNotEmpty() }
        return calls.map { call ->
            if (call.phoneNumber == call.name) {
                val privateContact = privateContacts.firstOrNull { it.doesContainPhoneNumber(call.phoneNumber) }
                val contact = contactsWithNumbers.firstOrNull { it.phoneNumbers.first().normalizedNumber == call.phoneNumber }

                when {
                    privateContact != null -> withUpdatedName(call = call, name = privateContact.getNameToDisplay())
                    contact != null -> withUpdatedName(call = call, name = contact.getNameToDisplay())
                    else -> call
                }
            } else {
                call
            }
        }
    }

    private fun withUpdatedName(call: RecentCall, name: String): RecentCall {
        return call.copy(
            name = name,
            groupedCalls = call.groupedCalls
                ?.map { it.copy(name = name) }
                ?.toMutableList()
                ?.ifEmpty { null }
        )
    }

    private fun groupCallsByDate(recentCalls: List<RecentCall>): MutableList<CallLogItem> {
        val callLog = mutableListOf<CallLogItem>()
        var lastDayCode = ""
        for (call in recentCalls) {
            val currentDayCode = call.dayCode
            if (currentDayCode != lastDayCode) {
                callLog += CallLogItem.Date(timestamp = call.startTS, dayCode = currentDayCode)
                lastDayCode = currentDayCode
            }

            callLog += call
        }

        return callLog
    }

    private fun findContactByCall(recentCall: RecentCall): Contact? {
        return (activity as MainActivity).cachedContacts.find { it.name == recentCall.name && it.doesHavePhoneNumber(recentCall.phoneNumber) }
    }
}
