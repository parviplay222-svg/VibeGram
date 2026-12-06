/*
 * This is the source code of VibeGram for Android.
 */

package com.vibegram.messenger.updater;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What an APK file name in the updates channel says about the build, for example
 * {@code VibeGram-1.1.5-VibeGram-full-arm64-v8a-20261206-1432.apk}:
 * version 1.1.5, flavor "full", ABI arm64-v8a, built 2026-12-06 14:32 UTC.
 * <p>
 * Pure Java on purpose: it holds every rule of "is this file newer than the app I am running", and those rules are
 * unit tested off the device.
 */
public final class ChannelRelease {

    public static final String ABI_UNIVERSAL = "universal";

    /** Longest first, so "x86_64" is not read as "x86". */
    private static final String[] KNOWN_ABIS = {"arm64-v8a", "armeabi-v7a", "x86_64", "x86", ABI_UNIVERSAL};

    private static final Pattern VERSION = Pattern.compile("(?<![\\d.])(\\d{1,3}(?:\\.\\d{1,4}){1,3})(?![\\d.])");
    private static final Pattern STAMP = Pattern.compile("(?<!\\d)(20\\d{6})(?:[-_](\\d{4})(?:\\d{2})?)?(?!\\d)");

    public final String fileName;
    /** e.g. {1, 1, 5}; empty when the name carries no version. */
    public final int[] version;
    /** "full", "lite" or null when the name does not say. */
    public final String flavor;
    /** One of {@link #KNOWN_ABIS} or null when the name does not say. */
    public final String abi;
    public final boolean beta;
    /** yyyyMMddHHmm; a name with only a date gets the time -1 (older than any timed build of that day); 0 = unknown. */
    public final long stamp;

    private ChannelRelease(String fileName, int[] version, String flavor, String abi, boolean beta, long stamp) {
        this.fileName = fileName;
        this.version = version;
        this.flavor = flavor;
        this.abi = abi;
        this.beta = beta;
        this.stamp = stamp;
    }

    /** Null when this is not an APK. */
    public static ChannelRelease parse(String fileName, String mimeType) {
        if (fileName == null) {
            return null;
        }
        String name = fileName.trim();
        String lower = name.toLowerCase(Locale.ROOT);
        boolean apk = lower.endsWith(".apk") || "application/vnd.android.package-archive".equals(mimeType);
        if (!apk || lower.endsWith(".apks") || lower.endsWith(".xapk")) {
            return null;
        }
        String abi = null;
        for (String known : KNOWN_ABIS) {
            if (lower.contains(known)) {
                abi = known;
                break;
            }
        }
        String flavor = null;
        if (containsToken(lower, "full")) {
            flavor = "full";
        } else if (containsToken(lower, "lite")) {
            flavor = "lite";
        }
        boolean beta = containsToken(lower, "beta");
        return new ChannelRelease(name, parseVersion(name), flavor, abi, beta, parseStamp(name));
    }

    /** The build that is running: version name, flavor and the stamp gradle put into the resources. */
    public static ChannelRelease installed(String versionName, String flavor, String abi, String buildStamp) {
        return new ChannelRelease("installed", parseVersion(versionName), flavor, abi, false, parseStamp(buildStamp));
    }

    public static int[] parseVersion(String s) {
        if (s == null) {
            return new int[0];
        }
        Matcher m = VERSION.matcher(s);
        if (!m.find()) {
            return new int[0];
        }
        String[] parts = m.group(1).split("\\.");
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try {
                out[i] = Integer.parseInt(parts[i]);
            } catch (NumberFormatException e) {
                return new int[0];
            }
        }
        return out;
    }

    public static long parseStamp(String s) {
        if (s == null) {
            return 0;
        }
        Matcher m = STAMP.matcher(s);
        long found = 0;
        while (m.find()) { // the last date in the name is the build date
            long date = Long.parseLong(m.group(1));
            int month = (int) (date / 100 % 100), day = (int) (date % 100);
            if (month < 1 || month > 12 || day < 1 || day > 31) {
                continue;
            }
            long time = -1;
            if (m.group(2) != null) {
                int hhmm = Integer.parseInt(m.group(2));
                if (hhmm / 100 < 24 && hhmm % 100 < 60) {
                    time = hhmm;
                }
            }
            found = date * 10000L + time;
        }
        return found;
    }

    /** &lt; 0 when a is older, 0 when equal, &gt; 0 when a is newer. A missing part (length) counts as 0. */
    public static int compareVersions(int[] a, int[] b) {
        int n = Math.max(a.length, b.length);
        for (int i = 0; i < n; i++) {
            int x = i < a.length ? a[i] : 0;
            int y = i < b.length ? b[i] : 0;
            if (x != y) {
                return x < y ? -1 : 1;
            }
        }
        return 0;
    }

    /** Can this file be installed over the running app on a phone with these ABIs? */
    public boolean fits(ChannelRelease installed, String[] supportedAbis) {
        if (beta && !installed.beta) {
            return false;
        }
        if (flavor != null && installed.flavor != null && !flavor.equals(installed.flavor)) {
            return false;
        }
        return abiRank(supportedAbis) >= 0;
    }

    /** 3 = the phone's main ABI, 2 = universal or unknown, 1 = another ABI the phone runs, -1 = will not run. */
    public int abiRank(String[] supportedAbis) {
        if (abi == null || ABI_UNIVERSAL.equals(abi)) {
            return 2;
        }
        if (supportedAbis == null || supportedAbis.length == 0) {
            return 2;
        }
        for (int i = 0; i < supportedAbis.length; i++) {
            if (abi.equalsIgnoreCase(supportedAbis[i])) {
                return i == 0 ? 3 : 1;
            }
        }
        return -1;
    }

    /**
     * Newer than the running build? A higher version always is. With the same version the build stamps decide, and
     * when either stamp is unknown the file is not offered: offering it could ask to "update" to the build that is
     * already installed, again and again.
     */
    public boolean isNewerThan(ChannelRelease installed) {
        int byVersion = version.length == 0 || installed.version.length == 0 ? 0 : compareVersions(version, installed.version);
        if (byVersion != 0) {
            return byVersion > 0;
        }
        if (stamp == 0 || installed.stamp == 0) {
            return false;
        }
        return stamp > installed.stamp;
    }

    /** Orders two files that are both newer: higher version, then later build, then the better ABI. */
    public int compareTo(ChannelRelease other, String[] supportedAbis) {
        int c = compareVersions(version, other.version);
        if (c != 0) {
            return c;
        }
        if (stamp != other.stamp) {
            return stamp < other.stamp ? -1 : 1;
        }
        return Integer.compare(abiRank(supportedAbis), other.abiRank(supportedAbis));
    }

    public String versionName() {
        if (version.length == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < version.length; i++) {
            if (i > 0) {
                sb.append('.');
            }
            sb.append(version[i]);
        }
        return sb.toString();
    }

    private static boolean containsToken(String lower, String token) {
        int from = 0;
        while (true) {
            int i = lower.indexOf(token, from);
            if (i < 0) {
                return false;
            }
            int end = i + token.length();
            boolean startOk = i == 0 || !Character.isLetterOrDigit(lower.charAt(i - 1));
            boolean endOk = end >= lower.length() || !Character.isLetterOrDigit(lower.charAt(end));
            if (startOk && endOk) {
                return true;
            }
            from = i + 1;
        }
    }
}
