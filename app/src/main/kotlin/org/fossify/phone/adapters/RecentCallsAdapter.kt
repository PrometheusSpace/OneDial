package org.fossify.phone.adapters

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.CallLog.Calls
import androidx.core.content.ContextCompat
import android.text.SpannableString
import android.text.TextUtils
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.Menu
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import androidx.appcompat.widget.PopupMenu
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.animation.DecelerateInterpolator
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.SimpleItemAnimator
import com.bumptech.glide.Glide
import com.google.i18n.phonenumbers.NumberParseException
import com.google.i18n.phonenumbers.PhoneNumberUtil
import com.google.i18n.phonenumbers.Phonenumber
import com.google.i18n.phonenumbers.geocoding.PhoneNumberOfflineGeocoder
import org.fossify.commons.adapters.MyRecyclerViewListAdapter
import org.fossify.commons.dialogs.ConfirmationDialog
import org.fossify.commons.dialogs.RadioGroupDialog
import org.fossify.commons.extensions.addBlockedNumber
import org.fossify.commons.extensions.adjustAlpha
import org.fossify.commons.extensions.adjustForContrast
import org.fossify.commons.extensions.applyColorFilter
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.commons.extensions.copyToClipboard
import org.fossify.commons.extensions.formatDateOrTime
import org.fossify.commons.extensions.formatPhoneNumber
import org.fossify.commons.extensions.formatSecondsToShortTimeString
import org.fossify.commons.extensions.formatTime
import org.fossify.commons.extensions.getColoredDrawableWithColor
import org.fossify.commons.extensions.getContrastColor
import org.fossify.commons.extensions.getPopupMenuTheme
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.extensions.getTextSize
import org.fossify.commons.extensions.highlightTextPart
import org.fossify.commons.extensions.launchSendSMSIntent
import org.fossify.commons.extensions.setupViewBackground
import org.fossify.commons.extensions.toast
import org.fossify.commons.helpers.PERMISSION_WRITE_CALL_LOG
import org.fossify.commons.helpers.SimpleContactsHelper
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.helpers.isNougatPlus
import org.fossify.commons.helpers.isQPlus
import org.fossify.commons.models.RadioItem
import org.fossify.commons.models.contacts.Contact
import org.fossify.commons.views.MyRecyclerView
import org.fossify.phone.R
import org.fossify.phone.activities.CallDetailsActivity
import org.fossify.phone.activities.MainActivity
import org.fossify.phone.activities.SimpleActivity
import org.fossify.phone.databinding.ItemRecentCallBinding
import org.fossify.phone.databinding.ItemRecentsDateBinding
import org.fossify.phone.dialogs.ShowGroupedCallsDialog
import org.fossify.phone.extensions.areMultipleSIMsAvailable
import org.fossify.phone.extensions.callContactWithSimWithConfirmationCheck
import org.fossify.phone.extensions.config
import org.fossify.phone.extensions.getDayCode
import org.fossify.phone.extensions.startAddContactIntent
import org.fossify.phone.extensions.startCallWithConfirmationCheck
import org.fossify.phone.extensions.startContactDetailsIntent
import org.fossify.phone.helpers.CallRecordingsHelper
import org.fossify.phone.helpers.CallerTagHelper
import org.fossify.phone.helpers.PinnedCallersHelper
import org.fossify.phone.helpers.RecentsHelper
import org.fossify.phone.helpers.TimedCallRulesHelper
import org.fossify.phone.helpers.TimedRuleMode
import org.fossify.phone.interfaces.RefreshItemsListener
import org.fossify.phone.models.CallLogItem
import org.fossify.phone.models.RecentCall
import org.joda.time.DateTime
import java.util.Locale

