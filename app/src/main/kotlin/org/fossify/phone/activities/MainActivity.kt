package org.fossify.phone.activities

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.viewpager.widget.ViewPager
import com.google.android.material.snackbar.Snackbar
import me.grantland.widget.AutofitHelper
import org.fossify.commons.dialogs.ChangeViewTypeDialog
import org.fossify.commons.dialogs.ConfirmationDialog
import org.fossify.commons.dialogs.PermissionRequiredDialog
import org.fossify.commons.dialogs.RadioGroupDialog
import org.fossify.commons.extensions.*
import org.fossify.commons.helpers.*
import org.fossify.commons.models.FAQItem
import org.fossify.commons.models.RadioItem
import org.fossify.commons.models.contacts.Contact
import org.fossify.phone.BuildConfig
import org.fossify.phone.R
import org.fossify.phone.adapters.ViewPagerAdapter
import org.fossify.phone.databinding.ActivityMainBinding
import org.fossify.phone.dialogs.ChangeSortingDialog
import org.fossify.phone.dialogs.FilterContactSourcesDialog
import org.fossify.phone.extensions.areMultipleSIMsAvailable
import org.fossify.phone.extensions.callContactWithSim
import org.fossify.phone.extensions.clearMissedCalls
import org.fossify.phone.extensions.config
import org.fossify.phone.extensions.handleFullScreenNotificationsPermission
import org.fossify.phone.extensions.launchCreateNewContactIntent
import org.fossify.phone.extensions.startAddContactIntent
import org.fossify.phone.extensions.startCallWithConfirmationCheck
import org.fossify.phone.fragments.ContactsFragment
import org.fossify.phone.fragments.FavoritesFragment
import org.fossify.phone.fragments.MyViewPagerFragment
import org.fossify.phone.fragments.RecentsFragment
import org.fossify.phone.helpers.CallRecordingsHelper
import org.fossify.phone.helpers.OPEN_DIAL_PAD_AT_LAUNCH
import org.fossify.phone.helpers.RecentsHelper
import org.fossify.phone.helpers.tabsList
import org.fossify.phone.models.Events
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode

class MainActivity : SimpleActivity() {
    override var isSearchBarEnabled = true
    
    private val binding by viewBinding(ActivityMainBinding::inflate)

