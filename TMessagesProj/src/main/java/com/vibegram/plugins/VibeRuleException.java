/*
 * This file is part of VibeGram.
 * Licensed under the GNU GPL v. 3 or later.
 */

package com.vibegram.plugins;

/** A rule file or an operation on installed rules was rejected. {@link #reason} is shown to the user. */
public final class VibeRuleException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    public enum Reason {
        TOO_LARGE,
        BAD_LINE,
        UNSUPPORTED_VERSION,
        DUPLICATE_FIELD,
        UNKNOWN_FIELD,
        BAD_ID,
        BAD_NAME,
        BAD_DETAILS,
        NO_RULES,
        TOO_MANY_RULES,
        BAD_MATCH,
        BAD_REPLACE,
        BAD_MODE,
        BAD_SCOPE,
        DUPLICATE_MATCH,
        LIMIT_REACHED,
        SHORTCUT_TAKEN,
        STALE,
    }

    public final Reason reason;
    /** 1-based line of the file, or 0. */
    public final int line;
    /** Extra detail, e.g. the shortcut that is already taken. */
    public final String detail;

    public VibeRuleException(Reason reason) {
        this(reason, 0, null);
    }

    public VibeRuleException(Reason reason, int line, String detail) {
        super(reason + (line > 0 ? " at line " + line : "") + (detail != null ? ": " + detail : ""));
        this.reason = reason;
        this.line = line;
        this.detail = detail;
    }
}
