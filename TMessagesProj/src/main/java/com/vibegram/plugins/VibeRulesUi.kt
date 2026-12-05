/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.plugins

import android.content.ContentResolver
import android.net.Uri
import androidx.collection.LongSparseArray
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.FileLoader
import org.telegram.messenger.FileLog
import org.telegram.messenger.LocaleController
import org.telegram.messenger.LocaleController.formatString
import org.telegram.messenger.LocaleController.getString
import org.telegram.messenger.R
import org.telegram.messenger.Utilities
import org.telegram.tgnet.TLRPC
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.ShareAlert
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** Dialogs and texts for quick phrases, shared by the list screen and by files opened from chats. */
object VibeRulesUi {

    const val FILE_EXTENSION = ".vgplugin"
    private const val MAX_FILE_BYTES = VibeRulePack.MAX_FILE_CHARS * 2

    @JvmStatic
    fun isRuleFile(name: String?): Boolean = name != null && name.lowercase().endsWith(FILE_EXTENSION)

    // region texts

    @JvmStatic
    fun errorText(error: Throwable): String {
        val e = error as? VibeRuleException ?: return getString(R.string.VgRulesErrorRead)
        return when (e.reason) {
            VibeRuleException.Reason.TOO_LARGE -> getString(R.string.VgRulesErrorTooLarge)
            VibeRuleException.Reason.BAD_LINE -> formatString(R.string.VgRulesErrorFormat, e.line)
            VibeRuleException.Reason.UNSUPPORTED_VERSION -> getString(R.string.VgRulesErrorVersion)
            VibeRuleException.Reason.DUPLICATE_FIELD,
            VibeRuleException.Reason.UNKNOWN_FIELD -> formatString(R.string.VgRulesErrorField, e.detail ?: "")
            VibeRuleException.Reason.BAD_ID -> getString(R.string.VgRulesErrorId)
            VibeRuleException.Reason.BAD_NAME -> getString(R.string.VgRulesErrorName)
            VibeRuleException.Reason.BAD_DETAILS -> getString(R.string.VgRulesErrorDetails)
            VibeRuleException.Reason.NO_RULES,
            VibeRuleException.Reason.TOO_MANY_RULES -> getString(R.string.VgRulesErrorRules)
            VibeRuleException.Reason.BAD_MATCH -> getString(R.string.VgRulesErrorMatch)
            VibeRuleException.Reason.BAD_REPLACE -> getString(R.string.VgRulesErrorReplace)
            VibeRuleException.Reason.BAD_MODE,
            VibeRuleException.Reason.BAD_SCOPE -> getString(R.string.VgRulesErrorOption)
            VibeRuleException.Reason.DUPLICATE_MATCH -> formatString(R.string.VgRulesErrorDuplicate, e.detail ?: "")
            VibeRuleException.Reason.LIMIT_REACHED -> getString(R.string.VgRulesErrorLimit)
            VibeRuleException.Reason.SHORTCUT_TAKEN -> formatString(R.string.VgRulesErrorTaken, e.detail ?: "")
            VibeRuleException.Reason.STALE -> getString(R.string.VgRulesErrorStale)
            else -> getString(R.string.VgRulesErrorRead)
        }
    }

    fun scopeText(scope: Int): String = when (scope) {
        VibeRule.SCOPE_MESSAGE -> getString(R.string.VgRulesScopeMessage)
        VibeRule.SCOPE_CLIPBOARD -> getString(R.string.VgRulesScopeClipboard)
        else -> getString(R.string.VgRulesScopeAll)
    }

    /** "2 phrases · /hi, /s · used 5 times" */
    fun summary(entry: VibePlugins.Entry): String = buildString {
        append(LocaleController.formatPluralString("VgRulesCount", entry.pack.rules.size))
        append(" · ")
        append(entry.pack.rules.take(3).joinToString(", ") { it.match })
        if (entry.pack.rules.size > 3) append(", …")
        if (entry.uses > 0) {
            append(" · ")
            append(LocaleController.formatPluralString("VgRulesUses", entry.uses))
        }
    }

    /** Readable description of a pack for the preview and details dialogs. */
    fun describe(pack: VibeRulePack): String = buildString {
        pack.author?.let { append(formatString(R.string.VgRulesBy, it)) }
        pack.version?.let { if (isNotEmpty()) append(" · "); append(it) }
        pack.description?.let {
            if (isNotEmpty()) append("\n\n")
            append(it)
        }
        pack.rules.forEachIndexed { index, rule ->
            if (index >= 12) {
                append("\n…")
                return@buildString
            }
            if (isNotEmpty()) append("\n\n")
            append(rule.match)
            if (rule.mode == VibeRule.Mode.PREFIX) append(" …")
            append(" → ")
            append(preview(VibeTemplates.decodeLineBreaks(rule.replace)))
            append("\n")
            append(scopeText(rule.scope))
        }
    }

