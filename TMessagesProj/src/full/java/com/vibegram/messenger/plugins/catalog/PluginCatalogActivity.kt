/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.plugins.catalog

import android.content.Context
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.vibegram.messenger.plugins.PluginsController
import com.vibegram.messenger.plugins.updates.TelegramUpdateSource
import com.vibegram.messenger.utils.network.RemoteUtils
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.FileLog
import org.telegram.messenger.LocaleController
import org.telegram.messenger.MessageObject
import org.telegram.messenger.R
import org.telegram.messenger.Utilities
import org.telegram.tgnet.TLRPC
import org.telegram.ui.ActionBar.ActionBar
import org.telegram.ui.ActionBar.AlertDialog
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.LayoutHelper
import org.telegram.ui.Components.RecyclerListView
import java.io.File

/**
 * Plugins published in the VibeGram channel. Only posts of that channel are listed, so every plugin here comes from
 * the channel owner. Before installing, the code is checked for things a plugin should explain: network access,
 * running programs, reading app files, the account session.
 */
class PluginCatalogActivity : BaseFragment() {

    private class Item(val message: TLRPC.Message, val document: TLRPC.Document, val name: String, val description: String)

    private val items = ArrayList<Item>()
    private var listView: RecyclerListView? = null
    private var statusView: TextView? = null
    private val download = TelegramUpdateSource.Download()

    override fun createView(context: Context): View {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back)
        actionBar.setTitle(LocaleController.getString(R.string.VgPluginCatalog))
        actionBar.setActionBarMenuOnItemClick(object : ActionBar.ActionBarMenuOnItemClick() {
            override fun onItemClick(id: Int) {
                if (id == -1) finishFragment()
            }
        })

