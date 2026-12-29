package com.sofaradio.tv;

import android.content.Context;

import org.json.JSONException;
import org.json.JSONObject;

import fi.iki.elonen.NanoHTTPD;
import fi.iki.elonen.NanoWSD;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public final class LocalRoomServer extends NanoWSD {
    public interface Listener {
        JSONObject snapshot();
        void onAction(String action);
        void onQueueItemSelected(int index);
        void onUploaded(File file);
        void onClientsChanged();
    }

    private static final long MAX_UPLOAD_BYTES = RoomProtocolUtils.MAX_UPLOAD_BYTES;
    private static final long HEARTBEAT_INTERVAL_SECONDS = 15L;
    private static final byte[] HEARTBEAT_PAYLOAD =
            "sofa-radio-heartbeat".getBytes(java.nio.charset.StandardCharsets.UTF_8);
    private final ExecutorService socketIoExecutor = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "SofaRadio-WebSocket-IO");
        thread.setDaemon(true);
        return thread;
    });
    private final ScheduledExecutorService heartbeatScheduler =
            Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "SofaRadio-WebSocket-Heartbeat");
                thread.setDaemon(true);
                return thread;
            });
    private volatile boolean heartbeatStarted;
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
            private int heartbeatPongCount;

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
                boolean wasConnected = clients.remove(this);
                clientNames.remove(this);
                if (wasConnected) {
                    diagnostics.info("websocket.client_disconnected");
                    listener.onClientsChanged();
                }
            }

            @Override
            protected void onMessage(WebSocketFrame frame) {
                if (!authorized || frame.getOpCode() != WebSocketFrame.OpCode.Text) return;
                try {
                    JSONObject message = new JSONObject(frame.getTextPayload());
                    String action = message.optString("action", "");
                    if ("hello".equals(action)) {
                        clientNames.put(this, RoomProtocolUtils.normalizeClientName(message.optString("name", "")));
                        listener.onClientsChanged();
                        return;
                    }
                    if ("play_index".equals(action)) {
                        int index = message.optInt("index", -1);
                        if (RoomProtocolUtils.isValidQueueIndex(index)) {
                            diagnostics.info("remote_command.play_queue_item");
                            listener.onQueueItemSelected(index);
                        } else {
                            diagnostics.warn("websocket.invalid_queue_selection");
                        }
                        return;
                    }
                    if (RoomProtocolUtils.isTransportAction(action)) {
                        diagnostics.info("remote_command." + action);
                        listener.onAction(action);
                    }
                } catch (JSONException ignored) {
                    diagnostics.warn("websocket.malformed_command");
                    // Malformed local command: ignore without changing room state.
                }
            }

            @Override
            protected void onPong(WebSocketFrame frame) {
                // The browser/WebView automatically answers server Ping frames with Pong.
                heartbeatPongCount++;
                if (heartbeatPongCount % 4 == 0) {
                    diagnostics.info("websocket.heartbeat_pong_received");
                }
            }

            @Override
            protected void onException(IOException exception) {
                boolean wasConnected = clients.remove(this);
                clientNames.remove(this);
                diagnostics.error("websocket.client_error", exception);
                if (wasConnected) listener.onClientsChanged();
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
        if ("/fonts/plus-jakarta-sans.ttf".equals(path) && Method.GET.equals(session.getMethod())) {
            try {
                byte[] font = readAssetBytes("fonts/plus-jakarta-sans.ttf");
                Response response = newFixedLengthResponse(Response.Status.OK, "font/ttf",
                        new ByteArrayInputStream(font), font.length);
                response.addHeader("Cache-Control", "public, max-age=604800");
                response.addHeader("X-Content-Type-Options", "nosniff");
                return response;
            } catch (IOException error) {
                diagnostics.error("controller.font_unavailable", error);
                return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT,
                        "Controller font unavailable");
            }
        }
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
        File tempFile = null;
        File destination = null;
        boolean stored = false;
        try {
            session.parseBody(tempFiles);
            String tempPath = tempFiles.get("file");
            if (tempPath == null) return badRequest("No audio file received.");
            tempFile = new File(tempPath);
            if (!tempFile.isFile() || !RoomProtocolUtils.isValidUploadSize(tempFile.length())) {
                return badRequest("Invalid audio file size.");
            }

            String encodedName = session.getHeaders().get("x-file-name");
            String originalName = encodedName == null ? "audio-file" : URLDecoder.decode(encodedName, "UTF-8");
            String safeName = RoomProtocolUtils.sanitizeFileName(originalName);
            if (safeName.isEmpty()) safeName = "audio-file";
            if (!RoomProtocolUtils.isAudioExtension(safeName)) {
                return badRequest("Unsupported audio extension.");
            }

            if (!musicDirectory.exists() && !musicDirectory.mkdirs()) {
                return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "Cannot create music folder");
            }
            destination = new File(musicDirectory, System.currentTimeMillis() + "_" + safeName);
            try (java.io.FileInputStream input = new java.io.FileInputStream(tempFile);
                 java.io.FileOutputStream output = new java.io.FileOutputStream(destination)) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
                output.getFD().sync();
            }
            listener.onUploaded(destination);
            stored = true;
            diagnostics.info("audio.uploaded");

            JSONObject result = new JSONObject();
            result.put("ok", true);
            result.put("title", safeName);
            Response response = json(result);
            response.addHeader("Cache-Control", "no-store");
            return response;
        } catch (Exception e) {
            diagnostics.error("audio.upload_failed", e);
            return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "Upload failed.");
        } finally {
            if (tempFile != null && tempFile.exists()) tempFile.delete();
            if (!stored && destination != null && destination.exists()) destination.delete();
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

    private byte[] readAssetBytes(String name) throws IOException {
        try (InputStream input = context.getAssets().open(name);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
            return output.toByteArray();
        }
    }

    private boolean isAuthorized(String candidate) {
        return candidate != null && RoomProtocolUtils.constantTimeEquals(roomToken, candidate);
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
        if (!client.isOpen()) return;
        try {
            socketIoExecutor.execute(() -> {
                try {
                    synchronized (client) {
                        if (!client.isOpen()) return;
                        JSONObject event = new JSONObject();
                        event.put("type", "state");
                        event.put("state", listener.snapshot());
                        client.send(event.toString());
                    }
                } catch (Exception error) {
                    diagnostics.error("websocket.state_send_failed", error);
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // The server is shutting down; do not block the Android main thread.
        }
    }

    /** Starts a server-to-browser heartbeat so NanoWSD's blocking read does not idle out. */
    public synchronized void startHeartbeat() {
        if (heartbeatStarted) return;
        heartbeatStarted = true;
        heartbeatScheduler.scheduleAtFixedRate(() -> {
            for (WebSocket client : clients) {
                if (!client.isOpen()) continue;
                try {
                    socketIoExecutor.execute(() -> {
                        try {
                            synchronized (client) {
                                if (client.isOpen()) client.ping(HEARTBEAT_PAYLOAD);
                            }
                        } catch (IOException error) {
                            diagnostics.error("websocket.ping_failed", error);
                        }
                    });
                } catch (java.util.concurrent.RejectedExecutionException ignored) {
                    // The socket writer is shutting down.
                }
            }
        }, HEARTBEAT_INTERVAL_SECONDS, HEARTBEAT_INTERVAL_SECONDS, TimeUnit.SECONDS);
        diagnostics.info("websocket.heartbeat_started");
    }

    @Override
    public void stop() {
        heartbeatScheduler.shutdownNow();
        socketIoExecutor.shutdownNow();
        super.stop();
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

}
