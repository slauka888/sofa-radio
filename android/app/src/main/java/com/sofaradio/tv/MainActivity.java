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
import android.widget.ProgressBar;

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
    private final ExecutorService receiverDiscoveryExecutor = Executors.newSingleThreadExecutor();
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
        diagnosticsButton.setOnClickListener(v -> discoverDiagnosticsReceiver());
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

    private void discoverDiagnosticsReceiver() {
        ProgressBar spinner = new ProgressBar(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.HORIZONTAL);
        content.setGravity(Gravity.CENTER_VERTICAL);
        content.setPadding(dp(22), dp(12), dp(22), dp(12));
        content.addView(spinner, new LinearLayout.LayoutParams(dp(32), dp(32)));
        TextView message = text("Ищем компьютеры с запущенным приёмником в домашней сети…", 15, Color.WHITE);
        LinearLayout.LayoutParams messageParams = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        messageParams.setMargins(dp(14), 0, 0, 0);
        content.addView(message, messageParams);
        AlertDialog searching = new AlertDialog.Builder(this)
                .setTitle("Поиск компьютера")
                .setView(content)
                .setNegativeButton("Отмена", null)
                .create();
        java.util.concurrent.atomic.AtomicBoolean cancelled = new java.util.concurrent.atomic.AtomicBoolean(false);
        searching.setOnShowListener(ignored -> searching.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> {
            cancelled.set(true);
            searching.dismiss();
        }));
        searching.show();

        receiverDiscoveryExecutor.execute(() -> {
            java.util.List<DiagnosticsReceiverDiscovery.Receiver> receivers;
            try {
                receivers = DiagnosticsReceiverDiscovery.discover(this);
            } catch (Exception error) {
                receivers = new java.util.ArrayList<>();
            }
            java.util.List<DiagnosticsReceiverDiscovery.Receiver> result = receivers;
            runOnUiThread(() -> {
                if (cancelled.get() || isFinishing()) return;
                if (searching.isShowing()) searching.dismiss();
                showDiagnosticsReceivers(result);
            });
        });
    }

    private void showDiagnosticsReceivers(java.util.List<DiagnosticsReceiverDiscovery.Receiver> receivers) {
        if (receivers.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle("Компьютер не найден")
                    .setMessage("Запусти Sofa Radio Debug Receiver на компьютере и проверь, что он подключён к той же домашней сети. Если Windows спросит, разреши доступ для частной сети.")
                    .setNegativeButton("Закрыть", null)
                    .setPositiveButton("Искать снова", (dialog, which) -> discoverDiagnosticsReceiver())
                    .show();
            return;
        }
        if (receivers.size() == 1) {
            confirmDiagnosticsReceiver(receivers.get(0));
            return;
        }
        String[] names = new String[receivers.size()];
        for (int i = 0; i < receivers.size(); i++) names[i] = receivers.get(i).displayName();
        new AlertDialog.Builder(this)
                .setTitle("Выбери компьютер")
                .setItems(names, (dialog, which) -> confirmDiagnosticsReceiver(receivers.get(which)))
                .setNegativeButton("Отмена", null)
                .show();
    }

    private void confirmDiagnosticsReceiver(DiagnosticsReceiverDiscovery.Receiver receiver) {
        new AlertDialog.Builder(this)
                .setTitle("Отправить диагностику?")
                .setMessage("Найден компьютер «" + receiver.displayName() + "». Отправить на него технический ZIP по домашней сети?")
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Отправить", (dialog, which) -> sendDiagnosticsToPc(receiver))
                .show();
    }
    private void sendDiagnosticsToPc(DiagnosticsReceiverDiscovery.Receiver receiver) {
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
                URL url = new URL("http://" + receiver.host + ":" + receiver.port + "/upload");
                connection = (HttpURLConnection) url.openConnection();
                connection.setRequestMethod("POST");
                connection.setConnectTimeout(7000);
                connection.setReadTimeout(20000);
                connection.setDoOutput(true);
                connection.setUseCaches(false);
                connection.setFixedLengthStreamingMode(archive.length());
                connection.setRequestProperty("Content-Type", "application/zip");
                connection.setRequestProperty("X-Sofa-Pin", receiver.pin);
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
        receiverDiscoveryExecutor.shutdownNow();
        diagnosticExecutor.shutdown();
        super.onDestroy();
    }
}
