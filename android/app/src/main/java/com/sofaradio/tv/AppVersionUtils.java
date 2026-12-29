package com.sofaradio.tv;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Version ordering and monotonically increasing Android version-code policy. */
final class AppVersionUtils {
    private static final Pattern VERSION = Pattern.compile(
            "^(\\d+)\\.(\\d+)\\.(\\d+)(?:-preview\\.(\\d+))?$");
    private static final long MAX_ANDROID_VERSION_CODE = 2_100_000_000L;

    private AppVersionUtils() { }

    static boolean isSupported(String value) {
        return value != null && VERSION.matcher(value).matches();
    }

    static int compare(String left, String right) {
        Matcher a = requireVersion(left);
        Matcher b = requireVersion(right);
        for (int i = 1; i <= 3; i++) {
            int comparison = Integer.compare(
                    Integer.parseInt(a.group(i)), Integer.parseInt(b.group(i)));
            if (comparison != 0) return comparison;
        }

        String aPreview = a.group(4);
        String bPreview = b.group(4);
        if (aPreview == null && bPreview == null) return 0;
        if (aPreview == null) return 1;  // stable outranks any preview of the same base version
        if (bPreview == null) return -1;
        return Integer.compare(Integer.parseInt(aPreview), Integer.parseInt(bPreview));
    }

    /**
     * Reserves build numbers 1..9998 for previews and 9999 for the stable release.
     * The next stable version therefore always outranks all previews of that version.
     */
    static int versionCodeForBuild(String baseVersion, int buildNumber) {
        Matcher matcher = requireVersion(baseVersion);
        if (matcher.group(4) != null) {
            throw new IllegalArgumentException("Base version must not contain a preview suffix");
        }
        if (buildNumber < 1 || buildNumber > 9999) {
            throw new IllegalArgumentException("Build number must be between 1 and 9999");
        }

        long major = Long.parseLong(matcher.group(1));
        long minor = Long.parseLong(matcher.group(2));
        long patch = Long.parseLong(matcher.group(3));
        if (major > 2 || minor > 999 || patch > 99) {
            throw new IllegalArgumentException("Version components exceed the reserved versionCode ranges");
        }
        long result = major * 1_000_000_000L
                + minor * 1_000_000L
                + patch * 10_000L
                + buildNumber;
        if (result <= 0 || result > MAX_ANDROID_VERSION_CODE) {
            throw new IllegalArgumentException("Version is outside Android's supported versionCode range");
        }
        return (int) result;
    }

    private static Matcher requireVersion(String value) {
        if (value == null) throw new IllegalArgumentException("Version is required");
        Matcher matcher = VERSION.matcher(value);
        if (!matcher.matches()) {
            throw new IllegalArgumentException("Unsupported Sofa Radio version: " + value);
        }
        return matcher;
    }
}
