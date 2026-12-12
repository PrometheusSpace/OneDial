package org.fossify.phone.activities

import android.Manifest
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.CallLog.Calls
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.SeekBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.i18n.phonenumbers.PhoneNumberUtil
import com.google.i18n.phonenumbers.geocoding.PhoneNumberOfflineGeocoder
import org.fossify.commons.dialogs.RadioGroupDialog
import org.fossify.commons.extensions.addBlockedNumber
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.commons.extensions.copyToClipboard
import org.fossify.commons.extensions.formatPhoneNumber
import org.fossify.commons.extensions.formatSecondsToShortTimeString
import org.fossify.commons.extensions.launchSendSMSIntent
import org.fossify.commons.extensions.toast
import org.fossify.commons.helpers.ContactsHelper
import org.fossify.commons.helpers.SimpleContactsHelper
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.models.RadioItem
import org.fossify.commons.models.contacts.Contact
import org.fossify.phone.R
import org.fossify.phone.databinding.ActivityCallDetailsBinding
import org.fossify.phone.extensions.startAddContactIntent
import org.fossify.phone.extensions.startCallWithConfirmationCheck
import org.fossify.phone.extensions.startContactDetailsIntent
import org.fossify.phone.helpers.ArchivedCallEntry
import org.fossify.phone.helpers.CallHistoryArchiveHelper
import org.fossify.phone.helpers.CallRecordingItem
import org.fossify.phone.helpers.CallRecordingsHelper
import org.fossify.phone.helpers.CallerTagHelper
import org.fossify.phone.helpers.PinnedCallersHelper
import org.fossify.phone.helpers.RecentsHelper
import org.fossify.phone.helpers.TimedCallRulesHelper
import org.fossify.phone.helpers.TimedRuleMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CallDetailsActivity : SimpleActivity() {

    companion object {
        private const val EXTRA_PHONE_NUMBER = "extra_phone_number"
        private const val EXTRA_NAME = "extra_name"
        private const val EXTRA_PHOTO_URI = "extra_photo_uri"

        fun start(context: Context, phoneNumber: String, name: String, photoUri: String) {
            val intent = Intent(context, CallDetailsActivity::class.java).apply {
                putExtra(EXTRA_PHONE_NUMBER, phoneNumber)
                putExtra(EXTRA_NAME, name)
                putExtra(EXTRA_PHOTO_URI, photoUri)
            }
            context.startActivity(intent)
        }
    }

    private lateinit var binding: ActivityCallDetailsBinding
    private var phoneNumber: String = ""
    private var callerName: String = ""
    private var photoUri: String = ""
    private var matchedContact: Contact? = null
    private var pendingRecordingPlay: (() -> Unit)? = null
    private var showAllHistory: Boolean = false
    private var cachedHistory: List<ArchivedCallEntry> = emptyList()
    private var cachedRecordings: List<CallRecordingItem> = emptyList()

    private val playerHandler = Handler(Looper.getMainLooper())
    private val playerTicker = object : Runnable {
        override fun run() {
            updatePlayerBarUI()
            if (CallRecordingsHelper.playingUri != null) {
                playerHandler.postDelayed(this, 250L)
            }
        }
    }

    private val audioPermLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            pendingRecordingPlay?.invoke()
            loadHistoryAndRecordings()
        } else {
            toast(R.string.grant_audio_permission)
        }
        pendingRecordingPlay = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCallDetailsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.callDetailsRoot) { view, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(view.paddingLeft, sysBars.top, view.paddingRight, sysBars.bottom)
            insets
        }

        phoneNumber = intent.getStringExtra(EXTRA_PHONE_NUMBER).orEmpty()
        callerName = intent.getStringExtra(EXTRA_NAME).orEmpty().ifBlank { phoneNumber }
        photoUri = intent.getStringExtra(EXTRA_PHOTO_URI).orEmpty()

        setupHeader()
        setupPlayerBar()
        loadContactAndHistory()
    }

    override fun onDestroy() {
        playerHandler.removeCallbacks(playerTicker)
        super.onDestroy()
    }

    private fun setupHeader() {
        binding.detailsBtnBack.setOnClickListener { finish() }
        binding.detailsName.text = callerName
        val formattedNumber = phoneNumber.formatPhoneNumber()
        binding.detailsNumber.text = formattedNumber
        binding.detailsInfoNumber.text = formattedNumber
        val geoRegion = try {
            val locale = Locale.getDefault()
            val parsed = PhoneNumberUtil.getInstance().parse(phoneNumber, locale.country)
            PhoneNumberOfflineGeocoder.getInstance().getDescriptionForNumber(parsed, locale, locale.country).orEmpty()
        } catch (_: Exception) {
            ""
        }
        binding.detailsInfoRegion.text = if (geoRegion.isNotBlank()) "Mobile  |  $geoRegion" else "Mobile"
        SimpleContactsHelper(this).loadContactImage(photoUri, binding.detailsAvatar, callerName)

        binding.detailsBtnViewAll.setOnClickListener {
            showAllHistory = !showAllHistory
            renderHistoryRows(cachedHistory, cachedRecordings)
        }

        binding.detailsAudioPermBanner.setOnClickListener {
            val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Manifest.permission.READ_MEDIA_AUDIO
            } else {
                Manifest.permission.READ_EXTERNAL_STORAGE
            }
            audioPermLauncher.launch(perm)
        }

        refreshPinAndStatusUI()

        binding.detailsBtnPin.setOnClickListener {
            val nowPinned = PinnedCallersHelper.togglePin(this, phoneNumber, callerName)
            toast(getString(if (nowPinned) R.string.pinned_toast else R.string.unpinned_toast, callerName))
            refreshPinAndStatusUI()
        }

        binding.detailsBtnEdit.setOnClickListener {
            val contact = matchedContact
            if (contact != null) {
                startContactDetailsIntent(contact)
            } else {
                startAddContactIntent(phoneNumber)
            }
        }

        binding.detailsBtnMore.setOnClickListener { anchor ->
            showMoreMenu(anchor)
        }

        binding.detailsActionCall.setOnClickListener {
            startCallWithConfirmationCheck(phoneNumber, callerName)
        }
        binding.detailsActionSms.setOnClickListener {
            launchSendSMSIntent(phoneNumber)
        }
        binding.detailsActionTag.setOnClickListener {
            showTagDialog()
        }
    }

    private fun refreshPinAndStatusUI() {
        val isPinned = PinnedCallersHelper.isPinned(this, phoneNumber)
        binding.detailsBtnPin.text = if (isPinned) "★" else "☆"
        binding.detailsBtnPin.setTextColor(if (isPinned) Color.parseColor("#FFB300") else Color.parseColor("#DCDCE2"))

        val activeTag = CallerTagHelper.getActiveTag(this, phoneNumber)
        val activeRule = TimedCallRulesHelper.getActiveRule(this, phoneNumber)
        val parts = mutableListOf<String>()
        if (activeTag != null) parts.add("Tag: ${activeTag.shortLabel()}")
        if (activeRule != null) {
            val label = if (activeRule.mode == TimedRuleMode.IGNORE) "Ignored" else "Blocked"
            parts.add("$label · ${activeRule.remainingLabel()}")
        }
        binding.detailsStatusLine.beVisibleIf(parts.isNotEmpty())
        binding.detailsStatusLine.text = parts.joinToString("   •   ")
    }

    private fun showMoreMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        val activeRule = TimedCallRulesHelper.getActiveRule(this, phoneNumber)
        popup.menu.add(0, 1, 0, if (activeRule?.mode == TimedRuleMode.IGNORE) getString(R.string.remove_ignore_rule, activeRule.remainingLabel()) else getString(R.string.ignore_for_duration))
        popup.menu.add(0, 2, 1, if (activeRule?.mode == TimedRuleMode.BLOCK) getString(R.string.remove_block_rule, activeRule.remainingLabel()) else getString(R.string.block_for_duration))
        popup.menu.add(0, 3, 2, getString(R.string.block_number))
        popup.menu.add(0, 4, 3, getString(R.string.copy_number_to_clipboard))

        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> handleTimedRule(TimedRuleMode.IGNORE)
                2 -> handleTimedRule(TimedRuleMode.BLOCK)
                3 -> {
                    ensureBackgroundThread {
                        addBlockedNumber(phoneNumber)
                        runOnUiThread { toast(R.string.block_contact_success) }
                    }
                }
                4 -> copyToClipboard(phoneNumber)
            }
            true
        }
        popup.show()
    }

    private fun handleTimedRule(mode: TimedRuleMode) {
        val existing = TimedCallRulesHelper.getActiveRule(this, phoneNumber)
        if (existing?.mode == mode) {
            TimedCallRulesHelper.removeRule(this, phoneNumber)
            toast(getString(R.string.timed_rule_removed, callerName))
            refreshPinAndStatusUI()
            return
        }
        val durations = listOf(
            1 to Pair(getString(R.string.duration_1_hour), 3600_000L),
            2 to Pair(getString(R.string.duration_4_hours), 4L * 3600_000L),
            3 to Pair(getString(R.string.duration_12_hours), 12L * 3600_000L),
            4 to Pair(getString(R.string.duration_24_hours), 24L * 3600_000L),
            5 to Pair(getString(R.string.duration_7_days), 7L * 24L * 3600_000L),
            6 to Pair(getString(R.string.duration_forever), 0L)
        )
        val items = ArrayList(durations.map { (id, pair) -> RadioItem(id, pair.first) })
        val titleRes = if (mode == TimedRuleMode.IGNORE) R.string.ignore_for_duration else R.string.block_for_duration
        RadioGroupDialog(this, items, 4, titleRes) { selectedId ->
            val picked = durations.firstOrNull { it.first == selectedId }?.second ?: return@RadioGroupDialog
            TimedCallRulesHelper.setRule(this, phoneNumber, mode, picked.second)
            val msgRes = if (mode == TimedRuleMode.IGNORE) R.string.timed_ignore_set else R.string.timed_block_set
            toast(getString(msgRes, callerName, picked.first))
            refreshPinAndStatusUI()
        }
    }

    private fun showTagDialog() {
        val existing = CallerTagHelper.getActiveTag(this, phoneNumber)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        val input = EditText(this).apply {
            hint = getString(R.string.tag_caller_hint)
            setText(existing?.tag.orEmpty())
            setSingleLine(true)
        }
        container.addView(input)
        val builder = AlertDialog.Builder(this)
            .setTitle(R.string.tag_caller)
            .setView(container)
            .setPositiveButton(R.string.ok) { _, _ ->
                val tagText = input.text.toString().trim()
                if (tagText.isNotEmpty()) {
                    CallerTagHelper.setTag(this, phoneNumber, tagText, 7L * 24L * 3600_000L)
                    toast(getString(R.string.tag_saved, tagText))
                    refreshPinAndStatusUI()
                }
            }
            .setNegativeButton(R.string.cancel, null)
        if (existing != null) {
            builder.setNeutralButton(R.string.remove_tag) { _, _ ->
                CallerTagHelper.removeTag(this, phoneNumber)
                toast(R.string.tag_removed)
                refreshPinAndStatusUI()
            }
        }
        builder.show()
    }

    private fun setupPlayerBar() {
        binding.detailsPlayerToggle.setOnClickListener {
            CallRecordingsHelper.togglePauseResume { updatePlayerBarUI() }
        }
        binding.detailsPlayerClose.setOnClickListener {
            CallRecordingsHelper.stopPlayback()
            updatePlayerBarUI()
        }
        binding.detailsPlayerSeekbar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    CallRecordingsHelper.seekTo(progress)
                    binding.detailsPlayerCurrent.text = CallRecordingsHelper.formatMs(progress)
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
    }

    private fun updatePlayerBarUI() {
        val active = CallRecordingsHelper.playingUri != null
        binding.detailsPlayerBar.beVisibleIf(active)
        if (!active) return
        val dur = CallRecordingsHelper.durationMs().coerceAtLeast(1)
        val pos = CallRecordingsHelper.currentPositionMs().coerceIn(0, dur)
        binding.detailsPlayerSeekbar.max = dur
        binding.detailsPlayerSeekbar.progress = pos
        binding.detailsPlayerCurrent.text = CallRecordingsHelper.formatMs(pos)
        binding.detailsPlayerTotal.text = CallRecordingsHelper.formatMs(dur)
        binding.detailsPlayerToggle.text = if (CallRecordingsHelper.isPlaying()) "❚❚" else "▶"
    }

    private fun loadContactAndHistory() {
        ContactsHelper(this).getContacts(showOnlyContactsWithNumbers = true) { contacts ->
            matchedContact = contacts.firstOrNull { it.doesContainPhoneNumber(phoneNumber) }
            runOnUiThread {
                matchedContact?.let { c ->
                    callerName = c.getNameToDisplay()
                    binding.detailsName.text = callerName
                    SimpleContactsHelper(this).loadContactImage(c.photoUri, binding.detailsAvatar, callerName)
                }
            }
            loadHistoryAndRecordings()
        }
    }

    private fun loadHistoryAndRecordings() {
        ensureBackgroundThread {
            val allNumbers = buildList {
                if (phoneNumber.isNotBlank()) add(phoneNumber)
                matchedContact?.phoneNumbers?.forEach { pn ->
                    if (pn.value.isNotBlank()) add(pn.value)
                    if (pn.normalizedNumber.isNotBlank()) add(pn.normalizedNumber)
                }
            }.distinct()

            val targetKeys = allNumbers
                .map { it.filter { c -> c.isDigit() }.let { d -> if (d.length >= 10) d.takeLast(10) else d } }
                .filter { it.isNotEmpty() }
                .toSet()

            // Direct CallLog query (no Int.MAX_VALUE limit that some OEMs drop) + merge with forever archive
            val merged = LinkedHashMap<String, ArchivedCallEntry>()
            try {
                val projection = arrayOf(
                    Calls.NUMBER,
                    Calls.CACHED_NAME,
                    Calls.DATE,
                    Calls.DURATION,
                    Calls.TYPE
                )
                contentResolver.query(
                    Calls.CONTENT_URI,
                    projection,
                    null,
                    null,
                    "${Calls.DATE} DESC"
                )?.use { cursor ->
                    val numCol = cursor.getColumnIndex(Calls.NUMBER)
                    val nameCol = cursor.getColumnIndex(Calls.CACHED_NAME)
                    val dateCol = cursor.getColumnIndex(Calls.DATE)
                    val durCol = cursor.getColumnIndex(Calls.DURATION)
                    val typeCol = cursor.getColumnIndex(Calls.TYPE)
                    while (cursor.moveToNext()) {
                        val num = if (numCol >= 0) cursor.getString(numCol).orEmpty() else ""
                        val key = num.filter { it.isDigit() }.let { if (it.length >= 10) it.takeLast(10) else it }
                        if (key.isEmpty() || key !in targetKeys) continue
                        val ts = if (dateCol >= 0) cursor.getLong(dateCol) else 0L
                        val dur = if (durCol >= 0) cursor.getInt(durCol) else 0
                        val type = if (typeCol >= 0) cursor.getInt(typeCol) else Calls.INCOMING_TYPE
                        val name = if (nameCol >= 0) cursor.getString(nameCol).orEmpty().ifBlank { callerName } else callerName
                        val dedupId = "${key}_${ts}_${type}"
                        merged[dedupId] = ArchivedCallEntry(
                            phoneNumber = num,
                            normalizedKey = key,
                            name = name,
                            startTS = ts,
                            duration = dur,
                            type = type,
                            simID = 0
                        )
                    }
                }
            } catch (_: Exception) {
            }

            // Merge archived forever history for all numbers of this contact
            allNumbers.forEach { num ->
                CallHistoryArchiveHelper.getHistoryForNumber(this, num).forEach { archived ->
                    val dedupId = "${archived.normalizedKey}_${archived.startTS}_${archived.type}"
                    val existing = merged[dedupId]
                    if (existing == null) {
                        merged[dedupId] = archived
                    } else if (existing.simID == 0 && archived.simID > 0) {
                        merged[dedupId] = existing.copy(simID = archived.simID)
                    }
                }
            }

            val history = merged.values.sortedByDescending { it.startTS }
            val hasAudioPerm = hasAudioPermission()
            val callWindows = history
                .filter { it.duration > 0 }
                .map { Triple(it.startTS / 1000L, (it.startTS / 1000L) + it.duration.toLong(), it.duration) }
            val recordings = if (hasAudioPerm) {
                CallRecordingsHelper.findAllRecordingsForCaller(
                    context = this,
                    phoneNumber = phoneNumber,
                    contactName = callerName,
                    extraNumbers = allNumbers,
                    callWindowsSec = callWindows
                )
            } else {
                emptyList()
            }
            runOnUiThread {
                cachedHistory = history
                cachedRecordings = recordings
                binding.detailsAudioPermBanner.beVisibleIf(!hasAudioPerm)
                renderHistoryRows(history, recordings)
                renderRecordingsSection(recordings)
            }
        }
    }

    private fun hasAudioPermission(): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED
    }

    private fun ensureAudioAndPlay(recording: CallRecordingItem) {
        if (!hasAudioPermission()) {
            val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Manifest.permission.READ_MEDIA_AUDIO
            } else {
                Manifest.permission.READ_EXTERNAL_STORAGE
            }
            pendingRecordingPlay = { startPlaying(recording) }
            audioPermLauncher.launch(perm)
            return
        }
        startPlaying(recording)
    }

    private fun startPlaying(recording: CallRecordingItem) {
        CallRecordingsHelper.togglePlayback(this, recording.uri) {
            runOnUiThread {
                updatePlayerBarUI()
                renderHistoryRows(cachedHistory, cachedRecordings)
                renderRecordingsSection(cachedRecordings)
                playerHandler.removeCallbacks(playerTicker)
                if (CallRecordingsHelper.playingUri != null) {
                    playerHandler.post(playerTicker)
                }
            }
        }
    }

    private fun renderHistoryRows(history: List<ArchivedCallEntry>, recordings: List<CallRecordingItem>) {
        val container = binding.detailsHistoryContainer
        container.removeAllViews()
        val dp = resources.displayMetrics.density
        val dateFmt = SimpleDateFormat("dd/MM/yy hh:mm a", Locale.getDefault())

        if (history.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = getString(R.string.no_previous_calls)
                setTextColor(Color.parseColor("#6E6E73"))
                textSize = 13f
                setPadding((16 * dp).toInt(), (16 * dp).toInt(), (16 * dp).toInt(), (16 * dp).toInt())
            }
            container.addView(emptyTv)
            return
        }

        val hasMore = history.size > 10
        binding.detailsBtnViewAll.beVisibleIf(hasMore)
        if (hasMore) {
            binding.detailsBtnViewAll.text = if (showAllHistory) "Show less" else "View all (${history.size})"
        }
        val visibleHistory = if (showAllHistory) history else history.take(10)

        visibleHistory.forEachIndexed { idx, entry ->
            val startSec = entry.startTS / 1000L
            val endSec = startSec + entry.duration.coerceAtLeast(0).toLong()
            val matchedRec = if (entry.duration > 0) {
                recordings
                    .filter { rec ->
                        val timeOk = rec.dateModifiedSec in (endSec - 15L)..(endSec + 45L)
                        val recDur = (rec.durationMs / 1000L).toInt()
                        val durOk = recDur <= 0 || kotlin.math.abs(recDur - entry.duration) <= 25
                        timeOk && durOk
                    }
                    .minByOrNull { kotlin.math.abs(it.dateModifiedSec - endSec) }
            } else {
                null
            }

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((14 * dp).toInt(), (11 * dp).toInt(), (14 * dp).toInt(), (11 * dp).toInt())
            }

            val arrow = when (entry.type) {
                Calls.OUTGOING_TYPE -> "↗"
                Calls.MISSED_TYPE -> "↩"
                else -> "↙"
            }
            val arrowColor = when (entry.type) {
                Calls.OUTGOING_TYPE -> Color.parseColor("#4ADE80")
                Calls.MISSED_TYPE -> Color.parseColor("#E85D56")
                else -> Color.parseColor("#60A5FA")
            }
            val typeLabel = when (entry.type) {
                Calls.OUTGOING_TYPE -> "Outgoing"
                Calls.MISSED_TYPE -> "Missed"
                Calls.REJECTED_TYPE -> "Rejected"
                else -> "Incoming"
            }

            val arrowTv = TextView(this).apply {
                text = arrow
                setTextColor(arrowColor)
                textSize = 15f
                setPadding(0, 0, (12 * dp).toInt(), 0)
            }

            val infoCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val dateTv = TextView(this).apply {
                text = dateFmt.format(Date(entry.startTS))
                setTextColor(Color.parseColor("#EAEAEF"))
                textSize = 14f
            }
            val simPart = if (entry.simID > 0) "SIM ${entry.simID}  ·  " else ""
            val durPart = if (entry.duration > 0) "  ·  ${formatSecondsToShortTimeString(entry.duration)}" else ""
            val subTv = TextView(this).apply {
                text = "$simPart$typeLabel$durPart"
                setTextColor(Color.parseColor("#787880"))
                textSize = 12f
            }
            infoCol.addView(dateTv)
            infoCol.addView(subTv)

            row.addView(arrowTv)
            row.addView(infoCol)

            if (matchedRec != null) {
                val isRowPlaying = CallRecordingsHelper.playingUri == matchedRec.uri && CallRecordingsHelper.isPlaying()
                val playBtn = TextView(this).apply {
                    text = if (isRowPlaying) "❚❚" else "▶"
                    gravity = Gravity.CENTER
                    setTextColor(if (isRowPlaying) Color.parseColor("#4ADE80") else Color.parseColor("#EAEAEF"))
                    textSize = 13f
                    setBackgroundResource(if (isRowPlaying) R.drawable.bg_inline_call_pill else R.drawable.bg_oneplus_segment_active)
                    layoutParams = LinearLayout.LayoutParams((36 * dp).toInt(), (36 * dp).toInt())
                    setOnClickListener { ensureAudioAndPlay(matchedRec) }
                }
                row.addView(playBtn)
            }

            container.addView(row)

            if (idx < visibleHistory.lastIndex) {
                val div = View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (1 * dp).toInt().coerceAtLeast(1)).apply {
                        setMargins((14 * dp).toInt(), 0, (14 * dp).toInt(), 0)
                    }
                    setBackgroundColor(Color.parseColor("#14FFFFFF"))
                }
                container.addView(div)
            }
        }
    }

    private fun renderRecordingsSection(recordings: List<CallRecordingItem>) {
        binding.detailsRecordingsHeader.beVisibleIf(recordings.isNotEmpty())
        binding.detailsRecordingsContainer.beVisibleIf(recordings.isNotEmpty())
        if (recordings.isEmpty()) return

        val container = binding.detailsRecordingsContainer
        container.removeAllViews()
        val dp = resources.displayMetrics.density

        recordings.forEachIndexed { idx, rec ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
                setOnClickListener { ensureAudioAndPlay(rec) }
            }
            val infoCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            infoCol.addView(TextView(this).apply {
                text = rec.displayName
                setTextColor(Color.parseColor("#DCDCE2"))
                textSize = 13f
                maxLines = 1
            })
            infoCol.addView(TextView(this).apply {
                text = "${rec.formattedDate()}  ·  ${rec.formattedDuration()}"
                setTextColor(Color.parseColor("#787880"))
                textSize = 11.5f
            })
            val isRecPlaying = CallRecordingsHelper.playingUri == rec.uri && CallRecordingsHelper.isPlaying()
            val playBtn = TextView(this).apply {
                text = if (isRecPlaying) "❚❚" else "▶"
                gravity = Gravity.CENTER
                setTextColor(if (isRecPlaying) Color.parseColor("#4ADE80") else Color.parseColor("#EAEAEF"))
                textSize = 13f
                setBackgroundResource(if (isRecPlaying) R.drawable.bg_inline_call_pill else R.drawable.bg_oneplus_segment_active)
                layoutParams = LinearLayout.LayoutParams((36 * dp).toInt(), (36 * dp).toInt())
                setOnClickListener { ensureAudioAndPlay(rec) }
            }
            row.addView(infoCol)
            row.addView(playBtn)
            container.addView(row)

            if (idx < recordings.lastIndex) {
                container.addView(View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (1 * dp).toInt().coerceAtLeast(1)).apply {
                        setMargins((14 * dp).toInt(), 0, (14 * dp).toInt(), 0)
                    }
                    setBackgroundColor(Color.parseColor("#14FFFFFF"))
                })
            }
        }
    }
}
