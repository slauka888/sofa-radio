package com.sofaradio.tv;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.MediaMetadataRetriever;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.AtomicFile;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.ByteArrayOutputStream;
import java.net.Inet4Address;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class RoomHostService extends Service {
    public interface Observer {
        void onRoomStateChanged(RoomHostService service);
    }

    public static final int PORT = 8787;
    private static final int NOTIFICATION_ID = 8787;
    private static final String CHANNEL_ID = "sofa_radio_room";
    private static final String TV_SERVICE_TYPE = "_sofaradio._tcp.";
    private static final String PHONE_SERVICE_TYPE = "_sofaradio-controller._tcp.";

    public final class LocalBinder extends Binder {
        public RoomHostService getService() { return RoomHostService.this; }
    }

    private static final class Track {
        final String id;
        final String title;
        final File file;
        Track(String id, String title, File file) {
            this.id = id;
            this.title = title;
            this.file = file;
        }
    }

    private final IBinder binder = new LocalBinder();
    private final ArrayList<Track> queue = new ArrayList<>();
    private final Set<String> discoveredPhones = Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private DiagnosticsLog diagnostics;
    private LocalRoomServer server;
    private MediaPlayer player;
    private volatile boolean playbackRequested;
    private boolean playerPrepared;
    private int currentIndex = -1;
    private long stateVersion;
    private String roomToken;
    private String status = "Запускаем локальную комнату…";
    private NsdManager nsdManager;
    private NsdManager.RegistrationListener registrationListener;
    private NsdManager.DiscoveryListener discoveryListener;
    private WifiManager.MulticastLock multicastLock;
    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;
    private Network activeLocalNetwork;
    private final Set<Network> availableLanNetworks = Collections.newSetFromMap(new ConcurrentHashMap<Network, Boolean>());
    private Observer observer;

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
        enterForeground();
        diagnostics = new DiagnosticsLog(this);
        diagnostics.info("room_service.created");
        loadOrCreateRoomToken();
        restoreQueue();
        startLocalRoom();
        if (server != null) registerLocalNetworkMonitor();
        else diagnostics.warn("mdns.skipped_without_room_server");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        diagnostics.info("room_service.start_command");
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        diagnostics.info("room_service.task_removed_kept_alive");
        // The room is a started foreground service, not owned by the Activity task.
        super.onTaskRemoved(rootIntent);
    }

    public void attachObserver(Observer value) {
        observer = value;
        notifyObserver();
    }

    public void detachObserver(Observer value) {
        if (observer == value) observer = null;
    }

    private void notifyObserver() {
        Observer target = observer;
        if (target != null) mainHandler.post(() -> {
            Observer latest = observer;
            if (latest != null) latest.onRoomStateChanged(this);
        });
    }

    private void enterForeground() {
        Intent open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentIntent = PendingIntent.getActivity(this, 1, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        builder.setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("Sofa Radio — комната работает")
                .setContentText("Локальная комната доступна устройствам в домашней сети")
                .setOngoing(true)
                .setContentIntent(contentIntent)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setVisibility(Notification.VISIBILITY_PUBLIC);
        Notification notification = builder.build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
                "Sofa Radio — локальная комната", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("Показывает, что локальная музыкальная комната работает на телевизоре.");
        channel.setShowBadge(false);
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null) manager.createNotificationChannel(channel);
    }

    private void loadOrCreateRoomToken() {
        SharedPreferences prefs = getSharedPreferences("sofa_room", MODE_PRIVATE);
        roomToken = prefs.getString("room_token", null);
        if (roomToken == null || roomToken.length() < 16) {
            byte[] bytes = new byte[18];
            new SecureRandom().nextBytes(bytes);
            roomToken = android.util.Base64.encodeToString(bytes,
                    android.util.Base64.URL_SAFE | android.util.Base64.NO_PADDING | android.util.Base64.NO_WRAP);
            prefs.edit().putString("room_token", roomToken).apply();
            diagnostics.info("room.token_created");
        } else {
            diagnostics.info("room.token_restored");
        }
    }

    private void startLocalRoom() {
        try {
            File musicDir = new File(getFilesDir(), "music");
            if (!musicDir.exists() && !musicDir.mkdirs()) {
                throw new IllegalStateException("Cannot create music folder");
            }
            server = new LocalRoomServer(this, PORT, roomToken, musicDir, new LocalRoomServer.Listener() {
                @Override public JSONObject snapshot() { return buildSnapshot(); }
                @Override public void onAction(String action) {
                    mainHandler.post(() -> {
                        if ("play".equals(action)) startPlayback();
                        else if ("pause".equals(action)) pausePlayback();
                        else if ("toggle".equals(action)) togglePlayback();
                        else if ("next".equals(action)) nextTrack();
                        else if ("previous".equals(action)) previousTrack();
                    });
                }
                @Override public void onQueueItemSelected(int index) {
                    mainHandler.post(() -> playQueueItem(index));
                }
                @Override public void onUploaded(File file) {
                    mainHandler.post(() -> addTrack(file, stripExtension(file.getName())));
                }
                @Override public void onClientsChanged() {
                    mainHandler.post(() -> {
                        stateVersion++;
                        if (server != null) server.broadcastState();
                        notifyObserver();
                    });
                }
            }, diagnostics);
            // The socket read timeout must exceed the heartbeat period. Without server
            // Ping/Pong frames NanoWSD disconnects idle browsers after five seconds.
            server.start(45000, false);
            server.startHeartbeat();
            status = "Локальный сервер запущен; ожидаем домашнюю сеть";
            diagnostics.info("room.local_server_started");
        } catch (Exception error) {
            server = null;
            status = "Не удалось запустить сервер комнаты";
            diagnostics.error("room.start_failed", error);
        }
        notifyObserver();
    }

    private void registerLocalNetworkMonitor() {
        try {
            connectivityManager = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            if (connectivityManager == null) {
                status = "Android не предоставил доступ к информации о локальной сети.";
                diagnostics.warn("network.connectivity_manager_unavailable");
                notifyObserver();
                return;
            }
            networkCallback = new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network network) {
                    mainHandler.post(() -> {
                        NetworkCapabilities capabilities = connectivityManager.getNetworkCapabilities(network);
                        boolean wifi = capabilities != null
                                && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
                        boolean ethernet = capabilities != null
                                && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET);
                        if (!RoomProtocolUtils.isLocalLanTransport(wifi, ethernet)) {
                            diagnostics.info("network.non_lan_route_ignored");
                            return;
                        }
                        availableLanNetworks.add(network);
                        Network preferred = chooseLocalLanNetwork();
                        if (preferred != null && !preferred.equals(activeLocalNetwork)) {
                            activeLocalNetwork = preferred;
                            diagnostics.info("network.local_available");
                            restartNsdForCurrentNetwork();
                        }
                    });
                }

                @Override public void onLost(Network network) {
                    mainHandler.post(() -> {
                        availableLanNetworks.remove(network);
                        if (!network.equals(activeLocalNetwork)) return;
                        diagnostics.warn("network.local_lost");
                        activeLocalNetwork = chooseLocalLanNetwork();
                        stopNsd();
                        if (activeLocalNetwork != null) {
                            diagnostics.info("network.local_fallback_available");
                            restartNsdForCurrentNetwork();
                        } else {
                            status = "Телевизор отключился от локальной сети. Комната ждёт подключения.";
                            notifyObserver();
                        }
                    });
                }
            };
            NetworkRequest request = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                    .build();
            connectivityManager.registerNetworkCallback(request, networkCallback);
            diagnostics.info("network.local_monitor_registered");
        } catch (Exception error) {
            status = "Не удалось определить локальную сеть телевизора.";
            diagnostics.error("network.local_monitor_failed", error);
            notifyObserver();
        }
    }

    private Network chooseLocalLanNetwork() {
        if (connectivityManager == null || availableLanNetworks.isEmpty()) return null;
        try {
            Network defaultNetwork = connectivityManager.getActiveNetwork();
            if (defaultNetwork != null && availableLanNetworks.contains(defaultNetwork)) {
                return defaultNetwork;
            }
        } catch (Exception ignored) { }
        return availableLanNetworks.iterator().next();
    }

    private void restartNsdForCurrentNetwork() {
        if (server == null) return;
        stopNsd();
        startNsdDiscovery();
    }

    private void startNsdDiscovery() {
        try {
            WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (connectivityManager == null || activeLocalNetwork == null) {
                diagnostics.warn("mdns.skipped_without_local_network");
                return;
            }
            NetworkCapabilities capabilities = connectivityManager.getNetworkCapabilities(activeLocalNetwork);
            boolean activeNetworkIsWifi = capabilities != null
                    && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
            boolean activeNetworkIsEthernet = capabilities != null
                    && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET);
            if (!RoomProtocolUtils.isLocalLanTransport(activeNetworkIsWifi, activeNetworkIsEthernet)) {
                diagnostics.warn("mdns.skipped_non_lan_network");
                return;
            }
            if (wifi != null && activeNetworkIsWifi) {
                multicastLock = wifi.createMulticastLock("SofaRadioRoomService");
                multicastLock.setReferenceCounted(false);
                if (!multicastLock.isHeld()) multicastLock.acquire();
            }
            nsdManager = (NsdManager) getSystemService(NSD_SERVICE);
            if (nsdManager == null) {
                status = "Локальный сервер работает; обнаружение устройств недоступно";
                diagnostics.warn("mdns.manager_unavailable");
                notifyObserver();
                return;
            }

            NsdServiceInfo tvService = new NsdServiceInfo();
            tvService.setServiceName("Sofa-Radio-TV");
            tvService.setServiceType(TV_SERVICE_TYPE);
            tvService.setPort(PORT);
            tvService.setAttribute("token", roomToken);
            tvService.setAttribute("protocol", "1");
            registrationListener = new NsdManager.RegistrationListener() {
                @Override public void onServiceRegistered(NsdServiceInfo info) {
                    diagnostics.info("mdns.tv_service_registered");
                    status = "Комната обнаруживается устройствами в локальной сети";
                    notifyObserver();
                }
                @Override public void onRegistrationFailed(NsdServiceInfo info, int errorCode) {
                    diagnostics.warn("mdns.tv_registration_failed_" + errorCode);
                    status = "QR доступен; автообъявление mDNS не удалось";
                    notifyObserver();
                }
                @Override public void onServiceUnregistered(NsdServiceInfo info) {
                    diagnostics.info("mdns.tv_service_unregistered");
                }
                @Override public void onUnregistrationFailed(NsdServiceInfo info, int errorCode) {
                    diagnostics.warn("mdns.tv_unregistration_failed");
                }
            };
            nsdManager.registerService(tvService, NsdManager.PROTOCOL_DNS_SD, registrationListener);

            discoveryListener = new NsdManager.DiscoveryListener() {
                @Override public void onDiscoveryStarted(String type) {
                    diagnostics.info("mdns.phone_discovery_started");
                }
                @Override public void onServiceFound(NsdServiceInfo service) {
                    if (PHONE_SERVICE_TYPE.equals(service.getServiceType())) {
                        discoveredPhones.add(service.getServiceName());
                        diagnostics.info("mdns.phone_discovered");
                        notifyObserver();
                    }
                }
                @Override public void onServiceLost(NsdServiceInfo service) {
                    if (PHONE_SERVICE_TYPE.equals(service.getServiceType())) {
                        discoveredPhones.remove(service.getServiceName());
                        diagnostics.info("mdns.phone_lost");
                        notifyObserver();
                    }
                }
                @Override public void onDiscoveryStopped(String type) {
                    diagnostics.info("mdns.phone_discovery_stopped");
                }
                @Override public void onStartDiscoveryFailed(String type, int errorCode) {
                    diagnostics.warn("mdns.phone_discovery_failed_" + errorCode);
                    try { nsdManager.stopServiceDiscovery(this); } catch (Exception ignored) { }
                }
                @Override public void onStopDiscoveryFailed(String type, int errorCode) {
                    diagnostics.warn("mdns.phone_discovery_stop_failed_" + errorCode);
                }
            };
            nsdManager.discoverServices(PHONE_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discoveryListener);
        } catch (Exception error) {
            diagnostics.error("mdns.start_failed", error);
            status = "Комната доступна по QR; поиск устройств недоступен";
            notifyObserver();
        }
    }

    public synchronized void addTrack(File file, String title) {
        if (file == null || !file.isFile()) return;
        String displayTitle = resolveTrackTitle(file, title);
        queue.add(new Track(java.util.UUID.randomUUID().toString(), displayTitle, file));
        diagnostics.info("queue.track_added");
        if (currentIndex < 0) currentIndex = 0;
        publishState();
    }

    private String resolveTrackTitle(File file, String fallbackTitle) {
        String title = null;
        String artist = null;
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(file.getAbsolutePath());
            title = cleanMetadata(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE));
            artist = cleanMetadata(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST));
        } catch (RuntimeException ignored) {
            // Not every file or container exposes embedded tags; keep the cleaned filename.
        } finally {
            try { retriever.release(); } catch (RuntimeException ignored) { }
        }
        if (title != null && artist != null) return artist + " — " + title;
        if (title != null) return title;
        return cleanMetadata(fallbackTitle) == null ? "Без названия" : cleanMetadata(fallbackTitle);
    }

    private String cleanMetadata(String value) {
        if (value == null) return null;
        String cleaned = value.replaceAll("[\\p{Cntrl}]", " ").replaceAll("\\s+", " ").trim();
        if (cleaned.isEmpty()) return null;
        return cleaned.length() > 120 ? cleaned.substring(0, 120).trim() : cleaned;
    }

    private synchronized void restoreQueue() {
        File queueFile = new File(getFilesDir(), "room-queue.json");
        AtomicFile atomicFile = new AtomicFile(queueFile);
        File backupFile = new File(queueFile.getPath() + ".bak");
        if (!queueFile.exists() && !backupFile.exists()) {
            diagnostics.info("queue.restore_empty");
            return;
        }
        try (FileInputStream input = atomicFile.openRead();
             ByteArrayOutputStream buffer = new ByteArrayOutputStream()) {
            byte[] chunk = new byte[4096];
            int read;
            while ((read = input.read(chunk)) != -1) buffer.write(chunk, 0, read);
            JSONObject saved = new JSONObject(new String(buffer.toByteArray(),
                    java.nio.charset.StandardCharsets.UTF_8));
            JSONArray tracks = saved.optJSONArray("queue");
            if (tracks != null) {
                for (int i = 0; i < tracks.length(); i++) {
                    JSONObject item = tracks.getJSONObject(i);
                    File audio = new File(item.getString("path"));
                    if (audio.isFile()) queue.add(new Track(item.getString("id"),
                            item.getString("title"), audio));
                }
            }
            currentIndex = queue.isEmpty() ? -1 :
                    Math.max(0, Math.min(saved.optInt("currentIndex", 0), queue.size() - 1));
            diagnostics.info("queue.restored_" + queue.size());
        } catch (Exception error) {
            diagnostics.error("queue.restore_failed", error);
            queue.clear();
            currentIndex = -1;
        }
    }

    private synchronized void saveQueue() {
        JSONArray tracks = new JSONArray();
        AtomicFile atomicFile = new AtomicFile(new File(getFilesDir(), "room-queue.json"));
        FileOutputStream output = null;
        try {
            for (Track track : queue) {
                JSONObject item = new JSONObject();
                item.put("id", track.id);
                item.put("title", track.title);
                item.put("path", track.file.getAbsolutePath());
                tracks.put(item);
            }
            JSONObject saved = new JSONObject();
            saved.put("queue", tracks);
            saved.put("currentIndex", currentIndex);
            byte[] payload = saved.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            output = atomicFile.startWrite();
            output.write(payload);
            atomicFile.finishWrite(output);
            output = null;
        } catch (Exception error) {
            if (output != null) atomicFile.failWrite(output);
            diagnostics.error("queue.save_failed", error);
        }
    }

    public synchronized void startPlayback() {
        if (queue.isEmpty()) return;
        playbackRequested = true;
        if (currentIndex < 0) currentIndex = 0;
        if (player != null) {
            if (!playerPrepared) {
                publishState();
                return;
            }
            try {
                player.start();
                diagnostics.info("playback.resumed");
                publishState();
                return;
            } catch (Exception error) {
                diagnostics.error("playback.resume_failed", error);
                releasePlayer();
            }
        }
        playIndex(currentIndex);
    }

    private synchronized void playIndex(int index) {
        if (index < 0 || index >= queue.size()) return;
        currentIndex = index;
        playbackRequested = true;
        releasePlayer();
        player = new MediaPlayer();
        try {
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            player.setDataSource(queue.get(index).file.getAbsolutePath());
            player.setOnPreparedListener(mp -> {
                if (mp != player) {
                    try { mp.release(); } catch (Exception ignored) { }
                    return;
                }
                playerPrepared = true;
                diagnostics.info("playback.track_prepared");
                if (playbackRequested) {
                    try {
                        mp.start();
                        diagnostics.info("playback.track_started");
                    } catch (Exception error) {
                        playbackRequested = false;
                        status = "Не удалось запустить воспроизведение";
                        diagnostics.error("playback.start_after_prepare_failed", error);
                        releasePlayer();
                    }
                }
                publishState();
            });
            player.setOnCompletionListener(mp -> {
                if (mp != player) return;
                releasePlayer();
                mainHandler.post(() -> {
                    if (playbackRequested) nextTrack();
                });
            });
            player.setOnErrorListener((mp, what, extra) -> {
                if (mp != player) return true;
                playbackRequested = false;
                playerPrepared = false;
                diagnostics.warn("playback.media_player_error_" + what + "_" + extra);
                status = "Не удалось воспроизвести этот файл";
                releasePlayer();
                publishState();
                return true;
            });
            player.prepareAsync();
        } catch (Exception error) {
            playbackRequested = false;
            diagnostics.error("playback.start_failed", error);
            status = "Ошибка запуска воспроизведения";
            releasePlayer();
        }
        publishState();
    }

    public synchronized void togglePlayback() {
        if (playbackRequested) pausePlayback(); else startPlayback();
    }

    public synchronized void pausePlayback() {
        boolean wasRequested = playbackRequested;
        boolean wasPlaying = isPlaying();
        playbackRequested = false;
        if (wasPlaying) {
            try { player.pause(); } catch (Exception ignored) { }
        }
        if (wasRequested || wasPlaying) diagnostics.info("playback.paused");
        publishState();
    }

    public synchronized void pauseForBackground() {
        boolean wasRequested = playbackRequested;
        boolean wasPlaying = isPlaying();
        playbackRequested = false;
        if (wasPlaying) {
            try { player.pause(); } catch (Exception ignored) { }
        }
        if (wasRequested || wasPlaying) {
            diagnostics.info("playback.paused_when_tv_app_backgrounded");
            publishState();
        }
    }

    public synchronized void playQueueItem(int index) {
        if (index < 0 || index >= queue.size()) {
            diagnostics.warn("queue.selection_out_of_range");
            return;
        }
        if (index == currentIndex && isPlaying()) return;
        diagnostics.info("playback.queue_item_selected");
        playIndex(index);
    }

    public synchronized void nextTrack() {
        if (queue.isEmpty()) return;
        diagnostics.info("playback.next_requested");
        int next = currentIndex < 0 ? 0 : (currentIndex + 1) % queue.size();
        playIndex(next);
    }

    public synchronized void previousTrack() {
        if (queue.isEmpty()) return;
        diagnostics.info("playback.previous_requested");
        int previous = currentIndex <= 0 ? queue.size() - 1 : currentIndex - 1;
        playIndex(previous);
    }

    private synchronized boolean isPlaying() {
        try { return player != null && player.isPlaying(); }
        catch (IllegalStateException ignored) { return false; }
    }

    private void releasePlayer() {
        playerPrepared = false;
        if (player != null) {
            try { player.stop(); } catch (Exception ignored) { }
            try { player.release(); } catch (Exception ignored) { }
            player = null;
        }
    }

    private synchronized JSONObject buildSnapshot() {
        JSONObject state = new JSONObject();
        JSONArray tracks = new JSONArray();
        try {
            for (Track track : queue) {
                JSONObject item = new JSONObject();
                item.put("id", track.id);
                item.put("title", track.title);
                item.put("format", audioFormat(track.file));
                tracks.put(item);
            }
            state.put("version", stateVersion);
            state.put("playing", isPlaying());
            state.put("playbackRequested", playbackRequested);
            state.put("preparing", playbackRequested && player != null && !playerPrepared);
            state.put("currentIndex", currentIndex);
            state.put("currentTrack", currentIndex >= 0 && currentIndex < queue.size()
                    ? queue.get(currentIndex).title : "");
            state.put("queue", tracks);
            state.put("clients", server == null ? 0 : server.getClientCount());
            JSONArray connectedDevices = new JSONArray();
            if (server != null) {
                for (String name : server.getConnectedClientNames()) {
                    JSONObject device = new JSONObject();
                    device.put("name", name);
                    connectedDevices.put(device);
                }
            }
            state.put("connectedDevices", connectedDevices);
            state.put("discoveredPhones", discoveredPhones.size());
        } catch (JSONException ignored) { }
        return state;
    }

    private synchronized void publishState() {
        stateVersion++;
        saveQueue();
        if (server != null) server.broadcastState();
        notifyObserver();
    }

    private String findLocalIpv4() {
        if (connectivityManager == null || activeLocalNetwork == null) return null;
        try {
            NetworkCapabilities capabilities = connectivityManager.getNetworkCapabilities(activeLocalNetwork);
            boolean wifi = capabilities != null
                    && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
            boolean ethernet = capabilities != null
                    && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET);
            if (!RoomProtocolUtils.isLocalLanTransport(wifi, ethernet)) return null;
            LinkProperties properties = connectivityManager.getLinkProperties(activeLocalNetwork);
            if (properties == null) return null;
            for (LinkAddress link : properties.getLinkAddresses()) {
                java.net.InetAddress address = link.getAddress();
                if (address instanceof Inet4Address && !address.isLoopbackAddress()
                        && address.isSiteLocalAddress()) return address.getHostAddress();
            }
        } catch (Exception error) {
            diagnostics.warn("network.local_address_lookup_failed");
        }
        return null;
    }

    private String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    public synchronized String getLocalUrl() {
        String ip = findLocalIpv4();
        return ip == null ? "" : "http://" + ip + ":" + PORT + "/?token=" + roomToken;
    }

    public synchronized String getStatus() { return status; }
    public synchronized boolean isRoomRunning() { return server != null; }
    public synchronized int getClientCount() { return server == null ? 0 : server.getClientCount(); }
    public synchronized ArrayList<String> getConnectedClientNames() {
        return server == null ? new ArrayList<>() : server.getConnectedClientNames();
    }
    public int getDiscoveredPhoneCount() { return discoveredPhones.size(); }
    public synchronized int getQueueCount() { return queue.size(); }
    public synchronized int getCurrentIndex() { return currentIndex; }
    public synchronized String getCurrentTrack() {
        return currentIndex >= 0 && currentIndex < queue.size() ? queue.get(currentIndex).title : "";
    }
    public synchronized boolean getPlaying() { return isPlaying(); }
    public synchronized int getAudioSessionId() {
        if (player == null) return -1;
        try { return player.getAudioSessionId(); }
        catch (IllegalStateException ignored) { return -1; }
    }
    public boolean getPlaybackRequested() { return playbackRequested; }
    public synchronized ArrayList<String> getQueueTitles() {
        ArrayList<String> result = new ArrayList<>();
        for (Track track : queue) result.add(track.title);
        return result;
    }

    public synchronized ArrayList<String> getQueueFormats() {
        ArrayList<String> result = new ArrayList<>();
        for (Track track : queue) result.add(audioFormat(track.file));
        return result;
    }

    private String audioFormat(File file) {
        if (file == null) return "AUDIO";
        String name = file.getName();
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return "AUDIO";
        String extension = name.substring(dot + 1).toUpperCase(java.util.Locale.ROOT);
        return extension.matches("[A-Z0-9]{2,5}") ? extension : "AUDIO";
    }

    public synchronized JSONObject buildDiagnosticsSummary() {
        JSONObject summary = new JSONObject();
        try {
            String version = "unknown";
            try { version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
            catch (Exception ignored) { }
            summary.put("app", "Sofa Radio TV");
            summary.put("app_version", version);
            summary.put("android_release", Build.VERSION.RELEASE);
            summary.put("sdk_int", Build.VERSION.SDK_INT);
            summary.put("device_model", Build.MANUFACTURER + " " + Build.MODEL);
            summary.put("room_running", server != null);
            summary.put("room_port", PORT);
            summary.put("connected_clients", server == null ? 0 : server.getClientCount());
            summary.put("discovered_phone_apps", discoveredPhones.size());
            summary.put("queue_count", queue.size());
            summary.put("current_index", currentIndex);
            summary.put("playing", isPlaying());
            summary.put("state_version", stateVersion);
            summary.put("background_room_service", true);
            summary.put("analytics_enabled", false);
            summary.put("cloud_fallback_enabled", false);
            summary.put("contains_audio_files", false);
            summary.put("contains_track_names", false);
            summary.put("contains_room_token", false);
        } catch (JSONException ignored) { }
        return summary;
    }

    public DiagnosticsLog getDiagnostics() { return diagnostics; }

    private void stopNsd() {
        if (nsdManager != null && discoveryListener != null) {
            try { nsdManager.stopServiceDiscovery(discoveryListener); } catch (Exception ignored) { }
            discoveryListener = null;
        }
        if (nsdManager != null && registrationListener != null) {
            try { nsdManager.unregisterService(registrationListener); } catch (Exception ignored) { }
            registrationListener = null;
        }
        if (multicastLock != null) {
            try { if (multicastLock.isHeld()) multicastLock.release(); } catch (Exception ignored) { }
            multicastLock = null;
        }
    }

    @Override
    public void onDestroy() {
        diagnostics.info("room_service.stopping");
        if (connectivityManager != null && networkCallback != null) {
            try { connectivityManager.unregisterNetworkCallback(networkCallback); } catch (Exception ignored) { }
            networkCallback = null;
        }
        availableLanNetworks.clear();
        activeLocalNetwork = null;
        stopNsd();
        if (server != null) {
            try { server.stop(); } catch (Exception ignored) { }
            server = null;
        }
        releasePlayer();
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE);
        else stopForeground(true);
        super.onDestroy();
    }

}
