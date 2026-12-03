package com.pmcl.core.launch;

import com.pmcl.core.version.MinecraftVersionIds;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 1.20 及以后的 --quickPlay。一次启动只带一种去向。
 */
public final class QuickPlay {

    private static final Pattern RELEASE = Pattern.compile("(?<!\\d)(\\d+)\\.(\\d+)(?:\\.(\\d+))?");
    private static final Pattern SNAPSHOT = Pattern.compile("(\\d{2})w(\\d{2})[a-z]");

    public final String singleplayer;
    public final String multiplayer;
    public final String realms;

    private QuickPlay(String singleplayer, String multiplayer, String realms) {
        this.singleplayer = blank(singleplayer);
        this.multiplayer = blank(multiplayer);
        this.realms = blank(realms);
    }

    public static QuickPlay world(String folderName) {
        String name = folderName == null ? "" : folderName.strip();
        if (name.isEmpty() || name.indexOf('\n') >= 0 || name.indexOf('\r') >= 0 || name.length() > 128) {
            throw new IllegalArgumentException("存档名不能用于 Quick Play");
        }
        return new QuickPlay(name, null, null);
    }

    public static QuickPlay server(String hostPort) {
        return new QuickPlay(null, hostPort, null);
    }

    public static QuickPlay realm(String realmId) {
        return new QuickPlay(null, null, realmId);
    }

    /** 1.20、26.1 这种新年号，以及 23w14a 之后的快照。 */
    public static boolean supports(String versionId) {
        int[] release = bestRelease(MinecraftVersionIds.gameVersion(versionId));
        if (release == null || (release[0] == 0)) release = bestRelease(versionId);
        if (release != null && release[0] != 0) {
            if (release[0] > 1) return true;
            return release[0] == 1 && release[1] >= 20;
        }
        if (versionId == null) return false;
        Matcher snap = SNAPSHOT.matcher(versionId);
        if (!snap.find()) return false;
        int year = Integer.parseInt(snap.group(1));
        int week = Integer.parseInt(snap.group(2));
        return year > 23 || (year == 23 && week >= 14);
    }

    private static int[] bestRelease(String text) {
        if (text == null || text.isBlank()) return null;
        Matcher matcher = RELEASE.matcher(text);
        int[] fallback = null;
        while (matcher.find()) {
            int major = Integer.parseInt(matcher.group(1));
            int minor = Integer.parseInt(matcher.group(2));
            if ((major == 1 && minor >= 2) || major >= 20) return new int[] {major, minor};
            if (fallback == null) fallback = new int[] {major, minor};
        }
        return fallback;
    }

    private static String blank(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
