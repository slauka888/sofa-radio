package com.sofaradio.tv;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.res.ColorStateList;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.common.BitMatrix;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity implements RoomHostService.Observer {
    private static final int PICK_AUDIO = 101;

    private static final String CONNECT_URL = "https://slauka888.github.io/sofa-radio/connect/";
    private final ExecutorService diagnosticExecutor = Executors.newSingleThreadExecutor();
    private RoomHostService roomService;
    private boolean serviceBound;
    private boolean devicesPanelSelected;
    private TextView statusView;
    private TextView addressView;
    private TextView nowPlayingView;
    private TextView queueView;
    private TextView deviceSummaryView;
    private TextView connectedDevicesView;
    private ImageView qrView;
    private LinearLayout overviewPanel;
    private LinearLayout devicesPanel;
    private Button overviewTab;
    private Button devicesTab;
    private String lastQrUrl = "";

    private final ServiceConnection serviceConnection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            RoomHostService.LocalBinder local = (RoomHostService.LocalBinder) binder;
            roomService = local.getService();
            roomService.attachObserver(MainActivity.this);
            renderRoomState(roomService);
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            if (roomService != null) roomService.detachObserver(MainActivity.this);
            roomService = null;
            renderUnavailable();
        }
    };

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!isTelevision()) {
            startActivity(new Intent(this, PhoneControllerActivity.class));
            finish();
            return;
        }
        buildUi();
    }

    private boolean isTelevision() {
        PackageManager manager = getPackageManager();
        return manager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
                || manager.hasSystemFeature(PackageManager.FEATURE_TELEVISION);
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (!isTelevision()) return;
        Intent service = new Intent(this, RoomHostService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(service);
        else startService(service);
        if (serviceBound) {
            if (roomService != null) {
                roomService.attachObserver(this);
                renderRoomState(roomService);
            }
            return;
        }
        serviceBound = bindService(service, serviceConnection, BIND_AUTO_CREATE);
    }

    @Override
    protected void onStop() {
        if (roomService != null) {
            roomService.pauseForBackground();
            roomService.detachObserver(this);
        }
        // Keep the binding across temporary system activities such as the audio picker.
        // The started foreground service remains independent from this Activity either way.
        super.onStop();
    }

    @Override
    public void onBackPressed() {
        if (devicesPanelSelected) {
            showPanel(false);
            return;
        }
        super.onBackPressed();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (roomService != null && event.getRepeatCount() == 0) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_MEDIA_PLAY:
                    roomService.startPlayback();
                    return true;
                case KeyEvent.KEYCODE_MEDIA_PAUSE:
                    roomService.pausePlayback();
                    return true;
                case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                    roomService.togglePlayback();
                    return true;
                case KeyEvent.KEYCODE_MEDIA_NEXT:
                    roomService.nextTrack();
                    return true;
                case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                    roomService.previousTrack();
                    return true;
                default:
                    break;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(28), dp(20), dp(28), dp(24));
        root.setBackgroundColor(Color.rgb(16, 16, 24));
        scroll.addView(root);

        TextView brand = text("SOFA RADIO TV", 28, Color.rgb(181, 243, 109));
        brand.setTypeface(null, Typeface.BOLD);
        root.addView(brand);

        TextView intro = text("Локальная музыкальная комната", 22, Color.WHITE);
        intro.setPadding(0, dp(10), 0, dp(8));
        root.addView(intro);

        statusView = text("Запускаем службу комнаты…", 16, Color.rgb(181, 243, 109));
        statusView.setPadding(0, dp(4), 0, dp(10));
        root.addView(statusView);

        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setPadding(0, dp(4), 0, dp(12));
        overviewTab = button("Обзор");
        devicesTab = button("Устройства");
        LinearLayout.LayoutParams tabParams = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tabParams.setMargins(0, 0, dp(8), 0);
        tabs.addView(overviewTab, tabParams);
        LinearLayout.LayoutParams secondTabParams = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tabs.addView(devicesTab, secondTabParams);
        root.addView(tabs);

        overviewPanel = new LinearLayout(this);
        overviewPanel.setOrientation(LinearLayout.VERTICAL);
        root.addView(overviewPanel);

        Button add = button("＋ Добавить музыку на телевизор");
        add.setOnClickListener(v -> openAudioPicker());
        overviewPanel.addView(add);
        overviewTab.setNextFocusDownId(add.getId());
        add.setNextFocusUpId(overviewTab.getId());

        Button play = button("▶ Играть / Пауза");
        play.setOnClickListener(v -> {
            if (roomService != null) roomService.togglePlayback();
        });
        overviewPanel.addView(play);

        Button previous = button("Предыдущий трек ⏮");
        previous.setOnClickListener(v -> {
            if (roomService != null) roomService.previousTrack();
        });
        overviewPanel.addView(previous);

        Button next = button("Следующий трек ⏭");
        next.setOnClickListener(v -> {
            if (roomService != null) roomService.nextTrack();
        });
        overviewPanel.addView(next);

        nowPlayingView = text("Сейчас играет: ничего", 18, Color.WHITE);
        nowPlayingView.setPadding(0, dp(16), 0, dp(6));
        overviewPanel.addView(nowPlayingView);

        queueView = text("Очередь пока пуста", 14, Color.LTGRAY);
        overviewPanel.addView(queueView);

        Button diagnosticsButton = button("Отправить диагностику на ПК");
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
        overviewPanel.addView(diagnosticsButton);

        TextView privacy = text("Комната работает отдельной системной службой и остаётся доступной после нажатия «Домой». При сворачивании приложения музыка ставится на паузу. Вся связь — только внутри домашней сети.", 13, Color.GRAY);
        privacy.setPadding(0, dp(18), 0, 0);
        overviewPanel.addView(privacy);

        devicesPanel = new LinearLayout(this);
        devicesPanel.setOrientation(LinearLayout.VERTICAL);
        devicesPanel.setVisibility(View.GONE);
        root.addView(devicesPanel);

        deviceSummaryView = text("Подключено пультов: 0 · Обнаружено приложений: 0", 18, Color.WHITE);
        deviceSummaryView.setPadding(0, dp(6), 0, dp(12));
        devicesPanel.addView(deviceSummaryView);

        TextView connectedTitle = text("Сейчас в комнате", 20, Color.rgb(181, 243, 109));
        connectedTitle.setTypeface(null, Typeface.BOLD);
        devicesPanel.addView(connectedTitle);

        connectedDevicesView = text("Пока нет подключённых устройств.", 16, Color.LTGRAY);
        connectedDevicesView.setPadding(0, dp(8), 0, dp(18));
        devicesPanel.addView(connectedDevicesView);

        TextView qrTitle = text("Подключить устройство", 20, Color.rgb(181, 243, 109));
        qrTitle.setTypeface(null, Typeface.BOLD);
        devicesPanel.addView(qrTitle);

        TextView qrHint = text("Один QR-код для всех: после подтверждения домена установленное приложение откроется напрямую, а без приложения начнётся скачивание APK.", 14, Color.WHITE);
        qrHint.setPadding(0, dp(6), 0, dp(4));
        devicesPanel.addView(qrHint);

        qrView = new ImageView(this);
        qrView.setAdjustViewBounds(true);
        qrView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams qrParams = new LinearLayout.LayoutParams(dp(260), dp(260));
        qrParams.gravity = Gravity.CENTER_HORIZONTAL;
        qrParams.setMargins(0, dp(4), 0, dp(8));
        devicesPanel.addView(qrView, qrParams);
        qrView.setImageBitmap(makeQr(CONNECT_URL));
        lastQrUrl = CONNECT_URL;

        addressView = text("QR: " + CONNECT_URL, 13, Color.LTGRAY);
        addressView.setPadding(0, 0, 0, dp(8));
        devicesPanel.addView(addressView);

        TextView lanHint = text(getString(R.string.tv_lan_connection_hint), 14, Color.GRAY);
        lanHint.setPadding(0, 0, 0, dp(10));
        devicesPanel.addView(lanHint);

        overviewTab.setOnClickListener(v -> showPanel(false));
        devicesTab.setOnClickListener(v -> showPanel(true));
        showPanel(false);
        setContentView(scroll);
        overviewTab.post(() -> overviewTab.requestFocus());
    }

    private void showPanel(boolean showDevices) {
        if (overviewPanel == null || devicesPanel == null) return;
        devicesPanelSelected = showDevices;
        overviewPanel.setVisibility(showDevices ? View.GONE : View.VISIBLE);
        devicesPanel.setVisibility(showDevices ? View.VISIBLE : View.GONE);
        overviewTab.setActivated(!showDevices);
        devicesTab.setActivated(showDevices);
        Button selectedTab = showDevices ? devicesTab : overviewTab;
        selectedTab.post(() -> selectedTab.requestFocus());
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
        button.setId(View.generateViewId());
        button.setText(value);
        button.setTextSize(16);
        button.setAllCaps(false);
        button.setFocusable(true);
        button.setFocusableInTouchMode(false);
        button.setMinHeight(dp(56));
        button.setPadding(dp(18), dp(8), dp(18), dp(8));

        int[][] states = new int[][] {
                new int[] { android.R.attr.state_focused },
                new int[] { android.R.attr.state_activated },
                new int[] { android.R.attr.state_pressed },
                new int[] {}
        };
        StateListDrawable backgrounds = new StateListDrawable();
        backgrounds.addState(states[0], buttonBackground(Color.rgb(181, 243, 109), Color.WHITE, dp(2)));
        backgrounds.addState(states[1], buttonBackground(Color.rgb(181, 243, 109), Color.rgb(181, 243, 109), dp(1)));
        backgrounds.addState(states[2], buttonBackground(Color.rgb(125, 174, 73), Color.rgb(181, 243, 109), dp(1)));
        backgrounds.addState(states[3], buttonBackground(Color.rgb(48, 48, 68), Color.rgb(88, 88, 112), dp(1)));
        button.setBackground(backgrounds);
        button.setTextColor(new ColorStateList(states, new int[] {
                Color.rgb(20, 20, 20),
                Color.rgb(20, 20, 20),
                Color.WHITE,
                Color.WHITE
        }));
        button.setOnFocusChangeListener((view, focused) -> {
            float scale = focused ? 1.035f : 1.0f;
            view.animate().scaleX(scale).scaleY(scale).setDuration(110).start();
        });

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.setMargins(0, dp(5), 0, dp(5));
        button.setLayoutParams(params);
        return button;
    }

    private GradientDrawable buttonBackground(int fill, int stroke, int strokeWidth) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.RECTANGLE);
        drawable.setCornerRadius(dp(9));
        drawable.setColor(fill);
        drawable.setStroke(strokeWidth, stroke);
        return drawable;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override
    public void onRoomStateChanged(RoomHostService service) {
        renderRoomState(service);
    }

    private void renderRoomState(RoomHostService service) {
        if (statusView == null || service == null) return;
        statusView.setText(service.getStatus());
        String localUrl = service.getLocalUrl();
        if (localUrl.isEmpty()) {
            addressView.setText(R.string.tv_no_local_address);
        } else {
            addressView.setText(getString(R.string.tv_qr_address, CONNECT_URL, localUrl));
        }

        deviceSummaryView.setText(getString(R.string.tv_connected_device_counts, service.getClientCount(), service.getDiscoveredPhoneCount()));
        ArrayList<String> connected = service.getConnectedClientNames();
        if (connected.isEmpty()) {
            connectedDevicesView.setText("Пока нет подключённых устройств.\n\nОбнаруженные приложения могут ещё открывать пульт. Имя появится здесь после фактического подключения.");
        } else {
            StringBuilder names = new StringBuilder();
            for (int i = 0; i < connected.size(); i++) {
                names.append("●  ").append(connected.get(i));
                if (i + 1 < connected.size()) names.append("\n");
            }
            connectedDevicesView.setText(names.toString());
        }
        updateUi(service);
    }

    private void renderUnavailable() {
        if (statusView != null) statusView.setText("Подключаемся к системной службе комнаты…");
    }

    private void updateUi(RoomHostService service) {
        String title = service.getCurrentTrack();
        if (title.isEmpty()) title = "ничего";
        int playbackLabel = service.getPlaying() ? R.string.tv_playing_track
                : service.getPlaybackRequested() ? R.string.tv_preparing_track : R.string.tv_selected_track;
        nowPlayingView.setText(getString(playbackLabel, title));
        ArrayList<String> titles = service.getQueueTitles();
        StringBuilder list = new StringBuilder();
        for (int i = 0; i < titles.size(); i++) {
            list.append(i == service.getCurrentIndex() ? "▶ " : "   ")
                    .append(i + 1).append(". ").append(titles.get(i)).append("\n");
        }
        if (titles.isEmpty()) list.append("Очередь пока пуста");
        queueView.setText(list.toString());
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
        } catch (Exception error) {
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
        } catch (Exception error) {
            if (statusView != null) statusView.setText(getString(R.string.tv_add_audio_error, error.getMessage()));
        }
    }

    private void importUri(Uri uri) throws Exception {
        String name = getDisplayName(uri);
        String safe = name.replaceAll("[^A-Za-z0-9А-Яа-яЁё._ -]", "_");
        if (safe.isEmpty()) safe = "audio-" + java.util.UUID.randomUUID() + ".mp3";
        File directory = new File(getFilesDir(), "music");
        if (!directory.exists() && !directory.mkdirs()) throw new IllegalStateException("Не удалось создать папку музыки");
        File destination = new File(directory, System.currentTimeMillis() + "_" + safe);
        try (InputStream input = getContentResolver().openInputStream(uri);
             FileOutputStream output = new FileOutputStream(destination)) {
            if (input == null) throw new IllegalStateException("Не удалось открыть аудиофайл");
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) output.write(buffer, 0, read);
        }
        if (roomService == null) throw new IllegalStateException("Служба комнаты ещё подключается");
        roomService.addTrack(destination, stripExtension(safe));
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
        } catch (NumberFormatException error) {
            return false;
        }
        return octets[0] == 10
                || (octets[0] == 192 && octets[1] == 168)
                || (octets[0] == 172 && octets[1] >= 16 && octets[1] <= 31);
    }

    private void sendDiagnosticsToPc(String host, String pin) {
        if (roomService == null) {
            if (statusView != null) statusView.setText("Служба комнаты пока не подключена.");
            return;
        }
        if (statusView != null) statusView.setText(R.string.diagnostics_preparing);
        JSONObject summary = roomService.buildDiagnosticsSummary();
        DiagnosticsLog diagnostics = roomService.getDiagnostics();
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
                runOnUiThread(() -> {
                    if (statusView != null && !isFinishing()) statusView.setText(R.string.diagnostics_sent);
                });
            } catch (Exception error) {
                diagnostics.error("diagnostics.send_failed", error);
                runOnUiThread(() -> {
                    if (statusView != null && !isFinishing()) statusView.setText(R.string.diagnostics_send_failed);
                });
            } finally {
                if (connection != null) connection.disconnect();
                if (archive.exists()) archive.delete();
            }
        });
    }

    @Override
    protected void onDestroy() {
        if (roomService != null) roomService.detachObserver(this);
        if (serviceBound) {
            try { unbindService(serviceConnection); } catch (Exception ignored) { }
            serviceBound = false;
        }
        roomService = null;
        diagnosticExecutor.shutdown();
        super.onDestroy();
    }
}
