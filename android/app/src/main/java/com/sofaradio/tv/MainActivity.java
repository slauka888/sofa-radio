package com.sofaradio.tv;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Build;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.net.Uri;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.text.InputType;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.common.BitMatrix;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.Inet4Address;
import java.net.NetworkInterface;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int PORT = 8787;
    private static final int PICK_AUDIO = 101;

    private final ArrayList<Track> queue = new ArrayList<>();
    private LocalRoomServer server;
    private DiagnosticsLog diagnostics;
    private final ExecutorService diagnosticExecutor = Executors.newSingleThreadExecutor();
    private Thread.UncaughtExceptionHandler previousExceptionHandler;
    private MediaPlayer player;
    private int currentIndex = -1;
    private long stateVersion = 0;
    private String roomToken;
    private String localUrl = "";
    private NsdManager nsdManager;
    private NsdManager.RegistrationListener registrationListener;
    private WifiManager.MulticastLock multicastLock;

    private TextView statusView;
    private TextView addressView;
    private TextView nowPlayingView;
    private TextView queueView;
    private ImageView qrView;

    private static final class Track {
        final String id;
        final String title;
        final File file;
        Track(String id, String title, File file) {
            this.id = id; this.title = title; this.file = file;
        }
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        diagnostics = new DiagnosticsLog(this);
        installExceptionLogging();
        diagnostics.info("app.started");
        buildUi();
        restoreQueue();
        startLocalRoom();
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(28), dp(20), dp(28), dp(24));
        root.setBackgroundColor(Color.rgb(16, 16, 24));
        scroll.addView(root);

        TextView brand = text("SOFA RADIO TV", 28, Color.rgb(181, 243, 109));
        brand.setTypeface(null, 1);
        root.addView(brand);

        TextView intro = text("Локальная музыкальная комната", 22, Color.WHITE);
        intro.setPadding(0, dp(10), 0, dp(8));
        root.addView(intro);

        statusView = text("Запускаем комнату…", 16, Color.rgb(181, 243, 109));
        root.addView(statusView);

        addressView = text("Подключите телевизор и телефоны к одному Wi-Fi.", 16, Color.WHITE);
        addressView.setPadding(0, dp(8), 0, dp(8));
        root.addView(addressView);

        qrView = new ImageView(this);
        qrView.setAdjustViewBounds(true);
        qrView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams qrParams = new LinearLayout.LayoutParams(dp(260), dp(260));
        qrParams.gravity = Gravity.CENTER_HORIZONTAL;
        qrParams.setMargins(0, dp(8), 0, dp(12));
        root.addView(qrView, qrParams);

        Button add = button("＋ Добавить музыку на телевизор");
        add.setOnClickListener(v -> openAudioPicker());
        root.addView(add);

        Button diagnosticsButton = button("Отправить диагностику на ПК");
        diagnosticsButton.setText("Отправить диагностику на ПК");
        diagnosticsButton.setOnClickListener(v -> {
            android.content.SharedPreferences prefs = getSharedPreferences("debug_receiver", MODE_PRIVATE);
            String savedHost = prefs.getString("host", null);
            String savedPin = prefs.getString("pin", null);
            if (savedHost != null && savedPin != null) sendDiagnosticsToPc(savedHost, savedPin);
            else showDiagnosticsDialog();
        });
        diagnosticsButton.setOnLongClickListener(v -> {
            showDiagnosticsDialog();
            return true;
        });
        root.addView(diagnosticsButton);

        Button play = button("▶ Играть / Пауза");
        play.setOnClickListener(v -> togglePlayback());
        root.addView(play);

        Button next = button("Следующий трек ⏭");
        next.setOnClickListener(v -> nextTrack());
        root.addView(next);

        nowPlayingView = text("Сейчас играет: ничего", 18, Color.WHITE);
        nowPlayingView.setPadding(0, dp(16), 0, dp(6));
        root.addView(nowPlayingView);

        queueView = text("Очередь пока пуста", 14, Color.LTGRAY);
        root.addView(queueView);

        TextView privacy = text("Только локальная сеть. Нет аналитики, аккаунтов, облака или отправки данных в интернет. Телефон открывает пульт напрямую с телевизора.", 13, Color.GRAY);
        privacy.setPadding(0, dp(18), 0, 0);
        root.addView(privacy);

        setContentView(scroll);
    }

    private TextView text(String value, int size, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        return view;
    }

    private Button button(String value) {
        Button button = new Button(this);
        button.setText(value);
        button.setTextSize(16);
        button.setAllCaps(false);
        button.setFocusable(true);
        button.setFocusableInTouchMode(true);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.setMargins(0, dp(5), 0, dp(5));
        button.setLayoutParams(params);
        return button;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void startLocalRoom() {
        try {
            roomToken = createToken();
            File musicDir = new File(getFilesDir(), "music");
            if (!musicDir.exists() && !musicDir.mkdirs()) throw new IllegalStateException("Cannot create music folder");

            server = new LocalRoomServer(this, PORT, roomToken, musicDir, new LocalRoomServer.Listener() {
                @Override public JSONObject snapshot() { return buildSnapshot(); }
                @Override public void onAction(String action) {
                    runOnUiThread(() -> {
                        if ("play".equals(action)) startPlayback();
                        else if ("pause".equals(action)) pausePlayback();
                        else if ("next".equals(action)) nextTrack();
                        else if ("previous".equals(action)) previousTrack();
                    });
                }
                @Override public void onUploaded(File file) {
                    runOnUiThread(() -> addTrack(file, stripExtension(file.getName())));
                }
            }, diagnostics);
            server.start(NanoHttpdTimeout.READ_TIMEOUT, false);
            diagnostics.info("room.local_server_started");
            String ip = findLocalIpv4();
            if (ip == null) {
                statusView.setText("Сервер запущен, но Wi-Fi/локальный IP не найден.");
                addressView.setText("Проверьте, что телевизор подключён к той же домашней сети.");
            } else {
                localUrl = "http://" + ip + ":" + PORT + "/?token=" + roomToken;
                statusView.setText("● Комната работает в локальной сети");
                addressView.setText(localUrl + "\nОткройте QR-код камерой телефона.");
                qrView.setImageBitmap(makeQr(localUrl));
            }
            registerNsd();
            updateUi();
        } catch (Exception e) {
            diagnostics.error("room.start_failed", e);
            statusView.setText("Не удалось запустить локальную комнату: " + e.getMessage());
        }
    }

    private static final class NanoHttpdTimeout {
        static final int READ_TIMEOUT = 5000;
    }

    private String createToken() {
        byte[] bytes = new byte[18];
        new SecureRandom().nextBytes(bytes);
        return android.util.Base64.encodeToString(bytes,
                android.util.Base64.URL_SAFE | android.util.Base64.NO_PADDING | android.util.Base64.NO_WRAP);
    }

    private String findLocalIpv4() {
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface network = interfaces.nextElement();
                if (!network.isUp() || network.isLoopback()) continue;
                Enumeration<java.net.InetAddress> addresses = network.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    java.net.InetAddress address = addresses.nextElement();
                    if (address instanceof Inet4Address && !address.isLoopbackAddress()
                            && address.isSiteLocalAddress()) return address.getHostAddress();
                }
            }
        } catch (Exception ignored) { }
        return null;
    }

    private void registerNsd() {
        try {
            WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wifi != null) {
                multicastLock = wifi.createMulticastLock("SofaRadio-mDNS");
                multicastLock.setReferenceCounted(false);
                multicastLock.acquire();
            }
            nsdManager = (NsdManager) getSystemService(NSD_SERVICE);
            if (nsdManager == null) return;
            NsdServiceInfo service = new NsdServiceInfo();
            service.setServiceName("Sofa-Radio-TV");
            service.setServiceType("_sofaradio._tcp.");
            service.setPort(PORT);
            registrationListener = new NsdManager.RegistrationListener() {
                @Override public void onServiceRegistered(NsdServiceInfo info) {
                    diagnostics.info("mdns.service_registered");
                runOnUiThread(() -> statusView.setText("● Sofa Radio доступен в Wi-Fi: " + info.getServiceName()));
                }
                @Override public void onRegistrationFailed(NsdServiceInfo info, int errorCode) {
                    diagnostics.warn("mdns.registration_failed");
                runOnUiThread(() -> statusView.setText("QR работает; автообнаружение пока недоступно (" + errorCode + ")."));
                }
                @Override public void onServiceUnregistered(NsdServiceInfo info) { }
                @Override public void onUnregistrationFailed(NsdServiceInfo info, int errorCode) { }
            };
            nsdManager.registerService(service, NsdManager.PROTOCOL_DNS_SD, registrationListener);
        } catch (Exception e) {
            diagnostics.error("mdns.registration_exception", e);
            if (statusView != null) statusView.setText("QR-подключение доступно; mDNS не запущен.");
        }
    }

    private Bitmap makeQr(String value) {
        try {
            Map<EncodeHintType, Object> hints = new HashMap<>();
            hints.put(EncodeHintType.MARGIN, 1);
            BitMatrix matrix = new MultiFormatWriter().encode(value, BarcodeFormat.QR_CODE, 420, 420, hints);
            Bitmap bitmap = Bitmap.createBitmap(matrix.getWidth(), matrix.getHeight(), Bitmap.Config.RGB_565);
            for (int x = 0; x < matrix.getWidth(); x++) {
                for (int y = 0; y < matrix.getHeight(); y++) {
                    bitmap.setPixel(x, y, matrix.get(x, y) ? Color.BLACK : Color.WHITE);
                }
            }
            return bitmap;
        } catch (Exception e) {
            return null;
        }
    }

    private void openAudioPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("audio/*");
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(intent, PICK_AUDIO);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != PICK_AUDIO || resultCode != RESULT_OK || data == null) return;
        try {
            if (data.getClipData() != null) {
                for (int i = 0; i < data.getClipData().getItemCount(); i++) {
                    importUri(data.getClipData().getItemAt(i).getUri());
                }
            } else if (data.getData() != null) {
                importUri(data.getData());
            }
        } catch (Exception e) {
            diagnostics.error("audio.import_failed", e);
            statusView.setText("Ошибка добавления файла: " + e.getMessage());
        }
    }

    private void importUri(Uri uri) throws Exception {
        String name = getDisplayName(uri);
        String safe = name.replaceAll("[^A-Za-z0-9А-Яа-яЁё._ -]", "_");
        if (safe.isEmpty()) safe = "audio-" + UUID.randomUUID() + ".mp3";
        File directory = new File(getFilesDir(), "music");
        File destination = new File(directory, System.currentTimeMillis() + "_" + safe);
        try (InputStream input = getContentResolver().openInputStream(uri);
             FileOutputStream output = new FileOutputStream(destination)) {
            if (input == null) throw new IllegalStateException("Не удалось открыть аудиофайл");
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
        }
        addTrack(destination, stripExtension(safe));
    }

    private String getDisplayName(Uri uri) {
        String result = uri.getLastPathSegment() == null ? "audio.mp3" : uri.getLastPathSegment();
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (column >= 0) result = cursor.getString(column);
            }
        } catch (Exception ignored) { }
        return result;
    }

    private String stripExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private void addTrack(File file, String title) {
        queue.add(new Track(UUID.randomUUID().toString(), title, file));
        diagnostics.info("queue.track_added");
        saveQueue();
        if (currentIndex < 0) currentIndex = 0;
        updateUi();
        publishState();
    }

    private void restoreQueue() {
        File file = new File(getFilesDir(), "room-queue.json");
        if (!file.exists()) {
            diagnostics.info("queue.restore_empty");
            return;
        }
        try (FileInputStream input = new FileInputStream(file)) {
            byte[] bytes = new byte[(int) file.length()];
            int length = input.read(bytes);
            JSONObject saved = new JSONObject(new String(bytes, 0, Math.max(length, 0), java.nio.charset.StandardCharsets.UTF_8));
            JSONArray tracks = saved.optJSONArray("queue");
            if (tracks != null) {
                for (int i = 0; i < tracks.length(); i++) {
                    JSONObject item = tracks.getJSONObject(i);
                    File audio = new File(item.getString("path"));
                    if (audio.isFile()) queue.add(new Track(item.getString("id"), item.getString("title"), audio));
                }
            }
            currentIndex = Math.min(saved.optInt("currentIndex", 0), queue.size() - 1);
            diagnostics.info("queue.restored_" + queue.size());
        } catch (Exception ignored) {
            diagnostics.error("queue.restore_failed", ignored);
            queue.clear();
            currentIndex = -1;
        }
    }

    private void saveQueue() {
        JSONArray tracks = new JSONArray();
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
            try (FileOutputStream output = new FileOutputStream(new File(getFilesDir(), "room-queue.json"))) {
                output.write(saved.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        } catch (Exception error) {
            diagnostics.error("queue.save_failed", error);
        }
    }

    private void startPlayback() {
        if (queue.isEmpty()) return;
        if (currentIndex < 0) currentIndex = 0;
        playIndex(currentIndex);
    }

    private void playIndex(int index) {
        if (index < 0 || index >= queue.size()) return;
        currentIndex = index;
        releasePlayer();
        player = new MediaPlayer();
        try {
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            player.setDataSource(queue.get(index).file.getAbsolutePath());
            player.setOnPreparedListener(mp -> {
                diagnostics.info("playback.track_prepared");
                mp.start();
            });
            player.setOnCompletionListener(mp -> runOnUiThread(this::nextTrack));
            player.setOnErrorListener((mp, what, extra) -> {
                diagnostics.warn("playback.media_player_error_" + what + "_" + extra);
                runOnUiThread(() -> statusView.setText("Не удалось воспроизвести этот файл."));
                return true;
            });
            player.prepareAsync();
        } catch (Exception e) {
            diagnostics.error("playback.start_failed", e);
            statusView.setText("Ошибка запуска трека: " + e.getMessage());
            releasePlayer();
        }
        saveQueue();
        updateUi();
        publishState();
    }

    private void togglePlayback() {
        if (player != null && player.isPlaying()) pausePlayback(); else startPlayback();
    }

    private void pausePlayback() {
        if (player != null && player.isPlaying()) player.pause();
        diagnostics.info("playback.paused");
        updateUi();
        publishState();
    }

    private void nextTrack() {
        if (queue.isEmpty()) return;
        diagnostics.info("playback.next_requested");
        int next = currentIndex < 0 ? 0 : (currentIndex + 1) % queue.size();
        playIndex(next);
    }

    private void previousTrack() {
        if (queue.isEmpty()) return;
        diagnostics.info("playback.previous_requested");
        int previous = currentIndex <= 0 ? queue.size() - 1 : currentIndex - 1;
        playIndex(previous);
    }

    private boolean isPlaying() {
        try { return player != null && player.isPlaying(); }
        catch (IllegalStateException ignored) { return false; }
    }

    private void releasePlayer() {
        if (player != null) {
            try { player.stop(); } catch (Exception ignored) { }
            player.release();
            player = null;
        }
    }

    private JSONObject buildSnapshot() {
        JSONObject state = new JSONObject();
        JSONArray tracks = new JSONArray();
        try {
            for (Track track : queue) {
                JSONObject item = new JSONObject();
                item.put("id", track.id);
                item.put("title", track.title);
                tracks.put(item);
            }
            state.put("version", stateVersion);
            state.put("playing", isPlaying());
            state.put("currentIndex", currentIndex);
            state.put("currentTrack", currentIndex >= 0 && currentIndex < queue.size()
                    ? queue.get(currentIndex).title : "");
            state.put("queue", tracks);
            state.put("clients", server == null ? 0 : server.getClientCount());
        } catch (JSONException ignored) { }
        return state;
    }

    private void publishState() {
        stateVersion++;
        saveQueue();
        if (server != null) server.broadcastState();
    }

    private void updateUi() {
        String title = currentIndex >= 0 && currentIndex < queue.size()
                ? queue.get(currentIndex).title : "ничего";
        nowPlayingView.setText((isPlaying() ? "▶ Сейчас играет: " : "Ⅱ Сейчас выбрано: ") + title);
        StringBuilder list = new StringBuilder();
        for (int i = 0; i < queue.size(); i++) {
            list.append(i == currentIndex ? "▶ " : "   ")
                    .append(i + 1).append(". ").append(queue.get(i).title).append("\n");
        }
        if (queue.isEmpty()) list.append("Очередь пока пуста");
        queueView.setText(list.toString());
    }


    private void installExceptionLogging() {
        previousExceptionHandler = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            diagnostics.error("app.uncaught_exception", error);
            if (previousExceptionHandler != null) previousExceptionHandler.uncaughtException(thread, error);
        });
    }

    private void showDiagnosticsDialog() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(22), dp(8), dp(22), 0);
        TextView hint = text("Запусти Sofa Radio Debug Receiver на компьютере. Введи его локальный IPv4-адрес и код сопряжения из окна программы.", 14, Color.LTGRAY);
        form.addView(hint);
        EditText address = new EditText(this);
        address.setSingleLine(true);
        address.setInputType(InputType.TYPE_CLASS_TEXT);
        address.setHint("IP компьютера, например 192.168.1.25");
        form.addView(address);
        EditText pin = new EditText(this);
        pin.setSingleLine(true);
        pin.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        pin.setHint("8-значный код из программы на ПК");
        form.addView(pin);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Передать диагностику по Wi-Fi")
                .setView(form)
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Отправить ZIP", null)
                .create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String host = address.getText().toString().trim();
            String code = pin.getText().toString().trim().toUpperCase(Locale.ROOT);
            if (!isPrivateIpv4(host)) {
                address.setError("Нужен локальный IPv4, например 192.168.1.25");
                return;
            }
            if (!code.matches("[A-F0-9]{8}")) {
                pin.setError("Нужен 8-значный код из программы на ПК");
                return;
            }
            getSharedPreferences("debug_receiver", MODE_PRIVATE).edit()
                    .putString("host", host).putString("pin", code).apply();
            dialog.dismiss();
            sendDiagnosticsToPc(host, code);
        }));
        dialog.show();
    }

    private boolean isPrivateIpv4(String value) {
        String[] parts = value.split("\\.");
        if (parts.length != 4) return false;
        int[] octets = new int[4];
        try {
            for (int i = 0; i < 4; i++) {
                octets[i] = Integer.parseInt(parts[i]);
                if (octets[i] < 0 || octets[i] > 255) return false;
            }
        } catch (NumberFormatException e) {
            return false;
        }
        return octets[0] == 10
                || (octets[0] == 192 && octets[1] == 168)
                || (octets[0] == 172 && octets[1] >= 16 && octets[1] <= 31);
    }

    private JSONObject buildDiagnosticsSummary() {
        JSONObject summary = new JSONObject();
        try {
            String version = "unknown";
            try {
                version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            } catch (Exception ignored) { }
            summary.put("app", "Sofa Radio TV");
            summary.put("app_version", version);
            summary.put("android_release", Build.VERSION.RELEASE);
            summary.put("sdk_int", Build.VERSION.SDK_INT);
            summary.put("device_model", Build.MANUFACTURER + " " + Build.MODEL);
            summary.put("room_running", server != null);
            summary.put("room_port", PORT);
            summary.put("connected_clients", server == null ? 0 : server.getClientCount());
            summary.put("queue_count", queue.size());
            summary.put("current_index", currentIndex);
            summary.put("playing", isPlaying());
            summary.put("state_version", stateVersion);
            summary.put("analytics_enabled", false);
            summary.put("cloud_fallback_enabled", false);
            summary.put("contains_audio_files", false);
            summary.put("contains_track_names", false);
            summary.put("contains_room_token", false);
        } catch (JSONException ignored) { }
        return summary;
    }

    private void sendDiagnosticsToPc(String host, String pin) {
        statusView.setText("Готовлю диагностический ZIP…");
        JSONObject summary = buildDiagnosticsSummary();
        diagnosticExecutor.execute(() -> {
            File archive = new File(getCacheDir(), "sofa-radio-diagnostics.zip");
            HttpURLConnection connection = null;
            try {
                diagnostics.exportZip(archive, summary);
                URL url = new URL("http://" + host + ":8790/upload");
                connection = (HttpURLConnection) url.openConnection();
                connection.setRequestMethod("POST");
                connection.setConnectTimeout(7000);
                connection.setReadTimeout(20000);
                connection.setDoOutput(true);
                connection.setUseCaches(false);
                connection.setFixedLengthStreamingMode(archive.length());
                connection.setRequestProperty("Content-Type", "application/zip");
                connection.setRequestProperty("X-Sofa-Pin", pin);
                try (InputStream input = new FileInputStream(archive);
                     java.io.OutputStream output = connection.getOutputStream()) {
                    byte[] buffer = new byte[8192];
                    int read;
                    while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
                    output.flush();
                }
                int responseCode = connection.getResponseCode();
                if (responseCode < 200 || responseCode >= 300) {
                    throw new java.io.IOException("Receiver returned HTTP " + responseCode);
                }
                diagnostics.info("diagnostics.sent_to_pc");
                runOnUiThread(() -> statusView.setText("✓ Диагностика отправлена на компьютер по Wi-Fi."));
            } catch (Exception e) {
                diagnostics.error("diagnostics.send_failed", e);
                runOnUiThread(() -> statusView.setText("Не удалось передать ZIP. Проверьте Wi-Fi, IP, код и Firewall ПК."));
            } finally {
                if (connection != null) connection.disconnect();
                if (archive.exists()) archive.delete();
            }
        });
    }

    private void stopNsd() {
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
    protected void onDestroy() {
        diagnostics.info("app.stopping");
        stopNsd();
        if (server != null) {
            try { server.stop(); } catch (Exception ignored) { }
            server = null;
        }
        releasePlayer();
        diagnosticExecutor.shutdownNow();
        if (previousExceptionHandler != null) Thread.setDefaultUncaughtExceptionHandler(previousExceptionHandler);
        super.onDestroy();
    }
}
