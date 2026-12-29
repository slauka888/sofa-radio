package com.sofaradio.tv;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.Gravity;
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

    private final ExecutorService diagnosticExecutor = Executors.newSingleThreadExecutor();
    private RoomHostService roomService;
    private boolean serviceBound;
    private TextView statusView;
    private TextView addressView;
    private TextView nowPlayingView;
    private TextView queueView;
    private ImageView qrView;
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

        statusView = text("Запускаем службу комнаты…", 16, Color.rgb(181, 243, 109));
        root.addView(statusView);

        addressView = text("Телевизор и телефон должны быть подключены к одной домашней Wi-Fi сети.", 16, Color.WHITE);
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
        play.setOnClickListener(v -> {
            if (roomService != null) roomService.togglePlayback();
        });
        root.addView(play);

        Button next = button("Следующий трек ⏭");
        next.setOnClickListener(v -> {
            if (roomService != null) roomService.nextTrack();
        });
        root.addView(next);

        nowPlayingView = text("Сейчас играет: ничего", 18, Color.WHITE);
        nowPlayingView.setPadding(0, dp(16), 0, dp(6));
        root.addView(nowPlayingView);

        queueView = text("Очередь пока пуста", 14, Color.LTGRAY);
        root.addView(queueView);

        TextView privacy = text("Комната работает отдельной системной службой и остаётся доступной после нажатия «Домой». При сворачивании приложения музыка ставится на паузу. Вся связь — только внутри домашней сети.", 13, Color.GRAY);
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

    @Override
    public void onRoomStateChanged(RoomHostService service) {
        renderRoomState(service);
    }

    private void renderRoomState(RoomHostService service) {
        if (statusView == null || service == null) return;
        String status = service.getStatus();
        statusView.setText(status + "\nНайдено приложений-пультов: " + service.getDiscoveredPhoneCount()
                + " · Подключено пультов: " + service.getClientCount());
        String url = service.getLocalUrl();
        if (url.isEmpty()) {
            addressView.setText("Локальный Wi-Fi адрес пока не найден. Проверьте подключение телевизора к сети.");
            qrView.setImageBitmap(null);
            lastQrUrl = "";
        } else {
            addressView.setText(url + "\nТелефон с Sofa Radio найдёт телевизор автоматически. QR-код — запасной способ входа.");
            if (!url.equals(lastQrUrl)) {
                qrView.setImageBitmap(makeQr(url));
                lastQrUrl = url;
            }
        }
        updateUi(service);
    }

    private void renderUnavailable() {
        if (statusView != null) statusView.setText("Подключаемся к системной службе комнаты…");
    }

    private void updateUi(RoomHostService service) {
        String title = service.getCurrentTrack();
        if (title.isEmpty()) title = "ничего";
        nowPlayingView.setText((service.getPlaying() ? "▶ Сейчас играет: " : "Ⅱ Сейчас выбрано: ") + title);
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
            if (statusView != null) statusView.setText("Ошибка добавления файла: " + error.getMessage());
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
        if (statusView != null) statusView.setText("Готовлю диагностический ZIP…");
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
                    if (statusView != null && !isFinishing()) statusView.setText("✓ Диагностика отправлена на компьютер по Wi-Fi.");
                });
            } catch (Exception error) {
                diagnostics.error("diagnostics.send_failed", error);
                runOnUiThread(() -> {
                    if (statusView != null && !isFinishing()) statusView.setText("Не удалось передать ZIP. Проверьте Wi-Fi, IP, код и Firewall ПК.");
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