        val frame = FrameLayout(context)
        com.vibegram.messenger.ui.VibeGlass.applyBackground(frame, Theme.key_windowBackgroundGray)
        val list = RecyclerListView(context)
        list.layoutManager = LinearLayoutManager(context, LinearLayoutManager.VERTICAL, false)
        list.adapter = Adapter()
        list.setOnItemClickListener { _, position -> onItemClick(position) }
        frame.addView(list, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT.toFloat()))
        listView = list

        val status = TextView(context)
        status.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15f)
        status.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText))
        status.gravity = Gravity.CENTER
        status.setPadding(AndroidUtilities.dp(32f), 0, AndroidUtilities.dp(32f), 0)
        status.text = LocaleController.getString(R.string.Loading)
        frame.addView(status, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT.toFloat()))
        statusView = status

        load()
        fragmentView = frame
        return frame
    }

    private fun load() {
        RemoteUtils.searchMessages(currentAccount, 100, "", TLRPC.TL_inputMessagesFilterDocument(), Utilities.Callback2 { res, error ->
            AndroidUtilities.runOnUIThread {
                if (fragmentView == null) return@runOnUIThread
                items.clear()
                if (res != null) {
                    for (message in res.messages) {
                        val media = message.media as? TLRPC.TL_messageMediaDocument ?: continue
                        val document = media.document ?: continue
                        val name = fileName(document) ?: continue
                        if (!name.endsWith(".plugin", true) && !name.endsWith(".py", true)) continue
                        items.add(Item(message, document, name.substringBeforeLast('.'), message.message ?: ""))
                    }
                }
                listView?.adapter?.notifyDataSetChanged()
                statusView?.text = LocaleController.getString(
                    if (error != null) R.string.VgPluginCatalogUnavailable else R.string.VgPluginCatalogEmpty
                )
                statusView?.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
            }
        }, 15000)
    }

    private fun fileName(document: TLRPC.Document): String? {
        for (attribute in document.attributes) {
            if (attribute is TLRPC.TL_documentAttributeFilename) return attribute.file_name
        }
        return null
    }

    private fun onItemClick(position: Int) {
        val item = items.getOrNull(position) ?: return
        val progress = AlertDialog(parentActivity, AlertDialog.ALERT_TYPE_SPINNER)
        progress.setCanCancel(false)
        progress.show()
        download.start(currentAccount, item.message, item.document) { file ->
            progress.dismiss()
            if (file == null || fragmentView == null) {
                BulletinFactory.of(this).createErrorBulletin(LocaleController.getString(R.string.VgPluginCatalogDownloadFailed)).show()
                return@start
            }
            showCheck(item, file)
        }
    }

    /** What the code may do, in plain words; then the usual install sheet. */
    private fun showCheck(item: Item, file: File) {
        val findings = try {
            PluginCodeCheck.scan(file.readText())
        } catch (e: Exception) {
            FileLog.e(e)
            emptyList()
        }
        val text = if (findings.isEmpty()) {
            LocaleController.getString(R.string.VgPluginCheckClean)
        } else {
            LocaleController.getString(R.string.VgPluginCheckFound) + "\n\n" + findings.joinToString("\n") { "• $it" }
        }
        val builder = AlertDialog.Builder(parentActivity, resourceProvider)
        builder.setTitle(item.name)
        builder.setMessage(text)
        builder.setPositiveButton(LocaleController.getString(R.string.VgPluginCheckContinue)) { _, _ ->
            val messageObject = MessageObject(currentAccount, item.message, false, false)
            PluginsController.getInstance().showInstallDialog(this, messageObject, file.absolutePath)
        }
        builder.setNegativeButton(LocaleController.getString(R.string.Cancel), null)
        showDialog(builder.create())
    }

    private inner class Adapter : RecyclerListView.SelectionAdapter() {
        override fun isEnabled(holder: RecyclerView.ViewHolder): Boolean = true

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val context = parent.context
            val row = LinearLayout(context)
            row.orientation = LinearLayout.VERTICAL
            row.setPadding(AndroidUtilities.dp(18f), AndroidUtilities.dp(12f), AndroidUtilities.dp(18f), AndroidUtilities.dp(12f))
            row.background = Theme.getSelectorDrawable(false)
            val title = TextView(context)
            title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16f)
            title.typeface = AndroidUtilities.bold()
            title.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText))
            val text = TextView(context)
            text.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f)
            text.maxLines = 3
            text.ellipsize = TextUtils.TruncateAt.END
            text.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText))
            row.addView(title)
            row.addView(text, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0f, 3f, 0f, 0f))
            row.layoutParams = RecyclerView.LayoutParams(RecyclerView.LayoutParams.MATCH_PARENT, RecyclerView.LayoutParams.WRAP_CONTENT)
            return RecyclerListView.Holder(row)
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val item = items[position]
            val row = holder.itemView as LinearLayout
            (row.getChildAt(0) as TextView).text = item.name
            (row.getChildAt(1) as TextView).text = item.description.ifEmpty { LocaleController.getString(R.string.VgPluginCatalogNoDescription) }
        }

        override fun getItemCount(): Int = items.size
    }
}

/** A quick look at plugin source for abilities worth knowing about before installing. Not a guarantee. */
object PluginCodeCheck {
    private val rules = listOf(
        Regex("""\b(requests|urllib|http\.client|socket|aiohttp|httpx)\b""") to R.string.VgPluginRiskNetwork,
        Regex("""\b(subprocess|os\.system|os\.popen|Runtime\.getRuntime)\b""") to R.string.VgPluginRiskExec,
        Regex("""\b(exec|eval|compile|__import__|marshal\.loads|base64\.b64decode)\s*\(""") to R.string.VgPluginRiskHidden,
        Regex("""(tgnet\.dat|auth_key|getAuthKey|ConnectionsManager\.native|userconfing|shared_prefs)""", RegexOption.IGNORE_CASE) to R.string.VgPluginRiskSession,
        Regex("""\b(os\.remove|shutil\.rmtree|os\.unlink)\b""") to R.string.VgPluginRiskDelete,
        Regex("""\b(sendMessage|SendMessagesHelper|send_message)\b""") to R.string.VgPluginRiskSend,
    )

    fun scan(source: String): List<String> {
        val found = ArrayList<String>()
        for ((regex, text) in rules) {
            if (regex.containsMatchIn(source)) found.add(LocaleController.getString(text))
        }
        return found
    }
}
