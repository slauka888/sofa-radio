package com.sofaradio.tv;

import android.content.Context;

import org.json.JSONException;
import org.json.JSONObject;

import fi.iki.elonen.NanoHTTPD;
import fi.iki.elonen.NanoWSD;

import java.io.File;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ConcurrentHashMap;

public final class LocalRoomServer extends NanoWSD {
    public interface Listener {
        JSONObject snapshot();
        void onAction(String action);
        void onUploaded(File file);
        void onClientsChanged();
    }

    private static final long MAX_UPLOAD_BYTES = 100L * 1024L * 1024L;
    private final Context context;
    private final String roomToken;
    private final File musicDirectory;
    private final Listener listener;
    private final DiagnosticsLog diagnostics;
    private final Set<WebSocket> clients = new CopyOnWriteArraySet<>();
    private final Map<WebSocket, String> clientNames = new ConcurrentHashMap<>();

    public LocalRoomServer(Context context, int port, String roomToken, File musicDirectory, Listener listener, DiagnosticsLog diagnostics) {
        super(port);
        this.context = context.getApplicationContext();
        this.roomToken = roomToken;
        this.musicDirectory = musicDirectory;
        this.listener = listener;
        this.diagnostics = diagnostics;
    }

    @Override
    protected WebSocket openWebSocket(IHTTPSession handshake) {
        final boolean authorized = isAuthorized(handshake.getParms().get("token"));
        return new WebSocket(handshake) {
            @Override
            protected void onOpen() {
                if (!authorized) {
                    try { close(WebSocketFrame.CloseCode.PolicyViolation, "Invalid room token", false); }
                    catch (IOException ignored) { }
                    return;
                }
                clients.add(this);
                clientNames.put(this, "Устройство");
                diagnostics.info("websocket.client_connected");
                listener.onClientsChanged();
                sendStateTo(this);
            }

            @Override
            protected void onClose(WebSocketFrame.CloseCode code, String reason, boolean initiatedByRemote) {
                clients.remove(this);
                clientNames.remove(this);
                diagnostics.info("websocket.client_disconnected");
                listener.onClientsChanged();
            }

            @Override
            protected void onMessage(WebSocketFrame frame) {
                if (!authorized || frame.getOpCode() != WebSocketFrame.OpCode.Text) return;
                try {
                    JSONObject message = new JSONObject(frame.getTextPayload());
                    String action = message.optString("action", "");
                    if ("hello".equals(action)) {
                        clientNames.put(this, normalizeClientName(message.optString("name", "")));
                        listener.onClientsChanged();
                        return;
                    }
                    if ("play".equals(action) || "pause".equals(action)
                            || "next".equals(action) || "previous".equals(action)) {
                        diagnostics.info("remote_command." + action);
                        listener.onAction(action);
                    }
                } catch (JSONException ignored) {
                    diagnostics.warn("websocket.malformed_command");
                    // Malformed local command: ignore without changing room state.
                }
            }

            @Override
            protected void onPong(WebSocketFrame frame) { }

            @Override
            protected void onException(IOException exception) {
                clients.remove(this);
                clientNames.remove(this);
                diagnostics.error("websocket.client_error", exception);
                listener.onClientsChanged();
            }
        };
    }