    private var launchedDialer = false
    private var isDialpadSheetVisible = false
    private val dialpadBuffer = StringBuilder()
    private var dialpadDragTracking = false
    private var dialpadDragTriggered = false
    private var dialpadDragStartX = 0f
    private var dialpadDragStartY = 0f
    private var pendingAudioPermissionCallback: ((Boolean) -> Unit)? = null
    private val audioPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            pendingAudioPermissionCallback?.invoke(granted)
            pendingAudioPermissionCallback = null
        }
    private var storedShowTabs = 0
    private var storedFontSize = 0
    private var storedStartNameWithSurname = false
    var cachedContacts = ArrayList<Contact>()

    override fun onCreate(savedInstanceState: Bundle?) {
        config.applyOnePlusDefaultsIfNeeded()
        super.onCreate(savedInstanceState)
        setContentView(binding.root)
        setupOptionsMenu()
        refreshMenuItems()
        setupEdgeToEdge(padBottomImeAndSystem = listOf(binding.iosBottomDockHolder))
        ViewCompat.setOnApplyWindowInsetsListener(binding.mainHolder) { view, insets ->
            val topInset = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            view.setPadding(view.paddingLeft, topInset, view.paddingRight, view.paddingBottom)
            insets
        }
        ViewCompat.requestApplyInsets(binding.mainHolder)

        EventBus.getDefault().register(this)
        launchedDialer = savedInstanceState?.getBoolean(OPEN_DIAL_PAD_AT_LAUNCH) ?: false

        if (isDefaultDialer()) {
            checkContactPermissions()

            if (!config.wasOverlaySnackbarConfirmed && !Settings.canDrawOverlays(this)) {
                val snackbar = Snackbar.make(
                    binding.mainHolder,
                    R.string.allow_displaying_over_other_apps,
                    Snackbar.LENGTH_INDEFINITE
                ).setAction(R.string.ok) {
                    config.wasOverlaySnackbarConfirmed = true
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
                }

                snackbar.setBackgroundTint(getProperBackgroundColor().darkenColor())
                snackbar.setTextColor(getProperTextColor())
                snackbar.setActionTextColor(getProperTextColor())
                snackbar.show()
            }

            handleFullScreenNotificationsPermission { granted ->
                if (!granted) {
                    toast(org.fossify.commons.R.string.notifications_disabled)
                }
            }
        } else {
            if (!config.askedDefaultDialerOnce) {
                config.askedDefaultDialerOnce = true
                launchSetDefaultDialerIntent()
            } else {
                checkContactPermissions()
            }
        }

        if (isQPlus() && (config.blockUnknownNumbers || config.blockHiddenNumbers)) {
            setDefaultCallerIdApp()
        }

        setupTabs()
        setupOnePlusDialpadSheet()
        setupIosBottomDock()
        Contact.sorting = config.sorting
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (binding.oneplusDialpadSheet.isVisible()) {
            val sheet = binding.oneplusDialpadSheet
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val rect = android.graphics.Rect()
                    sheet.getGlobalVisibleRect(rect)
                    dialpadDragTracking = rect.contains(ev.rawX.toInt(), ev.rawY.toInt())
                    dialpadDragTriggered = false
                    dialpadDragStartX = ev.rawX
                    dialpadDragStartY = ev.rawY
                }
                MotionEvent.ACTION_MOVE -> {
                    if (dialpadDragTracking) {
                        val dy = ev.rawY - dialpadDragStartY
                        val dx = kotlin.math.abs(ev.rawX - dialpadDragStartX)
                        val startSlop = 24f * resources.displayMetrics.density
                        if (!dialpadDragTriggered && dy > startSlop && dy > dx * 1.5f) {
                            dialpadDragTriggered = true
                            val cancelEvent = MotionEvent.obtain(ev).apply {
                                action = MotionEvent.ACTION_CANCEL
                            }
                            super.dispatchTouchEvent(cancelEvent)
                            cancelEvent.recycle()
                        }
                        if (dialpadDragTriggered) {
                            sheet.translationY = dy.coerceAtLeast(0f)
                            return true
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dialpadDragTracking = false
                    if (dialpadDragTriggered) {
                        dialpadDragTriggered = false
                        val dismissDist = maxOf(140f * resources.displayMetrics.density, sheet.height * 0.35f)
                        if (sheet.translationY >= dismissDist) {
                            setDialpadSheetVisible(false)
                        } else {
                            sheet.animate().translationY(0f).setDuration(160L).start()
                        }
                        return true
                    }
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onResume() {
        super.onResume()
        if (storedShowTabs != config.showTabs) {
            config.lastUsedViewPagerPage = 0
            System.exit(0)
            return
        }

        updateMenuColors()
        val properPrimaryColor = getProperPrimaryColor()
        val dialpadIcon = resources.getColoredDrawableWithColor(R.drawable.ic_dialpad_vector, properPrimaryColor.getContrastColor())
        binding.mainDialpadButton.setImageDrawable(dialpadIcon)

        updateTextColors(binding.mainHolder)
        setupTabColors()
        updateOnePlusDialpadSimButtons()
        styleOnePlusDialpadSheet()
        updateIosBottomDockState()

        getAllFragments().forEach {
            it?.setupColors(getProperTextColor(), getProperPrimaryColor(), getProperPrimaryColor())
        }

        val configStartNameWithSurname = config.startNameWithSurname
        if (storedStartNameWithSurname != configStartNameWithSurname) {
            getContactsFragment()?.startNameWithSurnameChanged(configStartNameWithSurname)
            getFavoritesFragment()?.startNameWithSurnameChanged(configStartNameWithSurname)
            storedStartNameWithSurname = config.startNameWithSurname
        }

        if (!binding.mainMenu.isSearchOpen) {
            refreshItems(true)
        }

        val configFontSize = config.fontSize
        if (storedFontSize != configFontSize) {
            getAllFragments().forEach {
                it?.fontSizeChanged()
            }
        }

        checkShortcuts()
        Handler().postDelayed({
            getRecentsFragment()?.refreshItems()
        }, 2000)
    }

    override fun onPause() {
        super.onPause()
        storedShowTabs = config.showTabs
        storedStartNameWithSurname = config.startNameWithSurname
        config.lastUsedViewPagerPage = binding.viewPager.currentItem
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, resultData: Intent?) {
        super.onActivityResult(requestCode, resultCode, resultData)
        // we don't really care about the result, the app can work without being the default Dialer too
        if (requestCode == REQUEST_CODE_SET_DEFAULT_DIALER) {
            checkContactPermissions()
        } else if (requestCode == REQUEST_CODE_SET_DEFAULT_CALLER_ID && resultCode != Activity.RESULT_OK) {
            toast(R.string.must_make_default_caller_id_app, length = Toast.LENGTH_LONG)
            baseConfig.blockUnknownNumbers = false
            baseConfig.blockHiddenNumbers = false
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(OPEN_DIAL_PAD_AT_LAUNCH, launchedDialer)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshItems()
    }

    override fun onBackPressedCompat(): Boolean {
        return when {
            binding.mainMenu.isVisible() || binding.mainMenu.isSearchOpen -> {
                closeSearchFromDock()
                true
            }
            dialpadBuffer.isNotEmpty() -> {
                clearOnePlusDialpadInput()
                true
            }
            isDialpadSheetVisible || binding.oneplusDialpadSheet.isVisible() -> {
                setDialpadSheetVisible(false)
                true
            }
            else -> false
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        CallRecordingsHelper.stopPlayback()
        EventBus.getDefault().unregister(this)
    }

    fun requestAudioPermissionForRecording(callback: (Boolean) -> Unit) {
        pendingAudioPermissionCallback = callback
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        audioPermissionLauncher.launch(perm)
    }

    private fun refreshMenuItems() {
        val currentFragment = getCurrentFragment()
        binding.mainMenu.requireToolbar().menu.apply {
            findItem(R.id.clear_call_history).isVisible = false
            findItem(R.id.sort).isVisible = currentFragment != getRecentsFragment()
            findItem(R.id.filter).isVisible = true
            findItem(R.id.create_new_contact).isVisible = currentFragment == getContactsFragment()
            findItem(R.id.change_view_type).isVisible = currentFragment == getFavoritesFragment()
            findItem(R.id.column_count).isVisible = currentFragment == getFavoritesFragment() && config.viewType == VIEW_TYPE_GRID
            findItem(R.id.more_apps_from_us).isVisible = false
        }
    }

    private fun setupOptionsMenu() {
        binding.mainMenu.apply {
            requireToolbar().inflateMenu(R.menu.menu)
            toggleHideOnScroll(false)
            setupMenu()

            onSearchClosedListener = {
                getAllFragments().forEach {
                    it?.onSearchQueryChanged("")
                }
                hideKeyboard()
                beGone()
                updateIosBottomDockState()
            }

            onSearchTextChangedListener = { text ->
                getCurrentFragment()?.onSearchQueryChanged(text)
            }

            requireToolbar().setOnMenuItemClickListener { menuItem ->
                when (menuItem.itemId) {
                    R.id.clear_call_history -> clearCallHistory()
                    R.id.create_new_contact -> launchCreateNewContactIntent()
                    R.id.sort -> showSortingDialog(showCustomSorting = getCurrentFragment() is FavoritesFragment)
                    R.id.filter -> {
                        if (getCurrentFragment() == getRecentsFragment()) {
                            getRecentsFragment()?.showCallLogFilterDialog()
                        } else {
                            showFilterDialog()
                        }
                    }
                    R.id.more_apps_from_us -> launchMoreAppsFromUsIntent()
                    R.id.settings -> launchSettings()
                    R.id.change_view_type -> changeViewType()
                    R.id.column_count -> changeColumnCount()
                    R.id.about -> launchAbout()
                    else -> return@setOnMenuItemClickListener false
                }
                return@setOnMenuItemClickListener true
            }
        }
    }

    private fun changeColumnCount() {
        val items = ArrayList<RadioItem>()
        for (i in 1..CONTACTS_GRID_MAX_COLUMNS_COUNT) {
            items.add(RadioItem(i, resources.getQuantityString(R.plurals.column_counts, i, i)))
        }

        val currentColumnCount = config.contactsGridColumnCount
        RadioGroupDialog(this, ArrayList(items), currentColumnCount) {
            val newColumnCount = it as Int
            if (currentColumnCount != newColumnCount) {
                config.contactsGridColumnCount = newColumnCount
                getFavoritesFragment()?.columnCountChanged()
            }
        }
    }

    private fun changeViewType() {
        ChangeViewTypeDialog(this) {
            refreshMenuItems()
            getFavoritesFragment()?.refreshItems()
        }
    }

    private fun updateMenuColors() {
        binding.mainMenu.updateColors()
        binding.mainMenu.setBackgroundColor(Color.BLACK)
    }

    private fun checkContactPermissions() {
        handlePermission(PERMISSION_READ_CONTACTS) {
            handlePermission(PERMISSION_READ_PHONE_STATE) {
                updateOnePlusDialpadSimButtons()
                initFragments()
            }
        }
    }

    private fun clearCallHistory() {
        val confirmationText = "${getString(R.string.clear_history_confirmation)}\n\n${getString(R.string.cannot_be_undone)}"
        ConfirmationDialog(this, confirmationText) {
            RecentsHelper(this).removeAllRecentCalls(this) {
                runOnUiThread {
                    getRecentsFragment()?.refreshItems(invalidate = true)
                }
            }
        }
    }

    @SuppressLint("NewApi")
    private fun checkShortcuts() {
        val appIconColor = config.appIconColor
        if (isNougatMR1Plus() && config.lastHandledShortcutColor != appIconColor) {
            val launchDialpad = getLaunchDialpadShortcut(appIconColor)

            try {
                shortcutManager.dynamicShortcuts = listOf(launchDialpad)
                config.lastHandledShortcutColor = appIconColor
            } catch (ignored: Exception) {
            }
        }
    }

    @SuppressLint("NewApi")
    private fun getLaunchDialpadShortcut(appIconColor: Int): ShortcutInfo {
        val newEvent = getString(R.string.dialpad)
        val drawable = resources.getDrawable(R.drawable.shortcut_dialpad)
        (drawable as LayerDrawable).findDrawableByLayerId(R.id.shortcut_dialpad_background).applyColorFilter(appIconColor)
        val bmp = drawable.convertToBitmap()

        val intent = Intent(this, DialpadActivity::class.java)
        intent.action = Intent.ACTION_VIEW
        return ShortcutInfo.Builder(this, "launch_dialpad")
            .setShortLabel(newEvent)
            .setLongLabel(newEvent)
            .setIcon(Icon.createWithBitmap(bmp))
            .setIntent(intent)
            .build()
    }

    private fun setupTabColors() {
        val activeView = binding.mainTabsHolder.getTabAt(binding.viewPager.currentItem)?.customView
        updateBottomTabItemColors(activeView, true, getSelectedTabDrawableIds()[binding.viewPager.currentItem])

        getInactiveTabIndexes(binding.viewPager.currentItem).forEach { index ->
            val inactiveView = binding.mainTabsHolder.getTabAt(index)?.customView
            updateBottomTabItemColors(inactiveView, false, getDeselectedTabDrawableIds()[index])
        }

        val bottomBarColor = getBottomNavigationBackgroundColor()
        binding.mainTabsHolder.setBackgroundColor(bottomBarColor)
        binding.mainTabsHolder.beGone()
    }

    private fun getInactiveTabIndexes(activeIndex: Int) = (0 until binding.mainTabsHolder.tabCount).filter { it != activeIndex }

    private fun getSelectedTabDrawableIds(): List<Int> {
        val showTabs = config.showTabs
        val icons = mutableListOf<Int>()

        if (showTabs and TAB_CONTACTS != 0) {
            icons.add(R.drawable.ic_person_vector)
        }

        if (showTabs and TAB_FAVORITES != 0) {
            icons.add(R.drawable.ic_star_vector)
        }

        if (showTabs and TAB_CALL_HISTORY != 0) {
            icons.add(R.drawable.ic_clock_filled_vector)
        }

        return icons
    }

    private fun getDeselectedTabDrawableIds(): ArrayList<Int> {
        val showTabs = config.showTabs
        val icons = ArrayList<Int>()

        if (showTabs and TAB_CONTACTS != 0) {
            icons.add(R.drawable.ic_person_outline_vector)
        }

        if (showTabs and TAB_FAVORITES != 0) {
            icons.add(R.drawable.ic_star_outline_vector)
        }

        if (showTabs and TAB_CALL_HISTORY != 0) {
            icons.add(R.drawable.ic_clock_vector)
        }

        return icons
    }

    private fun initFragments() {
        binding.viewPager.offscreenPageLimit = 2
        binding.viewPager.addOnPageChangeListener(object : ViewPager.OnPageChangeListener {
            override fun onPageScrollStateChanged(state: Int) {}

            override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {}

            override fun onPageSelected(position: Int) {
                binding.mainTabsHolder.getTabAt(position)?.select()
                getAllFragments().forEach {
                    it?.finishActMode()
                }
                refreshMenuItems()
                setDialpadSheetVisible(false)
                updateIosBottomDockState()
            }
        })

        // selecting the proper tab sometimes glitches, add an extra selector to make sure we have it right
        binding.mainTabsHolder.onGlobalLayout {
            Handler().postDelayed({
                var wantedTab = getDefaultTab()

                // open the Recents tab if we got here by clicking a missed call notification
                if (intent.action == Intent.ACTION_VIEW && config.showTabs and TAB_CALL_HISTORY > 0) {
                    wantedTab = binding.mainTabsHolder.tabCount - 1
                }

                binding.mainTabsHolder.getTabAt(wantedTab)?.select()
                refreshMenuItems()
            }, 100L)
        }

        binding.mainDialpadButton.setOnClickListener {
            val recentsIndex = tabsList.filter { it and config.showTabs != 0 }.indexOf(TAB_CALL_HISTORY)
            if (recentsIndex >= 0 && binding.viewPager.currentItem != recentsIndex) {
                binding.viewPager.currentItem = recentsIndex
            }
            setDialpadSheetVisible(true)
        }

        binding.viewPager.onGlobalLayout {
            refreshMenuItems()
        }

        if (config.openDialPadAtLaunch && !launchedDialer) {
            launchDialpad()
            launchedDialer = true
        }
    }

    private fun setupTabs() {
        binding.viewPager.adapter = null
        binding.mainTabsHolder.removeAllTabs()
        tabsList.forEachIndexed { index, value ->
            if (config.showTabs and value != 0) {
                binding.mainTabsHolder.newTab().setCustomView(R.layout.bottom_tablayout_item).apply {
                    customView?.findViewById<ImageView>(R.id.tab_item_icon)?.setImageDrawable(getTabIcon(index))
                    customView?.findViewById<TextView>(R.id.tab_item_label)?.text = getTabLabel(index)
                    AutofitHelper.create(customView?.findViewById(R.id.tab_item_label))
                    binding.mainTabsHolder.addTab(this)
                }
            }
        }

        binding.mainTabsHolder.onTabSelectionChanged(
            tabUnselectedAction = {
                updateBottomTabItemColors(it.customView, false, getDeselectedTabDrawableIds()[it.position])
            },
            tabSelectedAction = {
                getCurrentFragment()?.onSearchQueryChanged(binding.mainMenu.getCurrentQuery())
                binding.viewPager.currentItem = it.position
                updateBottomTabItemColors(it.customView, true, getSelectedTabDrawableIds()[it.position])

                val lastPosition = binding.mainTabsHolder.tabCount - 1
                if (it.position == lastPosition && config.showTabs and TAB_CALL_HISTORY > 0) {
                    clearMissedCalls()
                }
            }
        )

        binding.mainTabsHolder.beGone()
        storedShowTabs = config.showTabs
        storedStartNameWithSurname = config.startNameWithSurname
    }

    private fun getTabIcon(position: Int): Drawable {
        val drawableId = when (position) {
            0 -> R.drawable.ic_person_vector
            1 -> R.drawable.ic_star_vector
            else -> R.drawable.ic_clock_vector
        }

        return resources.getColoredDrawableWithColor(drawableId, getProperTextColor())
    }

    private fun getTabLabel(position: Int): String {
        val stringId = when (position) {
            0 -> R.string.contacts_tab
            1 -> R.string.favorites_tab
            else -> R.string.call_history_tab
        }

        return resources.getString(stringId)
    }

    private fun refreshItems(openLastTab: Boolean = false) {
        if (isDestroyed || isFinishing) {
            return
        }

        binding.apply {
            if (viewPager.adapter == null) {
                viewPager.adapter = ViewPagerAdapter(this@MainActivity)
                viewPager.currentItem = if (openLastTab) config.lastUsedViewPagerPage else getDefaultTab()
                viewPager.onGlobalLayout {
                    refreshFragments()
                }
            } else {
                refreshFragments()
            }
        }
    }

    private fun launchDialpad() {
        Intent(applicationContext, DialpadActivity::class.java).apply {
            startActivity(this)
        }
    }

    fun refreshFragments() {
        cacheContacts()
        getContactsFragment()?.refreshItems()
        getFavoritesFragment()?.refreshItems()
        getRecentsFragment()?.refreshItems()
    }

    private fun getAllFragments(): ArrayList<MyViewPagerFragment<*>?> {
        val showTabs = config.showTabs
        val fragments = arrayListOf<MyViewPagerFragment<*>?>()

        if (showTabs and TAB_CONTACTS > 0) {
            fragments.add(getContactsFragment())
        }

        if (showTabs and TAB_FAVORITES > 0) {
            fragments.add(getFavoritesFragment())
        }

        if (showTabs and TAB_CALL_HISTORY > 0) {
            fragments.add(getRecentsFragment())
        }

        return fragments
    }

    private fun getCurrentFragment(): MyViewPagerFragment<*>? = getAllFragments().getOrNull(binding.viewPager.currentItem)

    private fun getContactsFragment(): ContactsFragment? = findViewById(R.id.contacts_fragment)

    private fun getFavoritesFragment(): FavoritesFragment? = findViewById(R.id.favorites_fragment)

    private fun getRecentsFragment(): RecentsFragment? = findViewById(R.id.recents_fragment)

    private fun getDefaultTab(): Int {
        val showTabsMask = config.showTabs
        return when (config.defaultTab) {
            TAB_LAST_USED -> if (config.lastUsedViewPagerPage < binding.mainTabsHolder.tabCount) config.lastUsedViewPagerPage else 0
            TAB_CONTACTS -> 0
            TAB_FAVORITES -> if (showTabsMask and TAB_CONTACTS > 0) 1 else 0
            else -> {
                if (showTabsMask and TAB_CALL_HISTORY > 0) {
                    if (showTabsMask and TAB_CONTACTS > 0) {
                        if (showTabsMask and TAB_FAVORITES > 0) {
                            2
                        } else {
                            1
                        }
                    } else {
                        if (showTabsMask and TAB_FAVORITES > 0) {
                            1
                        } else {
                            0
                        }
                    }
                } else {
                    0
                }
            }
        }
    }

    private fun launchSettings() {
        hideKeyboard()
        startActivity(Intent(applicationContext, SettingsActivity::class.java))
    }

    private fun launchAbout() {
        val licenses = LICENSE_GLIDE or LICENSE_INDICATOR_FAST_SCROLL or LICENSE_AUTOFITTEXTVIEW

        val faqItems = arrayListOf(
            FAQItem(R.string.faq_1_title, R.string.faq_1_text),
            FAQItem(R.string.faq_2_title, R.string.faq_2_text),
            FAQItem(R.string.faq_3_title, R.string.faq_3_text),
            FAQItem(R.string.faq_9_title_commons, R.string.faq_9_text_commons)
        )

        if (resources.getBoolean(R.bool.is_google_play_build)) {
            faqItems.add(FAQItem(R.string.faq_2_title_commons, R.string.faq_2_text_commons))
            faqItems.add(FAQItem(R.string.faq_6_title_commons, R.string.faq_6_text_commons))
        }

        startAboutActivity(R.string.app_name, licenses, BuildConfig.VERSION_NAME, faqItems, true)
    }

    private fun showSortingDialog(showCustomSorting: Boolean) {
        ChangeSortingDialog(this, showCustomSorting) {
            getFavoritesFragment()?.refreshItems {
                if (binding.mainMenu.isSearchOpen) {
                    getCurrentFragment()?.onSearchQueryChanged(binding.mainMenu.getCurrentQuery())
                }
            }

            getContactsFragment()?.refreshItems {
                if (binding.mainMenu.isSearchOpen) {
                    getCurrentFragment()?.onSearchQueryChanged(binding.mainMenu.getCurrentQuery())
                }
            }
        }
    }

    private fun showFilterDialog() {
        FilterContactSourcesDialog(this) {
            getFavoritesFragment()?.refreshItems {
                if (binding.mainMenu.isSearchOpen) {
                    getCurrentFragment()?.onSearchQueryChanged(binding.mainMenu.getCurrentQuery())
                }
            }

            getContactsFragment()?.refreshItems {
                if (binding.mainMenu.isSearchOpen) {
                    getCurrentFragment()?.onSearchQueryChanged(binding.mainMenu.getCurrentQuery())
                }
            }

            getRecentsFragment()?.refreshItems {
                if (binding.mainMenu.isSearchOpen) {
                    getCurrentFragment()?.onSearchQueryChanged(binding.mainMenu.getCurrentQuery())
                }
            }
        }
    }

    fun cacheContacts() {
        val privateCursor = getMyContactsCursor(favoritesOnly = false, withPhoneNumbersOnly = true)
        ContactsHelper(this).getContacts(getAll = true, showOnlyContactsWithNumbers = true) { contacts ->
            if (SMT_PRIVATE !in config.ignoredContactSources) {
                val privateContacts = MyContactsContentProvider.getContacts(this, privateCursor)
                if (privateContacts.isNotEmpty()) {
                    contacts.addAll(privateContacts)
                    contacts.sort()
                }
            }

            try {
                cachedContacts.clear()
                cachedContacts.addAll(contacts)
            } catch (ignored: Exception) {
            }
        }
    }

    private fun setupOnePlusDialpadSheet() {
        binding.opDialpadKeys.apply {
            val keyPairs = listOf(
                dialpad1Holder to '1',
                dialpad2Holder to '2',
                dialpad3Holder to '3',
                dialpad4Holder to '4',
                dialpad5Holder to '5',
                dialpad6Holder to '6',
                dialpad7Holder to '7',
                dialpad8Holder to '8',
                dialpad9Holder to '9',
                dialpad0Holder to '0',
                dialpadAsteriskHolder to '*',
                dialpadHashtagHolder to '#'
            )
            keyPairs.forEach { (view, char) ->
                view.setOnClickListener {
                    if (config.dialpadVibration) {
                        view.performHapticFeedback()
                    }
                    view.animate().scaleX(0.92f).scaleY(0.92f).setDuration(60L).withEndAction {
                        view.animate().scaleX(1f).scaleY(1f).setDuration(90L).start()
                    }.start()
                    appendOnePlusDialpadChar(char)
                }
            }
            dialpad0Holder.setOnLongClickListener {
                if (config.dialpadVibration) {
                    it.performHapticFeedback()
                }
                appendOnePlusDialpadChar('+')
                true
            }
        }

        var handleDownY = 0f
        var handleMoved = false
        val dragTouchListener = View.OnTouchListener { _, event ->
            val sheet = binding.oneplusDialpadSheet
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    handleDownY = event.rawY
                    handleMoved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = (event.rawY - handleDownY).coerceAtLeast(0f)
                    if (dy > 14f) {
                        handleMoved = true
                        sheet.translationY = dy
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dy = event.rawY - handleDownY
                    if (handleMoved && dy > 70f) {
                        setDialpadSheetVisible(false)
                    } else if (!handleMoved) {
                        binding.opDialpadPaste.beVisible()
                        sheet.animate().translationY(0f).setDuration(120L).start()
                    } else {
                        sheet.animate().translationY(0f).setDuration(140L).start()
                    }
                    true
                }
                else -> false
            }
        }
        binding.opDialpadInputRow.setOnTouchListener(dragTouchListener)
        binding.opDialpadInput.setOnTouchListener(dragTouchListener)

        binding.opDialpadHide.setOnClickListener {
            setDialpadSheetVisible(false)
        }

        binding.opDialpadBackspace.setOnClickListener {
            if (dialpadBuffer.isNotEmpty()) {
                if (config.dialpadVibration) {
                    it.performHapticFeedback()
                }
                dialpadBuffer.deleteCharAt(dialpadBuffer.length - 1)
                updateOnePlusDialpadInput()
            }
        }

        binding.opDialpadBackspace.setOnLongClickListener {
            clearOnePlusDialpadInput()
            true
        }

        binding.opCallSim1.setOnClickListener {
            placeOnePlusDialpadCall(useMainSim = true)
        }

        binding.opCallSim2.setOnClickListener {
            placeOnePlusDialpadCall(useMainSim = false)
        }

        binding.opAddContactBtn.setOnClickListener {
            val num = dialpadBuffer.toString().trim()
            if (num.isNotEmpty()) {
                startAddContactIntent(num)
            }
        }

        binding.opDialpadInput.showSoftInputOnFocus = false
        binding.opDialpadInput.onTextChangeListener { newText ->
            if (newText != dialpadBuffer.toString()) {
                dialpadBuffer.clear()
                dialpadBuffer.append(newText)
                binding.opAddContactBtn.beVisibleIf(newText.length >= 3)
                if (newText.isEmpty()) {
                    getRecentsFragment()?.onSearchClosed()
                } else {
                    getRecentsFragment()?.onSearchQueryChanged(newText)
                }
            }
        }

        binding.opDialpadPaste.setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            val clipText = cm?.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
            val cleaned = clipText.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
            binding.opDialpadPaste.beGone()
            if (cleaned.isNotEmpty()) {
                dialpadBuffer.clear()
                dialpadBuffer.append(cleaned)
                updateOnePlusDialpadInput()
            }
        }

        binding.mainHolder.setOnClickListener {
            collapseDialpadSheet()
        }

        updateOnePlusDialpadSimButtons()
        styleOnePlusDialpadSheet()
        setDialpadSheetVisible(false)
    }

    private fun styleOnePlusDialpadSheet() {
        binding.apply {
            opDialpadHide.applyColorFilter(Color.WHITE)
            opDialpadBackspace.applyColorFilter(Color.WHITE)
            opCallSim1Icon.applyColorFilter(Color.WHITE)
            opCallSim2Icon.applyColorFilter(Color.WHITE)
            opDialpadInput.setTextColor(Color.WHITE)
            opDialpadKeys.apply {
                arrayOf(
                    dialpad0, dialpad1, dialpad2, dialpad3, dialpad4,
                    dialpad5, dialpad6, dialpad7, dialpad8, dialpad9,
                    dialpadAsterisk, dialpadHashtag
                ).forEach { it.setTextColor(Color.WHITE) }
                val subColor = getColor(R.color.op_text_secondary)
                arrayOf(
                    dialpad2Letters, dialpad3Letters, dialpad4Letters, dialpad5Letters,
                    dialpad6Letters, dialpad7Letters, dialpad8Letters, dialpad9Letters,
                    dialpadPlusLetters
                ).forEach { it.setTextColor(subColor) }
            }
        }
    }

    private fun updateOnePlusDialpadSimButtons() {
        val multiSim = areMultipleSIMsAvailable()
        binding.opCallSim2.beVisibleIf(multiSim)
        binding.opCallSim1Label.text = getString(if (multiSim) R.string.sim_1 else R.string.call_label)
    }

    private fun appendOnePlusDialpadChar(char: Char) {
        binding.opDialpadPaste.beGone()
        dialpadBuffer.append(char)
        updateOnePlusDialpadInput()
    }

    private fun clearOnePlusDialpadInput() {
        if (dialpadBuffer.isNotEmpty()) {
            dialpadBuffer.clear()
            updateOnePlusDialpadInput()
        }
    }

    private fun updateOnePlusDialpadInput() {
        val text = dialpadBuffer.toString()
        if (binding.opDialpadInput.text.toString() != text) {
            binding.opDialpadInput.setText(text)
            binding.opDialpadInput.setSelection(text.length)
        }
        binding.opAddContactBtn.beVisibleIf(text.length >= 3)
        if (text.isEmpty()) {
            getRecentsFragment()?.onSearchClosed()
        } else {
            getRecentsFragment()?.onSearchQueryChanged(text)
        }
    }

    private fun placeOnePlusDialpadCall(useMainSim: Boolean) {
        val number = dialpadBuffer.toString().trim()
        if (number.isEmpty()) {
            val lastNumber = getRecentsFragment()?.getLastCalledNumber().orEmpty()
            if (lastNumber.isNotEmpty()) {
                dialpadBuffer.append(lastNumber)
                updateOnePlusDialpadInput()
            }
            return
        }

        if (areMultipleSIMsAvailable()) {
            callContactWithSim(number, useMainSim)
        } else {
            startCallWithConfirmationCheck(number, number)
        }
    }

    fun collapseDialpadSheet() {
        if (binding.oneplusDialpadSheet.isVisible()) {
            setDialpadSheetVisible(false)
        }
    }

    private fun setDialpadSheetVisible(visible: Boolean, updatePreference: Boolean = true) {
        if (updatePreference) {
            isDialpadSheetVisible = visible
        }
        val sheet = binding.oneplusDialpadSheet
        sheet.animate().cancel()
        binding.mainDialpadButton.beVisibleIf(false)
        if (!visible) {
            binding.opDialpadPaste.beGone()
        }
        if (visible) {
            if (!sheet.isVisible()) {
                sheet.beVisible()
                sheet.post {
                    val h = if (sheet.height > 0) sheet.height.toFloat() else 600f
                    sheet.translationY = h
                    sheet.animate().translationY(0f).setDuration(180L).start()
                }
            } else {
                sheet.animate().translationY(0f).setDuration(150L).start()
            }
        } else {
            if (sheet.isVisible()) {
                val h = if (sheet.height > 0) sheet.height.toFloat() else 600f
                sheet.animate()
                    .translationY(h)
                    .setDuration(180L)
                    .withEndAction {
                        sheet.beGone()
                        sheet.translationY = 0f
                        updateIosBottomDockState(keypadOpenOverride = false)
                    }
                    .start()
            } else {
                sheet.beGone()
                sheet.translationY = 0f
            }
        }
        updateIosBottomDockState(keypadOpenOverride = visible)
    }

    private fun setupIosBottomDock() {
        binding.apply {
            iosTabFavorites.setOnClickListener {
                switchToTabMask(TAB_FAVORITES)
                setDialpadSheetVisible(false)
                updateIosBottomDockState()
            }

            iosTabRecents.setOnClickListener {
                switchToTabMask(TAB_CALL_HISTORY)
                clearMissedCalls()
                setDialpadSheetVisible(false)
                updateIosBottomDockState()
            }

            iosTabContacts.setOnClickListener {
                switchToTabMask(TAB_CONTACTS)
                setDialpadSheetVisible(false)
                updateIosBottomDockState()
            }

            iosTabKeypad.setOnClickListener {
                val onRecents = getCurrentFragment() == getRecentsFragment()
                if (!onRecents) {
                    switchToTabMask(TAB_CALL_HISTORY)
                    setDialpadSheetVisible(true)
                } else {
                    setDialpadSheetVisible(!oneplusDialpadSheet.isVisible())
                }
                updateIosBottomDockState()
            }

            iosTabSearch.setOnClickListener {
                if (binding.mainMenu.isVisible()) {
                    closeSearchFromDock()
                } else {
                    collapseDialpadSheet()
                    openSearchFromDock()
                }
            }
        }
        updateIosBottomDockState(keypadOpenOverride = false)
    }

    private fun switchToTabMask(tabMask: Int) {
        val visibleTabs = tabsList.filter { it and config.showTabs != 0 }
        val targetIndex = visibleTabs.indexOf(tabMask)
        if (targetIndex >= 0 && binding.viewPager.currentItem != targetIndex) {
            binding.viewPager.currentItem = targetIndex
        }
    }

    private fun updateIosBottomDockState(keypadOpenOverride: Boolean? = null) {
        val activeColor = Color.parseColor("#DCDCE2")
        val inactiveColor = Color.parseColor("#76767E")
        val currentFragment = getCurrentFragment()
        val keypadOpen = keypadOpenOverride ?: (isDialpadSheetVisible && binding.oneplusDialpadSheet.isVisible())

        val favActive = currentFragment != null && currentFragment == getFavoritesFragment() && !keypadOpen
        val recentsActive = currentFragment != null && currentFragment == getRecentsFragment() && !keypadOpen
        val contactsActive = currentFragment != null && currentFragment == getContactsFragment() && !keypadOpen

        binding.apply {
            iosTabFavorites.setBackgroundResource(if (favActive) R.drawable.bg_dock_tab_active else 0)
            iosTabFavoritesIcon.setImageResource(if (favActive) R.drawable.ic_star_vector else R.drawable.ic_star_outline_vector)
            iosTabFavoritesIcon.applyColorFilter(if (favActive) activeColor else inactiveColor)
            iosTabFavoritesLabel.setTextColor(if (favActive) activeColor else inactiveColor)

            iosTabRecents.setBackgroundResource(if (recentsActive) R.drawable.bg_dock_tab_active else 0)
            iosTabRecentsIcon.setImageResource(if (recentsActive) R.drawable.ic_clock_filled_vector else R.drawable.ic_clock_vector)
            iosTabRecentsIcon.applyColorFilter(if (recentsActive) activeColor else inactiveColor)
            iosTabRecentsLabel.setTextColor(if (recentsActive) activeColor else inactiveColor)

            iosTabContacts.setBackgroundResource(if (contactsActive) R.drawable.bg_dock_tab_active else 0)
            iosTabContactsIcon.setImageResource(if (contactsActive) R.drawable.ic_person_vector else R.drawable.ic_person_outline_vector)
            iosTabContactsIcon.applyColorFilter(if (contactsActive) activeColor else inactiveColor)
            iosTabContactsLabel.setTextColor(if (contactsActive) activeColor else inactiveColor)

            iosTabKeypad.setBackgroundResource(if (keypadOpen) R.drawable.bg_dock_tab_active else 0)
            iosTabKeypadIcon.applyColorFilter(if (keypadOpen) activeColor else inactiveColor)
            iosTabKeypadLabel.setTextColor(if (keypadOpen) activeColor else inactiveColor)

            iosTabSearch.applyColorFilter(if (mainMenu.isVisible()) activeColor else inactiveColor)
        }
    }

    private fun openSearchFromDock() {
        binding.mainMenu.beVisible()
        binding.mainMenu.post {
            val searchInput = findFirstEditText(binding.mainMenu)
            if (searchInput != null) {
                searchInput.requestFocus()
                searchInput.performClick()
                showKeyboard(searchInput)
            }
            updateIosBottomDockState()
        }
    }

    private fun closeSearchFromDock() {
        if (binding.mainMenu.isSearchOpen) {
            binding.mainMenu.closeSearch()
        }
        getAllFragments().forEach {
            it?.onSearchQueryChanged("")
        }
        hideKeyboard()
        binding.mainMenu.beGone()
        updateIosBottomDockState()
    }

    private fun findFirstEditText(view: View): EditText? {
        if (view is EditText) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val found = findFirstEditText(view.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun refreshCallLog(event: Events.RefreshCallLog) {
        getRecentsFragment()?.refreshItems()
    }
}
