/*

 This is the source code of exteraGram for Android.

 We do not and cannot prevent the use of our code,
 but be respectful and credit the original author.

 Copyright @exteraGram, 2022-2026
 Modifications Copyright @VibeGram, 2026

 Licensed under the GNU GPL v. 3 or later, with the additional terms
 in ADDITIONAL_TERMS.md at the root of the repository.

*/

package com.vibegram.messenger.preferences

import android.content.Context
import android.view.HapticFeedbackConstants
import android.view.View
import com.vibegram.messenger.plugins.PluginsController
import com.vibegram.messenger.plugins.ui.PluginsActivity
import com.vibegram.messenger.preferences.appearance.AppearancePreferencesActivity
import com.vibegram.messenger.preferences.chats.ChatsPreferencesActivity
import com.vibegram.messenger.preferences.components.HeaderSettingsCell
import com.vibegram.messenger.useSystemIconShape
import com.vibegram.messenger.utils.system.VibratorUtils
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import org.telegram.messenger.browser.Browser
import org.telegram.ui.ActionBar.ActionBar
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import java.util.ArrayList

class MainPreferencesActivity : BasePreferencesActivity() {

    enum class PreferenceItem {
        HEADER_CELL,
        GENERAL_CATEGORY,
        APPEARANCE_CATEGORY,
        CHATS_CATEGORY,
        PLUGINS_CATEGORY,
        OTHER_CATEGORY,
        ATTRIBUTION,
        SOURCE_CODE;

        val id: Int = ordinal + 1
    }

    private lateinit var headerSettingsCell: HeaderSettingsCell

    override fun getTitle(): String = getString(R.string.Preferences)
    override fun needHideTitle(): Boolean = true

    override fun createView(context: Context): View {
        headerSettingsCell = HeaderSettingsCell(context)
        fragmentView = super.createView(context)
        if (parentLayout?.isRightLayout == true) actionBar.setBackButtonImage(R.drawable.ic_ab_close)
        return fragmentView
    }

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        items.add(UItem.asCustomShadow(headerSettingsCell, 198).setId(PreferenceItem.HEADER_CELL.id))
        items.add(UItem.asHeader(getString(R.string.Categories)))
        items.add(uButton(PreferenceItem.GENERAL_CATEGORY, getString(R.string.General), R.drawable.msg_media, linkAlias = "general"))
        items.add(uButton(PreferenceItem.APPEARANCE_CATEGORY, getString(R.string.Appearance), R.drawable.msg_theme, linkAlias = "appearance"))
        items.add(uButton(PreferenceItem.CHATS_CATEGORY, getString(R.string.SearchAllChatsShort), R.drawable.msg_discussion, linkAlias = "chats"))
        items.add(uButton(PreferenceItem.PLUGINS_CATEGORY, getString(R.string.Plugins), R.drawable.vibe_plugin, linkAlias = "plugins"))
        items.add(uButton(PreferenceItem.OTHER_CATEGORY, getString(R.string.LocalOther), R.drawable.msg_fave, linkAlias = "other"))
        items.add(UItem.asShadow())
        items.add(UItem.asHeader(getString(R.string.LioraAbout)))
        if (com.vibegram.messenger.VibeChannel.SOURCE_URL.isNotEmpty()) {
            items.add(uButton(PreferenceItem.SOURCE_CODE, getString(R.string.VgLicensesSource), R.drawable.msg_link,
                subtext = com.vibegram.messenger.VibeChannel.SOURCE_URL.removePrefix("https://")))
        }
        items.add(uButton(PreferenceItem.ATTRIBUTION, getString(R.string.LioraAttribution), R.drawable.msg_info, subtext = getString(R.string.LioraAttributionInfo), showDivider = false))
        items.add(UItem.asShadow())
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        if (item.id <= 0 || item.id > PreferenceItem.entries.size) return
        when (PreferenceItem.entries[item.id - 1]) {
            PreferenceItem.HEADER_CELL -> Unit
            PreferenceItem.GENERAL_CATEGORY -> presentFragment(GeneralPreferencesActivity())
            PreferenceItem.APPEARANCE_CATEGORY -> presentFragment(AppearancePreferencesActivity())
            PreferenceItem.CHATS_CATEGORY -> presentFragment(ChatsPreferencesActivity())
            PreferenceItem.PLUGINS_CATEGORY -> presentFragment(PluginsActivity())
            PreferenceItem.OTHER_CATEGORY -> presentFragment(OtherPreferencesActivity())
            PreferenceItem.ATTRIBUTION -> showLicenses()
            PreferenceItem.SOURCE_CODE -> parentActivity?.let { Browser.openUrl(it, com.vibegram.messenger.VibeChannel.SOURCE_URL) }
        }
    }

    /** Legal notices required by the license (ADDITIONAL_TERMS.md, section 1). */
    private fun showLicenses() {
        val activity = parentActivity ?: return
        val builder = AlertDialog.Builder(activity, resourceProvider)
            .setTitle(getString(R.string.LioraAttribution))
            .setMessage(getString(R.string.VgLicensesText))
            .setNeutralButton(getString(R.string.VgLicensesOriginal)) { _, _ ->
                Browser.openUrl(activity, "https://github.com/exteraSquad/exteraGram")
            }
        if (com.vibegram.messenger.VibeChannel.SOURCE_URL.isNotEmpty()) {
            // VibeGram's own source code (GPL)
            builder.setPositiveButton(getString(R.string.VgLicensesSource)) { _, _ ->
                Browser.openUrl(activity, com.vibegram.messenger.VibeChannel.SOURCE_URL)
            }
            builder.setNegativeButton(getString(R.string.Close), null)
        } else {
            builder.setPositiveButton(getString(R.string.Close), null)
        }
        showDialog(builder.create())
    }

    override fun onLongClick(item: UItem, view: View, position: Int, x: Float, y: Float): Boolean {
        if (item.id == PreferenceItem.HEADER_CELL.id) {
            useSystemIconShape = !useSystemIconShape
            view.performHapticFeedback(VibratorUtils.getType(HapticFeedbackConstants.KEYBOARD_TAP), HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING)
            view.invalidate()
            return true
        }
        return super.onLongClick(item, view, position, x, y)
    }

    override fun getListTopPadding(topInset: Int): Int =
        topInset + ActionBar.getCurrentActionBarHeight() - AndroidUtilities.dp(20f)
}