    private fun preview(text: String): String {
        val single = text.replace('\n', ' ')
        return if (single.length > 80) single.substring(0, 79) + "…" else single
    }

    // endregion

    // region files

    /** Reads a rule file strictly as UTF-8 and parses it. Runs on a background thread. */
    @Throws(Exception::class)
    fun read(input: InputStream): Pair<String, VibeRulePack> {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        input.use {
            while (true) {
                val count = it.read(buffer)
                if (count < 0) break
                if (out.size() + count > MAX_FILE_BYTES) throw VibeRuleException(VibeRuleException.Reason.TOO_LARGE)
                out.write(buffer, 0, count)
            }
        }
        val text = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(out.toByteArray()))
            .toString()
        return text to VibeRulePack.parse(text)
    }

    /** Opens a .vgplugin file (from a chat or another app): reads it off the UI thread and shows the install preview. */
    @JvmStatic
    fun openFile(fragment: BaseFragment, file: File) {
        load(fragment, { file.inputStream() }, null)
    }

    fun openUri(fragment: BaseFragment, uri: Uri, onInstalled: (() -> Unit)?) {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return
        load(fragment, {
            requireNotNull(ApplicationLoader.applicationContext.contentResolver.openInputStream(uri))
        }, onInstalled)
    }

    private fun load(fragment: BaseFragment, open: () -> InputStream, onInstalled: (() -> Unit)?) {
        Utilities.globalQueue.postRunnable {
            val result = runCatching { read(open()) }
            AndroidUtilities.runOnUIThread {
                if (fragment.parentActivity == null || fragment.fragmentView == null) return@runOnUIThread
                result.onFailure {
                    if (it !is VibeRuleException) FileLog.e(it)
                    BulletinFactory.of(fragment).createErrorBulletin(errorText(it)).show()
                }.onSuccess { (text, pack) ->
                    showInstallPreview(fragment, text, pack, onInstalled)
                }
            }
        }
    }

    private fun showInstallPreview(fragment: BaseFragment, text: String, pack: VibeRulePack, onInstalled: (() -> Unit)?) {
        val activity = fragment.parentActivity ?: return
        val previous = VibePlugins.find(pack.id)
        val message = buildString {
            append(describe(pack))
            if (previous != null) append("\n\n").append(formatString(R.string.VgRulesInstallReplaces, previous.pack.name))
            append("\n\n").append(getString(R.string.VgRulesInstallNote))
        }
        val dialog = AlertDialog.Builder(activity, fragment.resourceProvider)
            .setTitle(pack.name)
            .setMessage(message)
            .setPositiveButton(getString(if (previous == null) R.string.VgRulesInstall else R.string.VgRulesUpdate)) { _, _ ->
                try {
                    VibePlugins.install(text, previous)
                    if (onInstalled != null) {
                        onInstalled()
                    } else {
                        BulletinFactory.of(fragment).createSimpleBulletin(
                            R.raw.done, pack.name, getString(R.string.VgRulesTitle)
                        ) { fragment.presentFragment(LocalRulesActivity()) }.show()
                    }
                } catch (e: VibeRuleException) {
                    BulletinFactory.of(fragment).createErrorBulletin(errorText(e)).show()
                }
            }
            .setNegativeButton(getString(R.string.Cancel), null)
            .create()
        fragment.showDialog(dialog)
    }

    /** Sends the pack as a .vgplugin file through Telegram's share sheet. */
    fun share(fragment: BaseFragment, entry: VibePlugins.Entry) {
        val activity = fragment.parentActivity ?: return
        val file = File(FileLoader.getDirectory(FileLoader.MEDIA_DIR_CACHE), entry.pack.id + FILE_EXTENSION)
        try {
            file.writeText(entry.pack.toManifest(), Charsets.UTF_8)
        } catch (e: Exception) {
            FileLog.e(e)
            BulletinFactory.of(fragment).createErrorBulletin(getString(R.string.ErrorOccurred)).show()
            return
        }
        fragment.showDialog(object : ShareAlert(activity, null, null, file.absolutePath, null, null, false, null, null, false, false, false, null, fragment.resourceProvider) {
            override fun onSend(dids: LongSparseArray<TLRPC.Dialog>?, count: Int, topic: TLRPC.TL_forumTopic?, showToast: Boolean) {
                if (showToast) {
                    AndroidUtilities.runOnUIThread({
                        BulletinFactory.of(fragment).createSimpleBulletin(R.raw.forward, getString(R.string.VgRulesShared)).show()
                    }, 250)
                }
            }
        })
    }

    // endregion
}
