package com.sofaradio.tv;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

/** Validates QR room links before the phone WebView opens a TV-hosted page. */
final class RoomLinkUtils {
    private static final int ROOM_PORT = 8787;
    private static final int MIN_TOKEN_LENGTH = 16;

    private RoomLinkUtils() { }

    static boolean isValidLocalRoomUrl(String value) {
        if (value == null || value.length() > 512) return false;
        try {
            URI uri = new URI(value);
            if (!"http".equalsIgnoreCase(uri.getScheme())
                    || uri.getUserInfo() != null
                    || uri.getFragment() != null
                    || uri.getPort() != ROOM_PORT
                    || (uri.getPath() != null && !uri.getPath().isEmpty()
                        && !"/".equals(uri.getPath()))) {
                return false;
            }
            String host = uri.getHost();
            if (!isPrivateIpv4(host)) return false;
            String token = queryParameter(uri.getRawQuery(), "token");
            return token != null && token.length() >= MIN_TOKEN_LENGTH
                    && token.matches("[A-Za-z0-9_-]{16,64}");
        } catch (Exception ignored) {
            return false;
        }
    }

    private static String queryParameter(String query, String wanted) throws Exception {
        if (query == null || query.isEmpty()) return null;
        String found = null;
        for (String pair : query.split("&")) {
            int separator = pair.indexOf('=');
            String key = separator < 0 ? pair : pair.substring(0, separator);
            if (!wanted.equals(URLDecoder.decode(key, StandardCharsets.UTF_8.name()))) continue;
            if (found != null) return null;
            String rawValue = separator < 0 ? "" : pair.substring(separator + 1);
            found = URLDecoder.decode(rawValue, StandardCharsets.UTF_8.name());
        }
        return found;
    }

    private static boolean isPrivateIpv4(String host) {
        if (host == null || !host.matches("\\d{1,3}(\\.\\d{1,3}){3}")) return false;
        String[] parts = host.split("\\.");
        int[] octets = new int[4];
        for (int i = 0; i < parts.length; i++) {
            octets[i] = Integer.parseInt(parts[i]);
            if (octets[i] < 0 || octets[i] > 255) return false;
        }
        return octets[0] == 10
                || (octets[0] == 172 && octets[1] >= 16 && octets[1] <= 31)
                || (octets[0] == 192 && octets[1] == 168);
    }
}