    @Override
    public Response serve(IHTTPSession session) {
        if (isWebsocketRequested(session)) {
            if (!"/ws".equals(session.getUri())) {
                return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Not found");
            }
            if (!isAuthorized(session.getParms().get("token"))) {
                return newFixedLengthResponse(Response.Status.UNAUTHORIZED, MIME_PLAINTEXT, "Unauthorized");
            }
            return super.serve(session);
        }

        String path = session.getUri();
        if ("/health".equals(path) && Method.GET.equals(session.getMethod())) {
            return newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", "{\"ok\":true}");
        }
        if ("/".equals(path) && Method.GET.equals(session.getMethod())) {
            if (!isAuthorized(session.getParms().get("token"))) {
                return newFixedLengthResponse(Response.Status.UNAUTHORIZED, MIME_PLAINTEXT, "Scan the TV QR code to join this room.");
            }
            try {
                String html = readAsset("controller.html");
                Response response = newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", html);
                response.addHeader("Cache-Control", "no-store");
                response.addHeader("X-Content-Type-Options", "nosniff");
                return response;
            } catch (IOException e) {
                diagnostics.error("controller.asset_unavailable", e);
                return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "Controller page unavailable");
            }
        }
        if ("/api/state".equals(path) && Method.GET.equals(session.getMethod())) {
            if (!isAuthorized(session.getParms().get("token"))) return unauthorized();
            Response response = json(listener.snapshot());
            response.addHeader("Cache-Control", "no-store");
            return response;
        }
        if ("/api/upload".equals(path) && Method.POST.equals(session.getMethod())) {
            if (!isAuthorized(session.getParms().get("token"))) return unauthorized();
            return upload(session);
        }
        return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Not found");
    }

    private Response upload(IHTTPSession session) {
        String lengthText = session.getHeaders().get("content-length");
        if (lengthText != null) {
            try {
                if (Long.parseLong(lengthText) > MAX_UPLOAD_BYTES + (1024L * 1024L)) {
                    return badRequest("File is too large (maximum 100 MB).");
                }
            } catch (NumberFormatException e) {
                return badRequest("Invalid content length.");
            }
        }

        Map<String, String> tempFiles = new HashMap<>();
        try {
            session.parseBody(tempFiles);
            String tempPath = tempFiles.get("file");
            if (tempPath == null) return badRequest("No audio file received.");
            File tempFile = new File(tempPath);
            if (!tempFile.isFile() || tempFile.length() <= 0 || tempFile.length() > MAX_UPLOAD_BYTES) {
                tempFile.delete();
                return badRequest("Invalid audio file size.");
            }

            String encodedName = session.getHeaders().get("x-file-name");
            String originalName = encodedName == null ? "audio-file" : URLDecoder.decode(encodedName, "UTF-8");
            String safeName = sanitizeFileName(originalName);
            if (safeName.isEmpty()) safeName = "audio-file";
            if (!isAudioExtension(safeName)) {
                tempFile.delete();
                return badRequest("Unsupported audio extension.");
            }

            if (!musicDirectory.exists() && !musicDirectory.mkdirs()) {
                tempFile.delete();
                return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "Cannot create music folder");
            }
            File destination = new File(musicDirectory, System.currentTimeMillis() + "_" + safeName);
            try (java.io.FileInputStream input = new java.io.FileInputStream(tempFile);
                 java.io.FileOutputStream output = new java.io.FileOutputStream(destination)) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
            }
            tempFile.delete();
            diagnostics.info("audio.uploaded");
            listener.onUploaded(destination);

            JSONObject result = new JSONObject();
            result.put("ok", true);
            result.put("title", safeName);
            Response response = json(result);
            response.addHeader("Cache-Control", "no-store");
            return response;
        } catch (Exception e) {
            diagnostics.error("audio.upload_failed", e);
            return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "Upload failed.");
        }
    }

    private String readAsset(String name) throws IOException {
        try (java.io.InputStream input = context.getAssets().open(name);
             java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
            return output.toString("UTF-8");
        }
    }

    private boolean isAuthorized(String candidate) {
        return candidate != null && constantTimeEquals(roomToken, candidate);
    }

    private static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) return false;
        byte[] left = a.getBytes(StandardCharsets.UTF_8);
        byte[] right = b.getBytes(StandardCharsets.UTF_8);
        if (left.length != right.length) return false;
        int diff = 0;
        for (int i = 0; i < left.length; i++) diff |= left[i] ^ right[i];
        return diff == 0;
    }

    private static String sanitizeFileName(String name) {
        String base = name == null ? "" : name.replace('\\', '/');
        base = base.substring(base.lastIndexOf('/') + 1);
        return base.replaceAll("[^A-Za-z0-9А-Яа-яЁё._ -]", "_").trim();
    }

    private static boolean isAudioExtension(String name) {
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        return lower.endsWith(".mp3") || lower.endsWith(".m4a") || lower.endsWith(".aac")
                || lower.endsWith(".wav") || lower.endsWith(".ogg") || lower.endsWith(".flac")
                || lower.endsWith(".opus") || lower.endsWith(".wma");
    }

    private Response unauthorized() {
        return newFixedLengthResponse(Response.Status.UNAUTHORIZED, MIME_PLAINTEXT, "Unauthorized");
    }

    private Response badRequest(String message) {
        return newFixedLengthResponse(Response.Status.BAD_REQUEST, MIME_PLAINTEXT, message);
    }

    private Response json(JSONObject body) {
        return newFixedLengthResponse(Response.Status.OK, "application/json; charset=utf-8", body.toString());
    }

    private void sendStateTo(WebSocket client) {
        try {
            JSONObject event = new JSONObject();
            event.put("type", "state");
            event.put("state", listener.snapshot());
            client.send(event.toString());
        } catch (Exception error) {
            diagnostics.error("websocket.state_send_failed", error);
        }
    }

    public void broadcastState() {
        for (WebSocket client : clients) {
            if (!client.isOpen()) {
                clients.remove(client);
                continue;
            }
            sendStateTo(client);
        }
    }

    public int getClientCount() {
        return clients.size();
    }

    public ArrayList<String> getConnectedClientNames() {
        ArrayList<String> names = new ArrayList<>(clientNames.values());
        java.util.Collections.sort(names, String.CASE_INSENSITIVE_ORDER);
        return names;
    }

    private String normalizeClientName(String value) {
        String name = value == null ? "" : value.replaceAll("[\\p{Cntrl}]", " ")
                .replaceAll("\\s+", " ").trim();
        if (name.isEmpty()) return "Устройство";
        if (name.length() > 42) name = name.substring(0, 42).trim();
        return name.isEmpty() ? "Устройство" : name;
    }
}
