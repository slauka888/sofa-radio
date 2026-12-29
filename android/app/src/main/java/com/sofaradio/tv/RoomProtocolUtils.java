package com.sofaradio.tv;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Pure-Java helpers for the local room protocol. Kept free of Android APIs so
 * their validation behavior can be covered by ordinary JVM unit tests.
 */
final class RoomProtocolUtils {
    static final long MAX_UPLOAD_BYTES = 100L * 1024L * 1024L;

    private RoomProtocolUtils() { }

    static boolean isValidUploadSize(long size) {
        return size > 0 && size <= MAX_UPLOAD_BYTES;
    }

    static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) return false;
        byte[] left = a.getBytes(StandardCharsets.UTF_8);
        byte[] right = b.getBytes(StandardCharsets.UTF_8);
        if (left.length != right.length) return false;
        int diff = 0;
        for (int i = 0; i < left.length; i++) diff |= left[i] ^ right[i];
        return diff == 0;
    }

    static String sanitizeFileName(String name) {
        String base = name == null ? "" : name.replace('\\', '/');
        base = base.substring(base.lastIndexOf('/') + 1);
        return base.replaceAll("[^A-Za-z0-9А-Яа-яЁё._ -]", "_").trim();
    }

    static boolean isAudioExtension(String name) {
        if (name == null || name.trim().isEmpty()) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".mp3") || lower.endsWith(".m4a") || lower.endsWith(".aac")
                || lower.endsWith(".wav") || lower.endsWith(".ogg") || lower.endsWith(".flac")
                || lower.endsWith(".opus") || lower.endsWith(".wma");
    }

    static String normalizeClientName(String value) {
        String name = value == null ? "" : value.replaceAll("[\\p{Cntrl}]", " ")
                .replaceAll("\\s+", " ").trim();
        if (name.isEmpty()) return "Устройство";
        if (name.length() > 42) name = name.substring(0, 42).trim();
        return name.isEmpty() ? "Устройство" : name;
    }

    static boolean isLocalLanTransport(boolean wifi, boolean ethernet) {
        return wifi || ethernet;
    }

    static boolean isTransportAction(String action) {
        return "play".equals(action) || "pause".equals(action) || "toggle".equals(action)
                || "next".equals(action) || "previous".equals(action);
    }

    static boolean isValidQueueIndex(int index) {
        return index >= 0;
    }
}
