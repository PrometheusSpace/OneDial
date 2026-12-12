package org.fossify.phone.fragments

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.provider.CallLog
import android.util.AttributeSet
import android.view.ContextThemeWrapper
import android.view.Gravity
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import org.fossify.commons.dialogs.RadioGroupDialog
import org.fossify.commons.extensions.baseConfig
import org.fossify.commons.extensions.beGone
import org.fossify.commons.extensions.beGoneIf
import org.fossify.commons.extensions.beVisible
import org.fossify.commons.extensions.getMyContactsCursor
import org.fossify.commons.extensions.getPopupMenuTheme
import org.fossify.commons.extensions.hasPermission
import org.fossify.commons.extensions.isVisible
import org.fossify.commons.extensions.launchSendSMSIntent
import org.fossify.commons.extensions.underlineText
import org.fossify.commons.helpers.ContactsHelper
import org.fossify.commons.helpers.MyContactsContentProvider
import org.fossify.commons.helpers.PERMISSION_READ_CALL_LOG
import org.fossify.commons.helpers.SMT_PRIVATE
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.models.RadioItem
import org.fossify.commons.models.contacts.Contact
import org.fossify.phone.R
import org.fossify.phone.activities.MainActivity
import org.fossify.phone.activities.SettingsActivity
import org.fossify.phone.activities.SimpleActivity
import org.fossify.phone.adapters.RecentCallsAdapter
import org.fossify.phone.databinding.FragmentRecentsBinding
import org.fossify.phone.extensions.config
import org.fossify.phone.extensions.runAfterAnimations
import org.fossify.phone.extensions.startAddContactIntent
import org.fossify.phone.extensions.startCallWithConfirmationCheck
import org.fossify.phone.extensions.startContactDetailsIntent
import org.fossify.phone.helpers.CallHistoryArchiveHelper
import org.fossify.phone.helpers.CallRecordingsHelper
import org.fossify.phone.helpers.CallerTagHelper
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
        private const val FILTER_INCOMING = 2
        private const val FILTER_OUTGOING = 3
        private const val FILTER_SIM1 = 4
        private const val FILTER_SIM2 = 5
        private const val FILTER_TAGGED = 6
        private const val FILTER_TOGGLE_CLUBBING = 99
        private const val SORT_NEWEST = 200
        private const val SORT_LONGEST = 201
    }

    private lateinit var binding: FragmentRecentsBinding
    private var allRecentCalls = listOf<CallLogItem>()
    private var recentsAdapter: RecentCallsAdapter? = null
    private var swipeHelperAttached = false

    private var searchQuery: String? = null
    private var activeFilterMode: Int = FILTER_ALL
    private var activeSortMode: Int = SORT_NEWEST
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

        binding.recentsFilterChip.setOnClickListener {
            showCallLogFilterDialog()
        }

        binding.recentsSettingsBtn.setOnClickListener {
            activity?.startActivity(Intent(activity, SettingsActivity::class.java))
        }

        binding.recentsOneplusHeader.setOnClickListener {
            (activity as? MainActivity)?.collapseDialpadSheet()
        }

        val collapseOnScroll = object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy > 12) {
                    (activity as? MainActivity)?.collapseDialpadSheet()
                }
            }
        }
        binding.recentsList.addOnScrollListener(collapseOnScroll)
        attachSwipeActions()

        updateFilterPillUI()
    }

    private fun attachSwipeActions() {
        if (swipeHelperAttached) return
        swipeHelperAttached = true
        val callPaint = Paint().apply { color = Color.parseColor("#2E7D32") }
        val smsPaint = Paint().apply { color = Color.parseColor("#1565C0") }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 14f * resources.displayMetrics.density
            isFakeBoldText = true
        }

        val callback = object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT) {
            override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder) = false

            override fun getSwipeDirs(rv: RecyclerView, vh: RecyclerView.ViewHolder): Int {
                val pos = vh.bindingAdapterPosition
                val item = recentsAdapter?.currentList?.getOrNull(pos)
                return if (item is RecentCall && !item.isUnknownNumber && recentsAdapter?.isRowExpanded(item.id) != true) {
                    ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT
                } else {
                    0
                }
            }

            override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {
                val pos = vh.bindingAdapterPosition
                val item = recentsAdapter?.currentList?.getOrNull(pos) as? RecentCall
                recentsAdapter?.notifyItemChanged(pos)
                if (item != null && !item.isUnknownNumber) {
                    if (direction == ItemTouchHelper.RIGHT) {
                        activity?.startCallWithConfirmationCheck(item.phoneNumber, item.name)
                    } else if (direction == ItemTouchHelper.LEFT) {
                        activity?.launchSendSMSIntent(item.phoneNumber)
                    }
                }
            }

            override fun onChildDraw(
                c: Canvas,
                rv: RecyclerView,
                vh: RecyclerView.ViewHolder,
                dX: Float,
                dY: Float,
                actionState: Int,
                isCurrentlyActive: Boolean
            ) {
                val itemView = vh.itemView
                val pad = 24f * resources.displayMetrics.density
                val textY = itemView.top + (itemView.height / 2f) + (textPaint.textSize / 3f)
                if (dX > 20f) {
                    c.drawRect(itemView.left.toFloat(), itemView.top.toFloat(), itemView.left + dX, itemView.bottom.toFloat(), callPaint)
                    c.drawText("CALL", itemView.left + pad, textY, textPaint)
                } else if (dX < -20f) {
                    c.drawRect(itemView.right + dX, itemView.top.toFloat(), itemView.right.toFloat(), itemView.bottom.toFloat(), smsPaint)
                    val label = "SMS"
                    c.drawText(label, itemView.right - pad - textPaint.measureText(label), textY, textPaint)
                }
                super.onChildDraw(c, rv, vh, dX, dY, actionState, isCurrentlyActive)
            }
        }
        ItemTouchHelper(callback).attachToRecyclerView(binding.recentsList)
    }

    fun showCallLogFilterDialog() {
        val act = activity ?: return
        val popup = PopupMenu(ContextThemeWrapper(act, act.getPopupMenuTheme()), binding.recentsFilterChip, Gravity.END)
        val m = popup.menu
        fun label(id: Int, text: String, selected: Boolean) = if (selected) "✓  $text" else "     $text"
        m.add(0, FILTER_ALL, 0, label(FILTER_ALL, act.getString(R.string.filter_all_calls), activeFilterMode == FILTER_ALL))
        m.add(0, FILTER_MISSED, 1, label(FILTER_MISSED, act.getString(R.string.filter_missed_calls), activeFilterMode == FILTER_MISSED))
        m.add(0, FILTER_INCOMING, 2, label(FILTER_INCOMING, act.getString(R.string.filter_incoming_calls), activeFilterMode == FILTER_INCOMING))
        m.add(0, FILTER_OUTGOING, 3, label(FILTER_OUTGOING, act.getString(R.string.filter_outgoing_calls), activeFilterMode == FILTER_OUTGOING))
        m.add(0, FILTER_SIM1, 4, label(FILTER_SIM1, act.getString(R.string.filter_sim1_calls), activeFilterMode == FILTER_SIM1))
        m.add(0, FILTER_SIM2, 5, label(FILTER_SIM2, act.getString(R.string.filter_sim2_calls), activeFilterMode == FILTER_SIM2))
        m.add(0, FILTER_TAGGED, 6, label(FILTER_TAGGED, act.getString(R.string.filter_tagged_calls), activeFilterMode == FILTER_TAGGED))
        m.add(1, SORT_NEWEST, 7, label(SORT_NEWEST, "Sort: Newest", activeSortMode == SORT_NEWEST))
        m.add(1, SORT_LONGEST, 8, label(SORT_LONGEST, "Sort: Longest", activeSortMode == SORT_LONGEST))
        val clubbingText = if (act.config.groupSubsequentCalls) "Clubbing: ON" else "Clubbing: OFF"
        m.add(2, FILTER_TOGGLE_CLUBBING, 9, "     $clubbingText")

        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                FILTER_TOGGLE_CLUBBING -> {
                    act.config.groupSubsequentCalls = !act.config.groupSubsequentCalls
                    refreshItems(invalidate = true)
                }
                SORT_NEWEST, SORT_LONGEST -> {
                    activeSortMode = item.itemId
                    updateFilterPillUI()
                    applyCurrentFilters()
                }
                else -> {
                    activeFilterMode = item.itemId
                    updateFilterPillUI()
                    applyCurrentFilters()
                }
            }
            true
        }
        popup.show()
    }

    private fun updateFilterPillUI() {
        val chipLabelRes = when (activeFilterMode) {
            FILTER_MISSED -> R.string.filter_missed_calls
            FILTER_INCOMING -> R.string.filter_incoming_calls
            FILTER_OUTGOING -> R.string.filter_outgoing_calls
            FILTER_SIM1 -> R.string.filter_sim1_calls
            FILTER_SIM2 -> R.string.filter_sim2_calls
            FILTER_TAGGED -> R.string.filter_tagged_calls
            else -> R.string.filter_all_calls
        }
        val base = if (activeFilterMode == FILTER_ALL) "Filter & Sort" else context.getString(chipLabelRes)
        val sortTag = if (activeSortMode == SORT_LONGEST) " · Longest" else ""
        binding.recentsFilterChip.text = "$base$sortTag ▾"
    }

    private fun matchesActiveFilter(call: RecentCall): Boolean {
        return when (activeFilterMode) {
            FILTER_MISSED -> call.type == CallLog.Calls.MISSED_TYPE
            FILTER_INCOMING -> call.type == CallLog.Calls.INCOMING_TYPE
            FILTER_OUTGOING -> call.type == CallLog.Calls.OUTGOING_TYPE
            FILTER_SIM1 -> call.simID == 1
            FILTER_SIM2 -> call.simID == 2
            FILTER_TAGGED -> CallerTagHelper.getActiveTag(context, call.phoneNumber) != null
            else -> true
        }
    }

    private fun getBaseFilteredCalls(): List<CallLogItem> {
        if (activeFilterMode == FILTER_ALL && activeSortMode == SORT_NEWEST) return allRecentCalls
        val matched = allRecentCalls
            .filterIsInstance<RecentCall>()
            .filter { matchesActiveFilter(it) }
        return if (activeSortMode == SORT_LONGEST) {
            matched.sortedByDescending { it.duration }
        } else {
            matched
        }
    }

    private fun applyCurrentFilters() {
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

            // Flatten grouped calls during search so every individual call is easy to find unclubbed
            val recentCalls = allRecentCalls
                .filterIsInstance<RecentCall>()
                .flatMap { call -> call.groupedCalls?.map { it.copy(groupedCalls = null) } ?: listOf(call) }
                .filter { call ->
                    if (!matchesActiveFilter(call)) {
                        return@filter false
                    }
                    if (fixedText.isEmpty()) return@filter true

                    val nameMatch = call.name.contains(fixedText, true)
                    val tagMatch = CallerTagHelper.getActiveTag(context, call.phoneNumber)?.tag?.contains(fixedText, true) == true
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
                        lowerQuery == "sim1" || lowerQuery == "sim 1" -> call.simID == 1
                        lowerQuery == "sim2" || lowerQuery == "sim 2" -> call.simID == 2
                        else -> false
                    }
                    nameMatch || tagMatch || numberMatch || t9Match || typeMatch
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
                        (activity as? MainActivity)?.collapseDialpadSheet()
                        recentsAdapter?.toggleExpanded(recentCall.id)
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
                CallHistoryArchiveHelper.archiveCalls(context, updatedCalls)
                CallRecordingsHelper.getCachedRecordings(context, forceRefresh = false)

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
