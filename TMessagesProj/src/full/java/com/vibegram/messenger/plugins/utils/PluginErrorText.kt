/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.messenger.plugins.utils

import org.telegram.messenger.LocaleController
import org.telegram.messenger.R

/**
 * Turns the full error of a plugin (a Java stack trace wrapping a Python traceback, often dozens of lines) into one
 * or two plain sentences: what went wrong and, when it is clear, what to do. The full text stays available for copying.
 */
object PluginErrorText {

    // a Python exception line: "ModuleNotFoundError: No module named 'x'"; class names without dots are Python's
    private val PYTHON_ERROR = Regex("""(?<![\w.])([A-Z]\w*(?:Error|Exception|Exit)): ([^\n]+)""")
    private val JAVA_PREFIX = Regex("""^(?:[a-z]\w*\.)+\w*(?:Exception|Error)(?::\s*)?""")
    private val NO_MODULE = Regex("""No module named '([^']+)'""")
    private val CANNOT_IMPORT = Regex("""cannot import name '([^']+)' from '([^']+)'""")
    private val WRAPPERS = setOf("Exception", "RuntimeException", "PyException", "IllegalStateException")

    @JvmStatic
    fun summarize(full: String?): String {
        val text = full?.trim().orEmpty()
        if (text.isEmpty()) {
            return LocaleController.getString(R.string.VgPluginErrorUnknown)
        }

        val python = PYTHON_ERROR.findAll(text)
            .map { it.groupValues[1] to it.groupValues[2].trim() }
            .firstOrNull { it.first !in WRAPPERS }

        if (python != null) {
            val (type, message) = python
            NO_MODULE.find(message)?.let { m ->
                val module = m.groupValues[1]
                return if (module.startsWith("com.") || module.startsWith("org.") || module.startsWith("android")) {
                    LocaleController.formatString(R.string.VgPluginErrorJavaClass, module)
                } else {
                    LocaleController.formatString(R.string.VgPluginErrorModule, module.substringBefore('.'))
                }
            }
            CANNOT_IMPORT.find(message)?.let { m ->
                return LocaleController.formatString(R.string.VgPluginErrorName, m.groupValues[1], m.groupValues[2])
            }
            if (type == "SyntaxError" || type == "IndentationError" || type == "TabError") {
                return LocaleController.formatString(R.string.VgPluginErrorSyntax, message)
            }
            return LocaleController.formatString(R.string.VgPluginErrorGeneric, "$type: $message")
        }

        // an error found before any Python ran: metadata, versions, files
        val first = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
        val cleaned = first.replace(JAVA_PREFIX, "").trim().ifEmpty { first }
        return cleaned.take(400)
    }

    /** The short text, then a line saying that a tap copies the full one. */
    @JvmStatic
    fun forDisplay(full: String?): String =
        summarize(full) + "\n\n" + LocaleController.getString(R.string.VgPluginErrorCopyHint)
}
