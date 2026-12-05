/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.plugins

import android.app.Activity
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.LocaleController
import org.telegram.messenger.LocaleController.formatString
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Cells.CheckBoxCell
import org.telegram.ui.Cells.TextCheckCell
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.EditTextBoldCursor
import org.telegram.ui.Components.ItemOptions
import org.telegram.ui.Components.LayoutHelper
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import com.vibegram.messenger.preferences.BasePreferencesActivity

/** Quick phrases: text shortcuts from .vgplugin files or created in the app. */
open class LocalRulesActivity : BasePreferencesActivity() {

    private companion object {
        const val ID_CREATE = -100
        const val ID_IMPORT = -101
        const val ID_FIRST_ENTRY = 1
        const val REQUEST_FILE = 715
    }

    override fun getTitle(): String = getString(R.string.VgRulesTitle)

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        items.add(uButton(ID_CREATE, getString(R.string.VgRulesCreate), icon = R.drawable.msg_add, accent = true, searchable = false))
        items.add(uButton(ID_IMPORT, getString(R.string.VgRulesImport), icon = R.drawable.msg_openin, searchable = false))
        items.add(UItem.asShadow(getString(R.string.VgRulesInfo)))

        val rows = VibePlugins.entries()
        if (rows.isEmpty()) {
            items.add(UItem.asShadow(getString(R.string.VgRulesEmpty)))
            return
        }
        items.add(UItem.asHeader(getString(R.string.VgRulesInstalled)))
        rows.forEachIndexed { index, entry ->
            items.add(UItem.asCheck(ID_FIRST_ENTRY + index, entry.pack.name, VibeRulesUi.summary(entry), true).setChecked(entry.enabled).apply {
                `object` = entry
            })
        }
        items.add(UItem.asShadow(getString(R.string.VgRulesPlaceholders)))
    }

    private fun refresh() {
        if (fragmentView != null) listView.adapter?.update(true)
    }

    private fun showError(error: Throwable) {
        BulletinFactory.of(this).createErrorBulletin(VibeRulesUi.errorText(error)).show()
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        when (item.id) {
            ID_CREATE -> showEditor(null)
            ID_IMPORT -> pickFile()
            else -> {
                val entry = item.`object` as? VibePlugins.Entry ?: return
                try {
                    VibePlugins.setEnabled(entry, !entry.enabled)
                    (view as? TextCheckCell)?.isChecked = !entry.enabled
                } catch (e: VibeRuleException) {
                    AndroidUtilities.shakeViewSpring(view, -3f)
                    showError(e)
                }
                refresh()
            }
        }
    }

    override fun onLongClick(item: UItem, view: View, position: Int, x: Float, y: Float): Boolean {
        val entry = item.`object` as? VibePlugins.Entry ?: return false
        ItemOptions.makeOptions(this, view).apply {
            add(R.drawable.msg_info, getString(R.string.VgRulesDetails)) { showDetails(entry) }
            addIf(entry.pack.rules.size == 1, R.drawable.msg_edit, getString(R.string.Edit)) { showEditor(entry) }
            add(R.drawable.msg_share, getString(R.string.ShareFile)) { VibeRulesUi.share(this@LocalRulesActivity, entry) }
            add(R.drawable.msg_delete, getString(R.string.Delete), true) { confirmDelete(entry) }
            setScrimViewBackground(listView.getClipBackground(view))
            setGravity(if (LocaleController.isRTL) Gravity.LEFT else Gravity.RIGHT)
            setDismissOnMoveOutside(true)
            show()
        }
        return true
    }

    // region dialogs

    private fun showDetails(entry: VibePlugins.Entry) {
        val activity = parentActivity ?: return
        val dialog = AlertDialog.Builder(activity, resourceProvider)
            .setTitle(entry.pack.name)
            .setMessage(VibeRulesUi.describe(entry.pack))
            .setPositiveButton(getString(R.string.Close), null)
            .setNeutralButton(getString(R.string.ShareFile)) { _, _ -> VibeRulesUi.share(this, entry) }
            .create()
        showDialog(dialog)
    }

    private fun confirmDelete(entry: VibePlugins.Entry) {
        val activity = parentActivity ?: return
        val dialog = AlertDialog.Builder(activity, resourceProvider)
            .setTitle(getString(R.string.Delete))
            .setMessage(formatString(R.string.VgRulesDeleteConfirm, entry.pack.name))
            .setPositiveButton(getString(R.string.Delete)) { _, _ ->
                try {
                    VibePlugins.remove(entry)
                    BulletinFactory.of(this).createSimpleBulletin(R.raw.ic_delete, getString(R.string.VgRulesDeleted)).show()
                } catch (e: VibeRuleException) {
                    showError(e)
                }
                refresh()
            }
            .setNegativeButton(getString(R.string.Cancel), null)
            .create()
        showDialog(dialog)
        (dialog.getButton(DialogInterface.BUTTON_POSITIVE) as? TextView)?.setTextColor(Theme.getColor(Theme.key_text_RedBold, resourceProvider))
    }

    private fun createField(context: Context, hint: String, value: String?, multiline: Boolean): EditTextBoldCursor =
        EditTextBoldCursor(context).apply {
            lineYFix = true
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18f)
            setTextColor(Theme.getColor(Theme.key_dialogTextBlack, resourceProvider))
            setHintColor(Theme.getColor(Theme.key_groupcreate_hintText, resourceProvider))
            setHintText(hint)
            setText(value ?: "")
            isFocusable = true
            background = null
            if (multiline) {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                isSingleLine = false
                maxLines = 6
            } else {
                inputType = InputType.TYPE_CLASS_TEXT
                isSingleLine = true
            }
            setLineColors(
                Theme.getColor(Theme.key_windowBackgroundWhiteInputField, resourceProvider),
                Theme.getColor(Theme.key_windowBackgroundWhiteInputFieldActivated, resourceProvider),
                Theme.getColor(Theme.key_text_RedRegular, resourceProvider)
            )
            setCursorColor(Theme.getColor(Theme.key_windowBackgroundWhiteInputFieldActivated, resourceProvider))
            setPadding(0, AndroidUtilities.dp(6f), 0, AndroidUtilities.dp(6f))
        }

    private fun createOption(context: Context, text: String, checked: Boolean): CheckBoxCell =
        CheckBoxCell(context, 1, resourceProvider).apply {
            background = Theme.getSelectorDrawable(false, resourceProvider)
            setMultiline(true)
            setText(text, "", checked, false)
            setOnClickListener { setChecked(!isChecked, true) }
        }

    /** Creates a one-phrase set, or edits [entry] (sets with one phrase only). */
    private fun showEditor(entry: VibePlugins.Entry?) {
        val activity = parentActivity ?: return
        val rule = entry?.pack?.rules?.firstOrNull()

        val name = createField(activity, getString(R.string.VgRulesName), entry?.pack?.name, false)
        val shortcut = createField(activity, getString(R.string.VgRulesShortcut), rule?.match, false)
        val text = createField(activity, getString(R.string.VgRulesReplacement), rule?.replace?.let { VibeTemplates.decodeLineBreaks(it) }, true)
        val prefix = createOption(activity, getString(R.string.VgRulesPrefixMode), rule?.mode == VibeRule.Mode.PREFIX)
        val inMessages = createOption(activity, getString(R.string.VgRulesInMessages), rule == null || rule.appliesTo(VibeRule.SCOPE_MESSAGE))
        val onCopy = createOption(activity, getString(R.string.VgRulesOnCopy), rule == null || rule.appliesTo(VibeRule.SCOPE_CLIPBOARD))

        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(name, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 24f, 0f, 24f, 8f))
            addView(shortcut, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 24f, 0f, 24f, 8f))
            addView(text, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 24f, 0f, 24f, 8f))
            addView(prefix, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))
            addView(inMessages, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT))
            addView(onCopy, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 0f, 0f, 4f))
        }

        val builder = AlertDialog.Builder(activity, resourceProvider).apply {
            setTitle(getString(if (entry == null) R.string.VgRulesCreate else R.string.Edit))
            makeCustomMaxHeight()
            setView(container)
            setPositiveButton(getString(R.string.Save)) { dialog, _ ->
                val scope = (if (inMessages.isChecked) VibeRule.SCOPE_MESSAGE else 0) or
                        (if (onCopy.isChecked) VibeRule.SCOPE_CLIPBOARD else 0)
                val replacement = text.text?.toString()?.replace("\r\n", "\n")?.trimEnd() ?: ""
                val pack = try {
                    VibeRulePack(
                        entry?.pack?.id ?: VibeRulePack.newLocalId(System.currentTimeMillis()),
                        name.text?.toString()?.trim().orEmpty(),
                        entry?.pack?.description, entry?.pack?.author, entry?.pack?.version,
                        listOf(VibeRule(
                            shortcut.text?.toString()?.trim().orEmpty(),
                            replacement,
                            if (prefix.isChecked) VibeRule.Mode.PREFIX else VibeRule.Mode.EXACT,
                            scope
                        ))
                    )
                } catch (e: VibeRuleException) {
                    when (e.reason) {
                        VibeRuleException.Reason.BAD_NAME -> AndroidUtilities.shakeView(name)
                        VibeRuleException.Reason.BAD_MATCH -> AndroidUtilities.shakeView(shortcut)
                        VibeRuleException.Reason.BAD_REPLACE -> AndroidUtilities.shakeView(text)
                        VibeRuleException.Reason.BAD_SCOPE -> {
                            AndroidUtilities.shakeView(inMessages)
                            AndroidUtilities.shakeView(onCopy)
                        }
                        else -> showError(e)
                    }
                    return@setPositiveButton
                }
                try {
                    val saved = VibePlugins.install(pack.toManifest(), entry, true)
                    // A phrase made here is meant to work right away; a clash is reported but the phrase is kept.
                    if (saved != null && !saved.enabled && (entry == null || entry.enabled)) {
                        try {
                            VibePlugins.setEnabled(saved, true)
                        } catch (e: VibeRuleException) {
                            showError(e)
                        }
                    }
                    BulletinFactory.of(this@LocalRulesActivity).createSimpleBulletin(R.raw.done, getString(R.string.VgRulesSaved)).show()
                } catch (e: VibeRuleException) {
                    showError(e)
                }
                refresh()
                dialog.dismiss()
            }
            setNegativeButton(getString(R.string.Cancel)) { dialog, _ -> dialog.dismiss() }
        }

        val dialog = builder.create().apply {
            setOnDismissListener { AndroidUtilities.hideKeyboard(name) }
            setOnShowListener {
                val first = if (entry == null) name else text
                first.requestFocus()
                first.setSelection(first.length())
                AndroidUtilities.showKeyboard(first)
            }
            setDismissDialogByButtons(false)
        }
        showDialog(dialog)
    }

    // endregion

    // region files

    private fun pickFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
        try {
            startActivityForResult(intent, REQUEST_FILE)
        } catch (e: Exception) {
            showError(e)
        }
    }

    override fun onActivityResultFragment(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResultFragment(requestCode, resultCode, data)
        if (requestCode != REQUEST_FILE || resultCode != Activity.RESULT_OK) return
        val uri = data?.data ?: return
        VibeRulesUi.openUri(this, uri) { refresh() }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    // endregion
}