class RecentCallsAdapter(
    activity: SimpleActivity,
    recyclerView: MyRecyclerView,
    private val refreshItemsListener: RefreshItemsListener?,
    private val showOverflowMenu: Boolean,
    private val itemDelete: (List<RecentCall>) -> Unit = {},
    itemClick: (Any) -> Unit,
    val profileIconClick: ((Any) -> Unit)? = null
) : MyRecyclerViewListAdapter<CallLogItem>(activity, recyclerView, RecentCallsDiffCallback(), itemClick) {

    private lateinit var outgoingCallIcon: Drawable
    private lateinit var incomingCallIcon: Drawable
    private lateinit var incomingMissedCallIcon: Drawable
    var fontSize: Float = activity.getTextSize()
    private val areMultipleSIMsAvailable = activity.areMultipleSIMsAvailable()
    private var missedCallColor = resources.getColor(R.color.color_missed_call)
    private var secondaryTextColor = textColor.adjustAlpha(0.6f)
    private var textToHighlight = ""
    private var durationPadding = resources.getDimension(R.dimen.normal_margin).toInt()
    private var phoneNumberUtilInstance: PhoneNumberUtil = PhoneNumberUtil.getInstance()
    private var phoneNumberOfflineGeocoderInstance: PhoneNumberOfflineGeocoder = PhoneNumberOfflineGeocoder.getInstance()
    private val cachedSimColors = HashMap<Pair<Int,Int>, Int>()
    private var expandedCallId: Int? = null
    private var playingCallId: Int? = null
    private val playerHandler = Handler(Looper.getMainLooper())
    private var activePlayerTicker: Runnable? = null

    fun toggleExpanded(callId: Int) {
        val prevId = expandedCallId
        val nextId = if (prevId == callId) null else callId
        expandedCallId = nextId

        val prevPos = if (prevId != null) currentList.indexOfFirst { it is RecentCall && it.id == prevId } else -1
        val nextPos = if (nextId != null) currentList.indexOfFirst { it is RecentCall && it.id == nextId } else -1

        val transition = AutoTransition().apply {
            duration = 180L
            interpolator = DecelerateInterpolator()
        }
        TransitionManager.beginDelayedTransition(recyclerView, transition)

        if (prevPos >= 0) notifyItemChanged(prevPos)
        if (nextPos >= 0 && nextPos != prevPos) notifyItemChanged(nextPos)
    }

    fun isRowExpanded(callId: Int): Boolean {
        return expandedCallId == callId || playingCallId == callId
    }

    init {
        initDrawables()
        setupDragListener(true)
        setHasStableIds(true)
        (recyclerView.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
    }

    override fun getActionMenuId() = R.menu.cab_recent_calls

    override fun prepareActionMode(menu: Menu) {
        val hasMultipleSIMs = activity.areMultipleSIMsAvailable()
        val selectedItems = getSelectedItems()
        val isOneItemSelected = selectedItems.size == 1
        val selectedNumber = "tel:${getSelectedPhoneNumber()}"

        menu.apply {
            findItem(R.id.cab_call_sim_1).isVisible = hasMultipleSIMs && isOneItemSelected
            findItem(R.id.cab_call_sim_2).isVisible = hasMultipleSIMs && isOneItemSelected
            findItem(R.id.cab_remove_default_sim).isVisible = isOneItemSelected && (activity.config.getCustomSIM(selectedNumber) ?: "") != ""

            findItem(R.id.cab_block_number).title = activity.getString(R.string.block_number)
            findItem(R.id.cab_block_number).isVisible = isNougatPlus()
            findItem(R.id.cab_add_number).isVisible = isOneItemSelected
            findItem(R.id.cab_copy_number).isVisible = isOneItemSelected
            findItem(R.id.cab_show_call_details).isVisible = isOneItemSelected
            findItem(R.id.cab_view_details).isVisible = isOneItemSelected && findContactByCall(selectedItems.first()) != null
        }
    }

    override fun actionItemPressed(id: Int) {
        if (selectedKeys.isEmpty()) {
            return
        }

        when (id) {
            R.id.cab_call_sim_1 -> callContact(true)
            R.id.cab_call_sim_2 -> callContact(false)
            R.id.cab_remove_default_sim -> removeDefaultSIM()
            R.id.cab_block_number -> askConfirmBlock()
            R.id.cab_add_number -> addNumberToContact()
            R.id.cab_send_sms -> sendSMS()
            R.id.cab_show_call_details -> showCallDetails()
            R.id.cab_copy_number -> copyNumber()
            R.id.cab_remove -> askConfirmRemove()
            R.id.cab_select_all -> selectAll()
            R.id.cab_view_details -> launchContactDetailsIntent(findContactByCall(getSelectedItems().first()))
        }
    }

    override fun getItemId(position: Int) = currentList[position].getItemId().toLong()

    override fun getSelectableItemCount() = currentList.filterIsInstance<RecentCall>().size

    override fun getIsItemSelectable(position: Int) = currentList.getOrNull(position) is RecentCall

    override fun getItemSelectionKey(position: Int) = currentList.getOrNull(position)?.getItemId()

    override fun getItemKeyPosition(key: Int) = currentList.indexOfFirst { it.getItemId() == key }

    override fun onActionModeCreated() {}

    override fun onActionModeDestroyed() {}

    override fun getItemViewType(position: Int): Int {
        return when (currentList[position]) {
            is CallLogItem.Date -> VIEW_TYPE_DATE
            is RecentCall -> VIEW_TYPE_CALL
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val viewHolder = when (viewType) {
            VIEW_TYPE_DATE -> RecentCallDateViewHolder(
                ItemRecentsDateBinding.inflate(layoutInflater, parent, false)
            )

            VIEW_TYPE_CALL -> RecentCallViewHolder(
                ItemRecentCallBinding.inflate(layoutInflater, parent, false)
            )

            else -> throw IllegalArgumentException("Unknown view type: $viewType")
        }

        return viewHolder
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val callRecord = currentList[position]
        when (holder) {
            is RecentCallDateViewHolder -> holder.bind(callRecord as CallLogItem.Date)
            is RecentCallViewHolder -> holder.bind(callRecord as RecentCall)
        }

        bindViewHolder(holder)
    }

    override fun onViewRecycled(holder: ViewHolder) {
        super.onViewRecycled(holder)
        if (!activity.isDestroyed && !activity.isFinishing) {
            if (holder is RecentCallViewHolder) {
                Glide.with(activity).clear(holder.binding.itemRecentsImage)
            }
        }
    }

    override fun onDetachedFromRecyclerView(recyclerView: androidx.recyclerview.widget.RecyclerView) {
        activePlayerTicker?.let { playerHandler.removeCallbacks(it) }
        activePlayerTicker = null
        super.onDetachedFromRecyclerView(recyclerView)
    }

    override fun submitList(list: List<CallLogItem>?) {
        val layoutManager = recyclerView.layoutManager!!
        val recyclerViewState = layoutManager.onSaveInstanceState()
        super.submitList(list) {
            layoutManager.onRestoreInstanceState(recyclerViewState)
        }
    }

    fun initDrawables() {
        val theme = activity.theme
        missedCallColor = resources.getColor(R.color.color_missed_call, theme)
        secondaryTextColor = textColor.adjustAlpha(0.6f)

        val outgoingCallColor = resources.getColor(R.color.color_outgoing_call, theme)
        val incomingCallColor = resources.getColor(R.color.color_incoming_call, theme)
        outgoingCallIcon = resources.getColoredDrawableWithColor(R.drawable.ic_call_made_vector, outgoingCallColor)
        incomingCallIcon = resources.getColoredDrawableWithColor(R.drawable.ic_call_received_vector, incomingCallColor)
        incomingMissedCallIcon = resources.getColoredDrawableWithColor(R.drawable.ic_call_missed_vector, missedCallColor)
    }

    private fun callContact(useSimOne: Boolean) {
        val phoneNumber = getSelectedPhoneNumber() ?: return
        val name = getSelectedName() ?: return

        activity.callContactWithSimWithConfirmationCheck(phoneNumber, name, useSimOne)
    }

    private fun callContact() {
        val phoneNumber = getSelectedPhoneNumber() ?: return
        val name = getSelectedName() ?: return

        (activity as SimpleActivity).startCallWithConfirmationCheck(phoneNumber, name)
    }

    private fun removeDefaultSIM() {
        val phoneNumber = getSelectedPhoneNumber() ?: return
        activity.config.removeCustomSIM(phoneNumber)
        finishActMode()
    }

    private fun askConfirmBlock() {
        val numbers = TextUtils.join(", ", getSelectedItems().distinctBy { it.phoneNumber }.map { it.phoneNumber })
        val baseString = R.string.block_confirmation
        val question = String.format(resources.getString(baseString), numbers)

        ConfirmationDialog(activity, question) {
            blockNumbers()
        }
    }

    private fun blockNumbers() {
        if (selectedKeys.isEmpty()) {
            return
        }

        val callsToBlock = getSelectedItems()
        ensureBackgroundThread {
            callsToBlock.map { it.phoneNumber }.forEach { number ->
                activity.addBlockedNumber(number)
            }

            val recentCalls = currentList.toMutableList().also { it.removeAll(callsToBlock) }
            activity.runOnUiThread {
                submitList(recentCalls)
                finishActMode()
            }
        }
    }

    private fun addNumberToContact() {
        val phoneNumber = getSelectedPhoneNumber() ?: return
        activity.startAddContactIntent(phoneNumber)
    }

    private fun sendSMS() {
        val numbers = getSelectedItems().map { it.phoneNumber }
        val recipient = TextUtils.join(";", numbers)
        activity.launchSendSMSIntent(recipient)
    }

    private fun showCallDetails() {
        val recentCall = getSelectedItems().firstOrNull() ?: return
        val recentCalls = recentCall.groupedCalls ?: listOf(recentCall)
        ShowGroupedCallsDialog(activity, recentCalls)
    }

    private fun copyNumber() {
        val recentCall = getSelectedItems().firstOrNull() ?: return
        activity.copyToClipboard(recentCall.phoneNumber)
        finishActMode()
    }

    private fun askConfirmRemove() {
        ConfirmationDialog(activity, activity.getString(R.string.remove_confirmation)) {
            activity.handlePermission(PERMISSION_WRITE_CALL_LOG) {
                removeRecents()
            }
        }
    }

    private fun removeRecents() {
        if (selectedKeys.isEmpty()) {
            return
        }

        val callsToRemove = getSelectedItems()
        val idsToRemove = ArrayList<Int>()
        callsToRemove.forEach {
            idsToRemove.add(it.id)
            it.groupedCalls?.mapTo(idsToRemove) { call -> call.id }
        }

        RecentsHelper(activity).removeRecentCalls(idsToRemove) {
            itemDelete(callsToRemove)
            val recentCalls = currentList.toMutableList().also { it.removeAll(callsToRemove) }
            activity.runOnUiThread {
                refreshItemsListener?.refreshItems()
                submitList(recentCalls)
                finishActMode()
            }
        }
    }

    private fun findContactByCall(recentCall: RecentCall): Contact? {
        return (activity as MainActivity).cachedContacts.find { it.name == recentCall.name && it.doesHavePhoneNumber(recentCall.phoneNumber) }
    }

    private fun launchContactDetailsIntent(contact: Contact?) {
        if (contact != null) {
            activity.startContactDetailsIntent(contact)
        }
    }

    @SuppressLint("NotifyDataSetChanged")
    fun updateItems(newItems: List<CallLogItem>, highlightText: String = "") {
        if (textToHighlight != highlightText) {
            textToHighlight = highlightText
            submitList(newItems) {
                recyclerView.post {
                    notifyDataSetChanged()
                }
            }
            finishActMode()
        } else {
            submitList(newItems)
        }
    }

    private fun getSelectedItems() = currentList.filterIsInstance<RecentCall>()
        .filter { selectedKeys.contains(it.getItemId()) }

    private fun getSelectedPhoneNumber() = getSelectedItems().firstOrNull()?.phoneNumber

    private fun getSelectedName() = getSelectedItems().firstOrNull()?.name

    private fun showPopupMenu(view: View, call: RecentCall) {
        finishActMode()
        val theme = activity.getPopupMenuTheme()
        val contextTheme = ContextThemeWrapper(activity, theme)
        val contact = findContactByCall(call)
        val selectedNumber = "tel:${call.phoneNumber}"

        PopupMenu(contextTheme, view, Gravity.END).apply {
            inflate(R.menu.menu_recent_item_options)
            menu.apply {
                findItem(R.id.cab_call).isVisible = false
                findItem(R.id.cab_call_sim_1).isVisible = false
                findItem(R.id.cab_call_sim_2).isVisible = false
                findItem(R.id.cab_send_sms).isVisible = false
                findItem(R.id.cab_view_details).isVisible = contact != null && !call.isUnknownNumber
                findItem(R.id.cab_add_number).isVisible = !call.isUnknownNumber
                findItem(R.id.cab_copy_number).isVisible = !call.isUnknownNumber
                findItem(R.id.cab_show_call_details).isVisible = !call.isUnknownNumber
                findItem(R.id.cab_pin_favorite)?.apply {
                    isVisible = !call.isUnknownNumber
                    title = activity.getString(
                        if (PinnedCallersHelper.isPinned(activity, call.phoneNumber)) {
                            R.string.unpin_from_favorites
                        } else {
                            R.string.pin_to_favorites
                        }
                    )
                }
                findItem(R.id.cab_play_recording).apply {
                    isVisible = !call.isUnknownNumber
                    title = if (CallRecordingsHelper.playingUri != null) {
                        activity.getString(R.string.stop_call_recording_playback)
                    } else {
                        activity.getString(R.string.play_call_recording)
                    }
                }
                findItem(R.id.cab_block_number).title = activity.getString(R.string.block_number)
                findItem(R.id.cab_block_number).isVisible = isNougatPlus() && !call.isUnknownNumber
                val activeRule = TimedCallRulesHelper.getActiveRule(activity, call.phoneNumber)
                findItem(R.id.cab_timed_ignore).apply {
                    isVisible = isQPlus() && !call.isUnknownNumber
                    title = if (activeRule?.mode == TimedRuleMode.IGNORE) {
                        activity.getString(R.string.remove_ignore_rule, activeRule.remainingLabel())
                    } else {
                        activity.getString(R.string.ignore_for_duration)
                    }
                }
                findItem(R.id.cab_timed_block).apply {
                    isVisible = isQPlus() && !call.isUnknownNumber
                    title = if (activeRule?.mode == TimedRuleMode.BLOCK) {
                        activity.getString(R.string.remove_block_rule, activeRule.remainingLabel())
                    } else {
                        activity.getString(R.string.block_for_duration)
                    }
                }
                findItem(R.id.cab_remove_default_sim).isVisible = (activity.config.getCustomSIM(selectedNumber) ?: "") != "" && !call.isUnknownNumber
            }

            setOnMenuItemClickListener { item ->
                val callId = call.id
                when (item.itemId) {
                    R.id.cab_call -> {
                        executeItemMenuOperation(callId) {
                            callContact()
                        }
                    }

                    R.id.cab_call_sim_1 -> {
                        executeItemMenuOperation(callId) {
                            callContact(true)
                        }
                    }

                    R.id.cab_call_sim_2 -> {
                        executeItemMenuOperation(callId) {
                            callContact(false)
                        }
                    }

                    R.id.cab_send_sms -> {
                        executeItemMenuOperation(callId) {
                            sendSMS()
                        }
                    }

                    R.id.cab_view_details -> {
                        executeItemMenuOperation(callId) {
                            launchContactDetailsIntent(contact)
                        }
                    }

                    R.id.cab_add_number -> {
                        executeItemMenuOperation(callId) {
                            addNumberToContact()
                        }
                    }

                    R.id.cab_show_call_details -> {
                        executeItemMenuOperation(callId) {
                            showCallDetails()
                        }
                    }

                    R.id.cab_pin_favorite -> {
                        val nowPinned = PinnedCallersHelper.togglePin(activity, call.phoneNumber, call.name)
                        activity.toast(if (nowPinned) R.string.pinned_toast else R.string.unpinned_toast)
                        (activity as? MainActivity)?.refreshFragments()
                    }

                    R.id.cab_play_recording -> {
                        playRecordingForCall(call)
                    }

                    R.id.cab_timed_ignore -> {
                        handleTimedRuleClick(call, TimedRuleMode.IGNORE)
                    }

                    R.id.cab_timed_block -> {
                        handleTimedRuleClick(call, TimedRuleMode.BLOCK)
                    }

                    R.id.cab_block_number -> {
                        selectedKeys.add(callId)
                        askConfirmBlock()
                    }

                    R.id.cab_remove -> {
                        selectedKeys.add(callId)
                        askConfirmRemove()
                    }

                    R.id.cab_copy_number -> {
                        executeItemMenuOperation(callId) {
                            copyNumber()
                        }
                    }

                    R.id.cab_remove_default_sim -> {
                        executeItemMenuOperation(callId) {
                            removeDefaultSIM()
                        }
                    }
                }
                true
            }
            show()
        }
    }

    private fun executeItemMenuOperation(callId: Int, callback: () -> Unit) {
        selectedKeys.add(callId)
        callback()
        selectedKeys.remove(callId)
    }

    private inner class RecentCallViewHolder(val binding: ItemRecentCallBinding) : ViewHolder(binding.root) {
        fun bind(call: RecentCall) = bindView(
            item = call,
            allowSingleClick = refreshItemsListener != null && !call.isUnknownNumber,
            allowLongClick = refreshItemsListener != null && !call.isUnknownNumber
        ) { _, _ ->
            binding.apply {
                root.setupViewBackground(activity)

                val currentFontSize = fontSize
                itemRecentsHolder.isSelected = selectedKeys.contains(call.id)
                val matchingContact = findContactByCall(call)
                val name = matchingContact?.getNameToDisplay() ?: call.name
                val formatPhoneNumbers = activity.config.formatPhoneNumbers
                var nameToShow = if (name == call.phoneNumber && formatPhoneNumbers) {
                    SpannableString(name.formatPhoneNumber())
                } else {
                    SpannableString(name)
                }
                val shouldShowDuration = call.type != Calls.MISSED_TYPE && call.type != Calls.REJECTED_TYPE && call.duration > 0

                if (refreshItemsListener == null) {
                    // show specific number at "Show call details" dialog too
                    val typePart = call.specificType
                        .takeIf { it.isNotBlank() }?.let { " - $it" }.orEmpty()

                    val numPart = call.specificNumber
                        .takeIf { it.isNotBlank() }
                        ?.let { if (formatPhoneNumbers) it.formatPhoneNumber() else it }
                        ?.let { ", $it" }
                        .orEmpty()

                    nameToShow = SpannableString("$name$typePart$numPart")
                } else if (call.specificType.isNotBlank()) {
                    nameToShow = SpannableString("$name - ${call.specificType}")
                }

                if (call.groupedCalls != null) {
                    nameToShow = SpannableString("$nameToShow (${call.groupedCalls.size})")
                }

                if (textToHighlight.isNotEmpty() && nameToShow.contains(textToHighlight, true)) {
                    nameToShow = SpannableString(nameToShow.toString().highlightTextPart(textToHighlight, properPrimaryColor))
                }

                itemRecentsName.apply {
                    text = nameToShow
                    setTextColor(if (call.type == Calls.MISSED_TYPE) missedCallColor else Color.parseColor("#EAEAEF"))
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, currentFontSize * 1.08f)
                }

                val mutedSecondaryColor = Color.parseColor("#6E6E73")
                itemRecentsDateTime.apply {
                    val now = DateTime.now()
                    val callDayCode = call.startTS.getDayCode()
                    val timePart = call.startTS.formatTime(activity)
                    text = when (callDayCode) {
                        now.millis.getDayCode() -> timePart
                        now.minusDays(1).millis.getDayCode() -> "${activity.getString(R.string.yesterday)} $timePart"
                        else -> call.startTS.formatDateOrTime(context, hideTimeOnOtherDays = false, showCurrentYear = false, hideTodaysDate = false).replace(",", "")
                    }

                    setTextColor(if (call.type == Calls.MISSED_TYPE) missedCallColor else mutedSecondaryColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, currentFontSize * 0.68f)
                }

                itemRecentsDateTimeDurationSeparator.beVisibleIf(false)

                itemRecentsDuration.apply {
                    text = context.formatSecondsToShortTimeString(call.duration)
                    setTextColor(mutedSecondaryColor)
                    beVisibleIf(shouldShowDuration)
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, currentFontSize * 0.65f)
                }

                // Samsung-style subtle mic icon right under timestamp when a native recording exists
                val cachedRec = if (shouldShowDuration && !call.isUnknownNumber) {
                    CallRecordingsHelper.findCachedRecordingForCall(call.phoneNumber, name, call.startTS, call.duration)
                } else {
                    null
                }
                itemRecentsRecordingIcon.beVisibleIf(cachedRec != null)
                itemRecentsRecordingIcon.setOnClickListener {
                    playRecordingForCall(call)
                }

                itemRecentsLocation.apply {
                    val locale = Locale.getDefault()
                    val defaultCountryCode = locale.country
                    val phoneNumber = try {
                        phoneNumberUtilInstance
                            .parse(call.phoneNumber, defaultCountryCode)
                    } catch (_: NumberParseException) {
                        null
                    }

                    val location = if (phoneNumber != null) {
                        phoneNumberOfflineGeocoderInstance
                            .getDescriptionForNumber(phoneNumber, locale, defaultCountryCode)
                    } else {
                        null
                    }

                    text = location
                    setTextColor(textColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, currentFontSize * 0.8f)
                    beVisibleIf(false)
                }

                itemRecentsSimImage.beVisibleIf(false)
                itemRecentsSimId.beVisibleIf(false)
                val showSimBadge = call.simID > 0
                itemRecentsSimLabel.beVisibleIf(showSimBadge)
                if (showSimBadge) {
                    itemRecentsSimLabel.text = "${call.simID}"
                }

                // Tiny circled indicator (i = ignored [blue], b = blocked [red], t = tagged [amber]) beside the call direction arrow
                val activeTag = CallerTagHelper.getActiveTag(activity, call.phoneNumber)
                val activeRule = TimedCallRulesHelper.getActiveRule(activity, call.phoneNumber)
                val statusInfo = when {
                    activeRule?.mode == TimedRuleMode.BLOCK -> Triple("b", Color.parseColor("#EB0028"), Color.parseColor("#26EB0028"))
                    activeRule?.mode == TimedRuleMode.IGNORE -> Triple("i", Color.parseColor("#2196F3"), Color.parseColor("#262196F3"))
                    activeTag != null -> Triple("t", Color.parseColor("#FFB300"), Color.parseColor("#26FFB300"))
                    else -> null
                }
                itemRecentsTagBadge.beVisibleIf(statusInfo != null)
                if (statusInfo != null) {
                    val (glyph, fgColor, fillColor) = statusInfo
                    itemRecentsTagBadge.text = glyph
                    itemRecentsTagBadge.setTextColor(fgColor)
                    val strokePx = (1 * resources.displayMetrics.density).toInt().coerceAtLeast(1)
                    itemRecentsTagBadge.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(fillColor)
                        setStroke(strokePx, fgColor)
                    }
                }

                // Samsung-style inline expandable panel
                val isExpanded = expandedCallId == call.id && refreshItemsListener != null && !call.isUnknownNumber
                itemRecentsExpandedPanel.beVisibleIf(isExpanded)
                if (isExpanded) {
                    val formattedNum = if (formatPhoneNumbers) call.phoneNumber.formatPhoneNumber() else call.phoneNumber
                    val simInfo = if (call.simID > 0) "  •  SIM${call.simID}" else ""
                    val durInfo = if (shouldShowDuration) "  •  ${activity.formatSecondsToShortTimeString(call.duration)}" else ""
                    val tagDetail = if (activeTag != null) "\n🏷 ${activeTag.shortLabel()}" else ""
                    val ruleDetail = if (activeRule != null) {
                        val prefix = if (activeRule.mode == TimedRuleMode.IGNORE) "🔇 Ignored" else "🚫 Blocked"
                        "\n$prefix · ${activeRule.remainingLabel()}"
                    } else ""
                    itemRecentsExpandedMeta.text = "$formattedNum$simInfo$durInfo$tagDetail$ruleDetail"

                    expandedBtnSim1Label.text = activity.getString(if (areMultipleSIMsAvailable) R.string.sim_1 else R.string.call_label)
                    expandedBtnSim2.beVisibleIf(areMultipleSIMsAvailable)
                    expandedBtnSim1.setOnClickListener {
                        if (areMultipleSIMsAvailable) {
                            activity.callContactWithSimWithConfirmationCheck(call.phoneNumber, call.name, true)
                        } else {
                            (activity as? SimpleActivity)?.startCallWithConfirmationCheck(call.phoneNumber, call.name)
                        }
                    }
                    expandedBtnSim2.setOnClickListener {
                        activity.callContactWithSimWithConfirmationCheck(call.phoneNumber, call.name, false)
                    }
                    expandedBtnSms.setOnClickListener {
                        activity.launchSendSMSIntent(call.phoneNumber)
                    }
                    val isThisPlaying = playingCallId == call.id && CallRecordingsHelper.playingUri != null
                    val hasRec = cachedRec != null || isThisPlaying
                    expandedBtnPlayLabel.text = activity.getString(if (isThisPlaying) R.string.stop_label else R.string.play_label)
                    expandedBtnPlay.alpha = if (hasRec || !CallRecordingsHelper.hasAudioPermission(activity)) 1.0f else 0.42f
                    expandedBtnPlayIcon.applyColorFilter(if (hasRec) Color.parseColor("#60A5FA") else Color.parseColor("#DCDCE2"))
                    expandedBtnPlay.setOnClickListener {
                        playRecordingForCall(call)
                    }
                    expandedBtnDetails.setOnClickListener {
                        CallDetailsActivity.start(activity, call.phoneNumber, name, call.photoUri)
                    }

                    expandedBtnTag.text = activeTag?.tag?.take(14)?.let { "Tag: $it" } ?: "Add tag"
                    expandedBtnTag.setOnClickListener {
                        showTagCallerDialog(call)
                    }

                    val isSaved = matchingContact != null
                    expandedBtnAddContact.text = if (isSaved) "View Contact" else "Add to Contacts"
                    expandedBtnAddContact.setOnClickListener {
                        if (isSaved) {
                            launchContactDetailsIntent(matchingContact)
                        } else {
                            activity.startAddContactIntent(call.phoneNumber)
                        }
                    }

                    // Samsung-style live inline recording player bar
                    val showInlinePlayer = playingCallId == call.id && CallRecordingsHelper.playingUri != null
                    itemRecentsPlayerBar.beVisibleIf(showInlinePlayer)
                    if (showInlinePlayer) {
                        fun refreshInlinePlayer() {
                            if (playingCallId != call.id || CallRecordingsHelper.playingUri == null) {
                                itemRecentsPlayerBar.beVisibleIf(false)
                                return
                            }
                            val dur = CallRecordingsHelper.durationMs().coerceAtLeast(1)
                            val pos = CallRecordingsHelper.currentPositionMs().coerceIn(0, dur)
                            playerSeekbar.max = dur
                            playerSeekbar.progress = pos
                            playerTimeCurrent.text = CallRecordingsHelper.formatMs(pos)
                            playerTimeTotal.text = CallRecordingsHelper.formatMs(dur)
                            playerBtnToggle.text = if (CallRecordingsHelper.isPlaying()) "❚❚" else "▶"
                        }

                        refreshInlinePlayer()
                        activePlayerTicker?.let { playerHandler.removeCallbacks(it) }
                        val ticker = object : Runnable {
                            override fun run() {
                                if (playingCallId == call.id && CallRecordingsHelper.playingUri != null) {
                                    refreshInlinePlayer()
                                    playerHandler.postDelayed(this, 250L)
                                }
                            }
                        }
                        activePlayerTicker = ticker
                        playerHandler.postDelayed(ticker, 250L)

                        playerBtnToggle.setOnClickListener {
                            CallRecordingsHelper.togglePauseResume { refreshInlinePlayer() }
                        }
                        playerBtnClose.setOnClickListener {
                            CallRecordingsHelper.stopPlayback()
                            playingCallId = null
                            activePlayerTicker?.let { t -> playerHandler.removeCallbacks(t) }
                            notifyDataSetChanged()
                        }
                        playerSeekbar.setOnTouchListener { v, _ ->
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                            false
                        }
                        playerSeekbar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                                if (fromUser) {
                                    CallRecordingsHelper.seekTo(progress)
                                    playerTimeCurrent.text = CallRecordingsHelper.formatMs(progress)
                                }
                            }
                            override fun onStartTrackingTouch(sb: SeekBar?) {}
                            override fun onStopTrackingTouch(sb: SeekBar?) {}
                        })
                    }
                }

                SimpleContactsHelper(root.context).loadContactImage(call.photoUri, itemRecentsImage, call.name)

                itemRecentsImage.apply {
                    if (profileIconClick != null) {
                        setBackgroundResource(R.drawable.selector_clickable_circle)

                        setOnClickListener {
                            if (!actModeCallback.isSelectable) {
                                profileIconClick.invoke(call)
                            } else {
                                viewClicked(call)
                            }
                        }
                        setOnLongClickListener {
                            viewLongClicked()
                            true
                        }
                    }
                }

                val drawable = when (call.type) {
                    Calls.OUTGOING_TYPE -> outgoingCallIcon
                    Calls.MISSED_TYPE -> incomingMissedCallIcon
                    else -> incomingCallIcon
                }

                itemRecentsType.setImageDrawable(drawable)

                overflowMenuIcon.beVisibleIf(showOverflowMenu)
                overflowMenuIcon.drawable.apply {
                    mutate()
                    setTint(mutedSecondaryColor)
                }

                overflowMenuIcon.setOnClickListener {
                    if (!call.isUnknownNumber) {
                        CallDetailsActivity.start(activity, call.phoneNumber, name, call.photoUri)
                    } else {
                        showPopupMenu(overflowMenuAnchor, call)
                    }
                }
                overflowMenuIcon.setOnLongClickListener {
                    showPopupMenu(overflowMenuAnchor, call)
                    true
                }
            }
        }
    }

    private fun showTagCallerDialog(call: RecentCall) {
        val number = call.phoneNumber
        val existing = CallerTagHelper.getActiveTag(activity, number)

        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        val input = EditText(activity).apply {
            hint = activity.getString(R.string.tag_caller_hint)
            setText(existing?.tag.orEmpty())
            setSingleLine(true)
        }
        container.addView(input)

        val builder = AlertDialog.Builder(activity)
            .setTitle(R.string.tag_caller)
            .setView(container)
            .setPositiveButton(R.string.ok) { _, _ ->
                val tagText = input.text.toString().trim()
                if (tagText.isNotEmpty()) {
                    pickTagDurationAndSave(number, tagText)
                }
            }
            .setNegativeButton(R.string.cancel, null)

        if (existing != null) {
            builder.setNeutralButton(R.string.remove_tag) { _, _ ->
                CallerTagHelper.removeTag(activity, number)
                activity.toast(R.string.tag_removed)
                notifyDataSetChanged()
            }
        }
        builder.show()
    }

    private fun pickTagDurationAndSave(number: String, tagText: String) {
        val durations = listOf(
            1 to Pair(activity.getString(R.string.duration_24_hours), 24L * 3600_000L),
            2 to Pair(activity.getString(R.string.duration_7_days), 7L * 24L * 3600_000L),
            3 to Pair(activity.getString(R.string.duration_30_days), 30L * 24L * 3600_000L),
            4 to Pair(activity.getString(R.string.duration_forever), 0L)
        )
        val items = ArrayList(durations.map { (id, pair) -> RadioItem(id, pair.first) })
        RadioGroupDialog(activity, items, 2, R.string.tag_caller) { selectedId ->
            val picked = durations.firstOrNull { it.first == selectedId }?.second ?: return@RadioGroupDialog
            CallerTagHelper.setTag(activity, number, tagText, picked.second)
            activity.toast(activity.getString(R.string.tag_saved, tagText))
            notifyDataSetChanged()
        }
    }

    private fun playRecordingForCall(call: RecentCall) {
        if (playingCallId == call.id && CallRecordingsHelper.playingUri != null) {
            CallRecordingsHelper.stopPlayback()
            playingCallId = null
            activePlayerTicker?.let { playerHandler.removeCallbacks(it) }
            notifyDataSetChanged()
            return
        }

        val audioPerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        if (ContextCompat.checkSelfPermission(activity, audioPerm) != PackageManager.PERMISSION_GRANTED) {
            val mainAct = activity as? MainActivity
            if (mainAct != null) {
                mainAct.requestAudioPermissionForRecording { granted ->
                    if (granted) {
                        playRecordingForCall(call)
                    } else {
                        activity.toast(R.string.grant_audio_permission)
                    }
                }
            } else {
                activity.toast(R.string.grant_audio_permission)
            }
            return
        }

        ensureBackgroundThread {
            val recording = CallRecordingsHelper.findRecordingForCall(
                context = activity,
                phoneNumber = call.phoneNumber,
                contactName = call.name,
                callStartTsSec = call.startTS / 1000L,
                callDurationSec = call.duration
            )
            activity.runOnUiThread {
                if (recording != null) {
                    playingCallId = call.id
                    expandedCallId = call.id
                    CallRecordingsHelper.togglePlayback(activity, recording.uri) {
                        activity.runOnUiThread {
                            if (CallRecordingsHelper.playingUri == null) {
                                playingCallId = null
                            }
                            notifyDataSetChanged()
                        }
                    }
                    notifyDataSetChanged()
                } else {
                    activity.toast(R.string.no_recording_for_call)
                }
            }
        }
    }

    private fun handleTimedRuleClick(call: RecentCall, mode: TimedRuleMode) {
        val number = call.phoneNumber
        val label = call.name.ifEmpty { number }
        val existing = TimedCallRulesHelper.getActiveRule(activity, number)
        if (existing != null && existing.mode == mode) {
            TimedCallRulesHelper.removeRule(activity, number)
            activity.toast(activity.getString(R.string.timed_rule_removed, label))
            notifyDataSetChanged()
            return
        }

        val durations = listOf(
            1 to Pair(activity.getString(R.string.duration_1_hour), 1L * 3600_000L),
            2 to Pair(activity.getString(R.string.duration_4_hours), 4L * 3600_000L),
            3 to Pair(activity.getString(R.string.duration_12_hours), 12L * 3600_000L),
            4 to Pair(activity.getString(R.string.duration_24_hours), 24L * 3600_000L),
            5 to Pair(activity.getString(R.string.duration_3_days), 3L * 24L * 3600_000L),
            6 to Pair(activity.getString(R.string.duration_7_days), 7L * 24L * 3600_000L),
            7 to Pair(activity.getString(R.string.duration_forever), 0L)
        )
        val radioItems = ArrayList(durations.map { (id, pair) -> RadioItem(id, pair.first) })
        val titleId = if (mode == TimedRuleMode.IGNORE) R.string.ignore_for_duration else R.string.block_for_duration

        RadioGroupDialog(activity, radioItems, 1, titleId) { selectedId ->
            val picked = durations.firstOrNull { it.first == selectedId }?.second ?: return@RadioGroupDialog
            TimedCallRulesHelper.setRule(activity, number, mode, picked.second)
            if (isQPlus()) {
                activity.setDefaultCallerIdApp()
            }
            val msgRes = if (mode == TimedRuleMode.IGNORE) R.string.timed_ignore_set else R.string.timed_block_set
            activity.toast(activity.getString(msgRes, label, picked.first))
            notifyDataSetChanged()
        }
    }

    private fun getAdjustedSimColor(simColor: Int): Int {
        return cachedSimColors.getOrPut(simColor to backgroundColor) {
            simColor.adjustForContrast(backgroundColor)
        }
    }

    private inner class RecentCallDateViewHolder(val binding: ItemRecentsDateBinding) : ViewHolder(binding.root) {
        fun bind(date: CallLogItem.Date) {
            binding.dateTextView.apply {
                setTextColor(secondaryTextColor)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, fontSize * 0.76f)

                val now = DateTime.now()
                text = when (date.dayCode) {
                    now.millis.getDayCode() -> activity.getString(R.string.today)
                    now.minusDays(1).millis.getDayCode() -> activity.getString(R.string.yesterday)
                    else -> date.timestamp.formatDateOrTime(
                        context = activity,
                        hideTimeOnOtherDays = true,
                        showCurrentYear = false
                    )
                }
            }
        }
    }

    companion object {
        private const val VIEW_TYPE_DATE = 0
        private const val VIEW_TYPE_CALL = 1
    }
}

class RecentCallsDiffCallback : DiffUtil.ItemCallback<CallLogItem>() {

    override fun areItemsTheSame(oldItem: CallLogItem, newItem: CallLogItem) = oldItem.getItemId() == newItem.getItemId()

    override fun areContentsTheSame(oldItem: CallLogItem, newItem: CallLogItem): Boolean {
        return when {
            oldItem is CallLogItem.Date && newItem is CallLogItem.Date -> oldItem.timestamp == newItem.timestamp && oldItem.dayCode == newItem.dayCode
            oldItem is RecentCall && newItem is RecentCall -> {
                oldItem.phoneNumber == newItem.phoneNumber &&
                        oldItem.name == newItem.name &&
                        oldItem.photoUri == newItem.photoUri &&
                        oldItem.startTS == newItem.startTS &&
                        oldItem.duration == newItem.duration &&
                        oldItem.type == newItem.type &&
                        oldItem.simID == newItem.simID &&
                        oldItem.specificNumber == newItem.specificNumber &&
                        oldItem.specificType == newItem.specificType &&
                        oldItem.isUnknownNumber == newItem.isUnknownNumber &&
                        oldItem.groupedCalls?.size == newItem.groupedCalls?.size
            }

            else -> false
        }
    }
}
