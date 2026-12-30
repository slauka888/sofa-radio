package com.sofaradio.tv;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.ClipData;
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
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.ProgressBar;

import androidx.core.content.FileProvider;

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

    private static final String QR_LANDING_URL = "https://slauka888.github.io/sofa-radio/qr/";
    private final ExecutorService diagnosticExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService receiverDiscoveryExecutor = Executors.newSingleThreadExecutor();
    private RoomHostService roomService;
    private boolean serviceBound;
    private boolean devicesPanelSelected;
    private TextView statusView;
    private TextView addressView;
    private TextView nowPlayingView;
    private TextView playbackStateView;
    private LinearLayout queueList;
    private ScrollView queueScroll;
    private TextView deviceSummaryView;
    private TextView connectedDevicesView;
    private ImageView qrView;
    private LinearLayout overviewPanel;
    private LinearLayout devicesPanel;
    private Button overviewTab;
    private Button devicesTab;
    private Button nextTrackButton;
    private boolean compactTvLayout;
    private String lastQrUrl = "";
    private AppUpdateHelper appUpdateHelper;
    private boolean openingVisualizer;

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
            Intent controllerIntent = new Intent(this, PhoneControllerActivity.class);
            Uri incomingLink = getIntent().getData();
            if (incomingLink != null) controllerIntent.setData(incomingLink);
            if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
                String previewUrl = getIntent().getStringExtra("sofaradio.debug.preview_url");
                if (previewUrl != null) {
                    controllerIntent.putExtra("sofaradio.debug.preview_url", previewUrl);
                }
            }
            startActivity(controllerIntent);
            finish();
            return;
        }
        appUpdateHelper = new AppUpdateHelper(this);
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
        if (appUpdateHelper != null) appUpdateHelper.onStart();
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
    protected void onResume() {
        super.onResume();
        // A translucent visualizer keeps this Activity visible, so onStop may not
        // run while the overlay is open. Clear the launch guard on return so a
        // later Home/background transition still follows the normal pause policy.
        openingVisualizer = false;
        if (appUpdateHelper != null) appUpdateHelper.onResume();
    }

    @Override
    protected void onStop() {
        if (appUpdateHelper != null) appUpdateHelper.onStop();
        if (roomService != null) {
            if (!openingVisualizer) roomService.pauseForBackground();
            roomService.detachObserver(this);
        }
        openingVisualizer = false;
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
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);

        DisplayMetrics displayMetrics = getResources().getDisplayMetrics();
        int screenWidthDp = Math.round(displayMetrics.widthPixels / displayMetrics.density);
        int screenHeightDp = Math.round(displayMetrics.heightPixels / displayMetrics.density);
        boolean compactHeight = screenHeightDp <= 420;
        compactTvLayout = compactHeight;
        int horizontalInsetDp = Math.max(compactHeight ? 12 : 18,
                Math.min(compactHeight ? 24 : 36, Math.round(screenWidthDp * 0.022f)));
        int queueHeightDp = compactHeight ? 212
                : Math.max(250, Math.min(420, Math.round(screenHeightDp * 0.38f)));
        int tabHeightDp = compactHeight ? 38 : 50;
        int transportHeightDp = compactHeight ? 46 : 58;
        int actionHeightDp = compactHeight ? 44 : 56;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(horizontalInsetDp), dp(compactHeight ? 7 : 18),
                dp(horizontalInsetDp), dp(compactHeight ? 8 : 16));
        root.setBackgroundColor(Color.rgb(10, 15, 21));
        scroll.addView(root);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(header, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout brandBlock = new LinearLayout(this);
        brandBlock.setOrientation(LinearLayout.VERTICAL);
        TextView brand = text("SOFA RADIO", compactHeight ? 20 : 28, Color.rgb(183, 239, 103));
        brand.setTypeface(null, Typeface.BOLD);
        brand.setLetterSpacing(0.08f);
        brandBlock.addView(brand);
        TextView brandSubtitle = text("LOCAL MUSIC ROOM  ·  TV HOST",
                compactHeight ? 8 : 11, Color.rgb(137, 151, 164));
        brandSubtitle.setTypeface(null, Typeface.BOLD);
        brandSubtitle.setLetterSpacing(0.08f);
        brandBlock.addView(brandSubtitle);
        header.addView(brandBlock);
        View headerSpacer = new View(this);
        header.addView(headerSpacer, new LinearLayout.LayoutParams(0, 1, 1f));

        statusView = text("Запускаем комнату…", compactHeight ? 10 : 14,
                Color.rgb(207, 242, 163));
        statusView.setTypeface(null, Typeface.BOLD);
        statusView.setMaxLines(2);
        statusView.setMaxWidth(dp(compactHeight ? 300 : 560));
        statusView.setPadding(dp(compactHeight ? 8 : 16), dp(compactHeight ? 5 : 10),
                dp(compactHeight ? 8 : 16), dp(compactHeight ? 5 : 10));
        statusView.setBackground(pillBackground(Color.rgb(30, 43, 33), Color.rgb(67, 92, 57)));
        header.addView(statusView);

        TextView intro = text("Музыка для общей комнаты",
                compactHeight ? 19 : 29, Color.WHITE);
        intro.setTypeface(null, Typeface.BOLD);
        intro.setMaxLines(1);
        intro.setEllipsize(TextUtils.TruncateAt.END);
        intro.setPadding(0, dp(compactHeight ? 7 : 18), 0, dp(2));
        root.addView(intro);
        TextView introHint = text("Управляй воспроизведением на телевизоре и подключай телефоны в домашней сети.",
                compactHeight ? 10 : 15, Color.rgb(147, 160, 173));
        introHint.setMaxLines(compactHeight ? 1 : 2);
        introHint.setEllipsize(TextUtils.TruncateAt.END);
        introHint.setPadding(0, 0, 0, dp(compactHeight ? 6 : 14));
        root.addView(introHint);

        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setPadding(0, 0, 0, dp(14));
        overviewTab = button("Обзор", false);
        devicesTab = button("Устройства", false);
        LinearLayout.LayoutParams tabParams = new LinearLayout.LayoutParams(0, dp(tabHeightDp), 1f);
        tabParams.setMargins(0, 0, dp(compactHeight ? 6 : 10), 0);
        tabs.addView(overviewTab, tabParams);
        tabs.addView(devicesTab, new LinearLayout.LayoutParams(0, dp(tabHeightDp), 1f));
        root.addView(tabs);

        overviewPanel = new LinearLayout(this);
        overviewPanel.setOrientation(LinearLayout.VERTICAL);
        root.addView(overviewPanel);

        LinearLayout dashboardRow = new LinearLayout(this);
        dashboardRow.setOrientation(LinearLayout.HORIZONTAL);
        dashboardRow.setGravity(Gravity.TOP);
        overviewPanel.addView(dashboardRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout playerColumn = new LinearLayout(this);
        playerColumn.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams playerColumnParams = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1.15f);
        playerColumnParams.setMargins(0, 0, dp(14), 0);
        dashboardRow.addView(playerColumn, playerColumnParams);

        LinearLayout playerCard = card();
        if (compactHeight) playerCard.setPadding(dp(12), dp(10), dp(12), dp(10));
        TextView nowLabel = text("СЕЙЧАС ИГРАЕТ", compactHeight ? 9 : 12,
                Color.rgb(173, 190, 165));
        nowLabel.setTypeface(null, Typeface.BOLD);
        nowLabel.setLetterSpacing(0.12f);
        playerCard.addView(nowLabel);
        nowPlayingView = text("Ничего не выбрано", compactHeight ? 20 : 29, Color.WHITE);
        nowPlayingView.setTypeface(null, Typeface.BOLD);
        nowPlayingView.setPadding(0, dp(compactHeight ? 4 : 8), 0, dp(2));
        nowPlayingView.setMaxLines(2);
        playerCard.addView(nowPlayingView);
        playbackStateView = text("Комната готова к воспроизведению",
                compactTvLayout ? 11 : 14, Color.rgb(167, 184, 193));
        playbackStateView.setPadding(0, 0, 0, dp(compactHeight ? 7 : 16));
        playerCard.addView(playbackStateView);

        LinearLayout transport = new LinearLayout(this);
        transport.setOrientation(LinearLayout.HORIZONTAL);
        Button previous = button("⏮  Назад", false);
        previous.setContentDescription("Предыдущий трек");
        previous.setOnClickListener(v -> { if (roomService != null) roomService.previousTrack(); });
        Button play = button("▶  Играть / Пауза", true);
        play.setOnClickListener(v -> { if (roomService != null) roomService.togglePlayback(); });
        Button next = button("Далее  ⏭", false);
        nextTrackButton = next;
        next.setContentDescription("Следующий трек");
        next.setOnClickListener(v -> { if (roomService != null) roomService.nextTrack(); });
        LinearLayout.LayoutParams transportParams = new LinearLayout.LayoutParams(0,
                dp(transportHeightDp), 1f);
        transportParams.setMargins(0, 0, dp(compactHeight ? 5 : 10), 0);
        transport.addView(previous, transportParams);
        LinearLayout.LayoutParams playParams = new LinearLayout.LayoutParams(0,
                dp(transportHeightDp), 1.2f);
        playParams.setMargins(0, 0, dp(compactHeight ? 5 : 10), 0);
        transport.addView(play, playParams);
        transport.addView(next, new LinearLayout.LayoutParams(0, dp(transportHeightDp), 1f));
        playerCard.addView(transport);
        playerColumn.addView(playerCard);

        Button visualizerButton = button("Визуализатор", false);
        visualizerButton.setContentDescription("Открыть полноэкранный музыкальный визуализатор");
        visualizerButton.setOnClickListener(v -> {
            if (roomService != null) roomService.getDiagnostics().info("visualizer.launch_requested");
            openingVisualizer = true;
            try {
                startActivity(new Intent(MainActivity.this, VisualizerActivity.class));
            } catch (RuntimeException error) {
                openingVisualizer = false;
                if (roomService != null) roomService.getDiagnostics().error("visualizer.launch_failed", error);
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("Не удалось открыть визуализатор")
                        .setMessage("Android TV не смог запустить экран визуализации. Проверь обновление приложения и попробуй ещё раз.")
                        .setPositiveButton("Понятно", null)
                        .show();
            }
        });

        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        actionRow.setPadding(0, dp(compactHeight ? 6 : 12), 0, dp(2));
        Button add = button("＋  Музыка", true);
        add.setContentDescription("Добавить музыку");
        add.setOnClickListener(v -> openAudioPicker());
        LinearLayout.LayoutParams actionParams = new LinearLayout.LayoutParams(0, dp(actionHeightDp), 1f);
        actionParams.setMargins(0, 0, dp(6), 0);
        actionRow.addView(add, actionParams);
        actionRow.addView(visualizerButton, new LinearLayout.LayoutParams(0, dp(actionHeightDp), 1f));
        playerColumn.addView(actionRow);

        overviewTab.setNextFocusDownId(previous.getId());
        previous.setNextFocusUpId(overviewTab.getId());
        previous.setNextFocusDownId(add.getId());
        add.setNextFocusUpId(previous.getId());
        add.setNextFocusRightId(visualizerButton.getId());
        visualizerButton.setNextFocusLeftId(add.getId());
        play.setNextFocusDownId(add.getId());
        next.setNextFocusUpId(overviewTab.getId());

        TextView privacy = text("Только домашняя сеть  ·  без облачного сервера",
                12, Color.rgb(119, 132, 145));
        privacy.setPadding(dp(2), dp(compactHeight ? 2 : 10), dp(2), 0);
        if (!compactHeight) playerColumn.addView(privacy);

        LinearLayout queueCard = card();
        if (compactHeight) queueCard.setPadding(dp(10), dp(10), dp(10), dp(10));
        LinearLayout.LayoutParams queueCardParams = new LinearLayout.LayoutParams(0,
                dp(queueHeightDp), 0.85f);
        dashboardRow.addView(queueCard, queueCardParams);
        TextView queueTitle = text("ОЧЕРЕДЬ ВОСПРОИЗВЕДЕНИЯ",
                compactHeight ? 9 : 12, Color.rgb(173, 190, 165));
        queueTitle.setTypeface(null, Typeface.BOLD);
        queueTitle.setLetterSpacing(0.12f);
        queueCard.addView(queueTitle);

        queueScroll = new ScrollView(this);
        queueScroll.setFillViewport(false);
        queueScroll.setVerticalScrollBarEnabled(true);
        queueScroll.setClipToPadding(false);
        queueScroll.setFocusable(false);
        queueScroll.setId(View.generateViewId());
        queueScroll.setPadding(dp(4), dp(6), dp(4), dp(4));
        queueList = new LinearLayout(this);
        queueList.setOrientation(LinearLayout.VERTICAL);
        queueScroll.addView(queueList, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        queueCard.addView(queueScroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        devicesPanel = new LinearLayout(this);
        devicesPanel.setOrientation(LinearLayout.VERTICAL);
        devicesPanel.setVisibility(View.GONE);
        root.addView(devicesPanel);

        deviceSummaryView = text("Подключено пультов: 0 · Обнаружено приложений: 0", 17, Color.WHITE);
        deviceSummaryView.setTypeface(null, Typeface.BOLD);
        deviceSummaryView.setPadding(dp(2), 0, 0, dp(10));
        devicesPanel.addView(deviceSummaryView);

        LinearLayout deviceContent = new LinearLayout(this);
        deviceContent.setOrientation(LinearLayout.HORIZONTAL);
        devicesPanel.addView(deviceContent, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(400)));

        LinearLayout connectedCard = card();
        LinearLayout.LayoutParams connectedParams = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        connectedParams.setMargins(0, 0, dp(12), 0);
        deviceContent.addView(connectedCard, connectedParams);
        TextView connectedTitle = text("В КОМНАТЕ СЕЙЧАС", 12, Color.rgb(173, 190, 165));
        connectedTitle.setTypeface(null, Typeface.BOLD);
        connectedTitle.setLetterSpacing(0.12f);
        connectedCard.addView(connectedTitle);
        connectedDevicesView = text("Пока нет подключённых устройств.", 16, Color.rgb(221, 228, 233));
        connectedDevicesView.setPadding(0, dp(14), 0, 0);
        connectedCard.addView(connectedDevicesView);

        LinearLayout qrCard = card();
        deviceContent.addView(qrCard, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.MATCH_PARENT, 1f));
        TextView qrTitle = text("ПОДКЛЮЧИТЬ ТЕЛЕФОН", 12, Color.rgb(173, 190, 165));
        qrTitle.setTypeface(null, Typeface.BOLD);
        qrTitle.setLetterSpacing(0.12f);
        qrCard.addView(qrTitle);
        TextView qrHint = text("Сканируй QR телефоном: можно подключиться к этой комнате или скачать обычную либо тестовую версию.",
                14, Color.rgb(221, 228, 233));
        qrHint.setPadding(0, dp(8), 0, dp(8));
        qrCard.addView(qrHint);

        qrView = new ImageView(this);
        qrView.setAdjustViewBounds(true);
        qrView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        qrView.setBackgroundColor(Color.WHITE);
        qrView.setPadding(dp(8), dp(8), dp(8), dp(8));
        qrView.setFocusable(false);
        LinearLayout.LayoutParams qrParams = new LinearLayout.LayoutParams(dp(190), dp(190));
        qrParams.gravity = Gravity.CENTER_HORIZONTAL;
        qrParams.setMargins(0, dp(4), 0, dp(12));
        qrCard.addView(qrView, qrParams);
        qrView.setImageBitmap(makeQr(QR_LANDING_URL));
        lastQrUrl = QR_LANDING_URL;

        addressView = text("", 12, Color.rgb(168, 180, 190));
        qrCard.addView(addressView);
        TextView lanHint = text(getString(R.string.tv_lan_connection_hint), 13, Color.rgb(119, 132, 145));
        lanHint.setPadding(dp(2), dp(14), dp(2), 0);
        devicesPanel.addView(lanHint);

        TextView toolsTitle = text("ДИАГНОСТИКА И ОБНОВЛЕНИЕ", 12, Color.rgb(173, 190, 165));
        toolsTitle.setTypeface(null, Typeface.BOLD);
        toolsTitle.setLetterSpacing(0.12f);
        toolsTitle.setPadding(0, dp(20), 0, dp(8));
        devicesPanel.addView(toolsTitle);

        LinearLayout toolsRow = new LinearLayout(this);
        toolsRow.setOrientation(LinearLayout.HORIZONTAL);
        Button diagnosticsButton = button("Отправить отчёт", true);
        diagnosticsButton.setContentDescription("Подготовить диагностический отчёт для отправки по электронной почте");
        diagnosticsButton.setOnClickListener(v -> sendDiagnosticsByEmail());
        Button pcDiagnosticsButton = button("Диагностика на ПК", false);
        pcDiagnosticsButton.setOnClickListener(v -> discoverDiagnosticsReceiver());
        Button updateButton = button("Проверить обновление", false);
        updateButton.setOnClickListener(v -> appUpdateHelper.checkForUpdates());
        LinearLayout.LayoutParams toolParams = new LinearLayout.LayoutParams(0, dp(54), 1f);
        toolParams.setMargins(0, 0, dp(6), 0);
        toolsRow.addView(diagnosticsButton, toolParams);
        LinearLayout.LayoutParams pcToolParams = new LinearLayout.LayoutParams(0, dp(54), 1f);
        pcToolParams.setMargins(0, 0, dp(6), 0);
        toolsRow.addView(pcDiagnosticsButton, pcToolParams);
        toolsRow.addView(updateButton, new LinearLayout.LayoutParams(0, dp(54), 1f));
        devicesPanel.addView(toolsRow);
        devicesTab.setNextFocusDownId(diagnosticsButton.getId());
        diagnosticsButton.setNextFocusUpId(devicesTab.getId());
        diagnosticsButton.setNextFocusRightId(pcDiagnosticsButton.getId());
        pcDiagnosticsButton.setNextFocusLeftId(diagnosticsButton.getId());
        pcDiagnosticsButton.setNextFocusRightId(updateButton.getId());
        updateButton.setNextFocusLeftId(pcDiagnosticsButton.getId());

        overviewTab.setOnClickListener(v -> showPanel(false));
        devicesTab.setOnClickListener(v -> showPanel(true));
        showPanel(false);
        setContentView(scroll);
        applyBrandTypeface();
        overviewTab.post(() -> overviewTab.requestFocus());
    }

    private void applyBrandTypeface() {
        try {
            Typeface bundled = Typeface.createFromAsset(getAssets(), "fonts/plus-jakarta-sans.ttf");
            applyBrandTypefaceRecursively(findViewById(android.R.id.content), bundled);
        } catch (RuntimeException error) {
            // Keep the system font as a safe fallback if the bundled face cannot be loaded.
        }
    }

    private void applyBrandTypefaceRecursively(View view, Typeface bundled) {
        if (view instanceof TextView) {
            TextView textView = (TextView) view;
            int style = textView.getTypeface() == null ? Typeface.NORMAL : textView.getTypeface().getStyle();
            textView.setTypeface(Typeface.create(bundled, style));
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                applyBrandTypefaceRecursively(group.getChildAt(i), bundled);
            }
        }
    }

    private LinearLayout card() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(22), dp(20), dp(22), dp(20));
        GradientDrawable background = new GradientDrawable();
        background.setShape(GradientDrawable.RECTANGLE);
        background.setCornerRadius(dp(18));
        background.setColor(Color.argb(190, 20, 28, 36));
        background.setStroke(dp(1), Color.rgb(42, 55, 66));
        layout.setBackground(background);
        return layout;
    }

    private GradientDrawable pillBackground(int fill, int stroke) {
        GradientDrawable background = new GradientDrawable();
        background.setShape(GradientDrawable.RECTANGLE);
        background.setCornerRadius(dp(24));
        background.setColor(fill);
        background.setStroke(dp(1), stroke);
        return background;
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

    private Button button(String value, boolean primary) {
        Button button = new Button(this);
        button.setId(View.generateViewId());
        button.setText(value);
        button.setTextSize(compactTvLayout ? 12 : 15);
        button.setTypeface(null, Typeface.BOLD);
        button.setAllCaps(false);
        button.setFocusable(true);
        button.setFocusableInTouchMode(false);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(dp(compactTvLayout ? 40 : 52));
        button.setMaxLines(2);
        button.setEllipsize(TextUtils.TruncateAt.END);
        button.setPadding(dp(compactTvLayout ? 7 : 12), dp(compactTvLayout ? 3 : 6),
                dp(compactTvLayout ? 7 : 12), dp(compactTvLayout ? 3 : 6));

        int[][] states = new int[][] {
                new int[] { android.R.attr.state_focused },
                new int[] { android.R.attr.state_activated },
                new int[] { android.R.attr.state_pressed },
                new int[] {}
        };
        int accent = Color.rgb(183, 239, 103);
        int base = primary ? accent : Color.rgb(31, 42, 52);
        StateListDrawable backgrounds = new StateListDrawable();
        backgrounds.addState(states[0], buttonBackground(accent, Color.WHITE, dp(2)));
        backgrounds.addState(states[1], buttonBackground(accent, accent, dp(1)));
        backgrounds.addState(states[2], buttonBackground(Color.rgb(125, 174, 73), accent, dp(1)));
        backgrounds.addState(states[3], buttonBackground(base,
                primary ? accent : Color.rgb(57, 72, 84), dp(1)));
        button.setBackground(backgrounds);
        button.setTextColor(new ColorStateList(states, new int[] {
                Color.rgb(12, 18, 23),
                Color.rgb(12, 18, 23),
                Color.WHITE,
                primary ? Color.rgb(12, 18, 23) : Color.WHITE
        }));
        button.setOnFocusChangeListener((view, focused) -> {
            float scale = focused ? 1.025f : 1.0f;
            view.animate().scaleX(scale).scaleY(scale).setDuration(110).start();
        });
        return button;
    }
    private GradientDrawable buttonBackground(int fill, int stroke, int strokeWidth) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.RECTANGLE);
        drawable.setCornerRadius(dp(14));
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
            addressView.setText(getString(R.string.tv_qr_address, QR_LANDING_URL, localUrl));
        }
        // Room credentials travel only in the URL fragment. Browsers do not send
        // fragments to GitHub Pages; the landing page uses it only for the join action.
        String qrUrl = localUrl.isEmpty()
                ? QR_LANDING_URL : QR_LANDING_URL + "#room=" + Uri.encode(localUrl);
        if (!qrUrl.equals(lastQrUrl)) {
            Bitmap nextQr = makeQr(qrUrl);
            if (nextQr != null) {
                qrView.setImageBitmap(nextQr);
                lastQrUrl = qrUrl;
            }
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
        nowPlayingView.setText(title);
        String playbackLabel = service.getPlaying() ? "Сейчас воспроизводится"
                : service.getPlaybackRequested() ? "Подготавливаем воспроизведение" : "Пауза · готово к запуску";
        playbackStateView.setText(playbackLabel);

        ArrayList<String> titles = service.getQueueTitles();
        ArrayList<String> formats = service.getQueueFormats();
        int currentIndex = service.getCurrentIndex();
        View focused = getCurrentFocus();
        int focusedIndex = focused != null && focused.getTag() instanceof Integer
                ? (Integer) focused.getTag() : -1;
        queueList.removeAllViews();

        if (titles.isEmpty()) {
            TextView empty = text("Очередь пока пуста", compactTvLayout ? 12 : 15,
                    Color.rgb(167, 184, 193));
            empty.setPadding(dp(8), dp(compactTvLayout ? 8 : 16), dp(8), dp(8));
            queueList.addView(empty, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            return;
        }

        for (int i = 0; i < titles.size(); i++) {
            final int index = i;
            boolean current = i == currentIndex;
            String format = i < formats.size() ? formats.get(i) : "AUDIO";
            String label = (current ? "▶  " : String.format(Locale.ROOT, "%02d  ", i + 1))
                    + titles.get(i) + "   ·   " + format;
            Button track = button(label, false);
            track.setTag(index);
            track.setActivated(current);
            track.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            track.setTextSize(compactTvLayout ? 11 : 14);
            track.setMaxLines(2);
            track.setContentDescription("Воспроизвести трек " + (i + 1) + ": " + titles.get(i));
            track.setOnClickListener(v -> service.playQueueItem(index));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(compactTvLayout ? 46 : 56));
            params.setMargins(0, 0, 0, dp(compactTvLayout ? 3 : 6));
            queueList.addView(track, params);
            if (index == 0 && nextTrackButton != null) {
                nextTrackButton.setNextFocusRightId(track.getId());
                track.setNextFocusLeftId(nextTrackButton.getId());
            }
            if (index == focusedIndex) track.post(track::requestFocus);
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

    private void sendDiagnosticsByEmail() {
        if (roomService == null) {
            if (statusView != null) statusView.setText("Служба комнаты пока не подключена.");
            return;
        }
        if (statusView != null) statusView.setText("Готовим диагностический ZIP…");
        JSONObject summary = roomService.buildDiagnosticsSummary();
        DiagnosticsLog diagnostics = roomService.getDiagnostics();
        diagnosticExecutor.execute(() -> {
            File archive = new File(getCacheDir(), "sofa-radio-diagnostics.zip");
            try {
                diagnostics.exportZip(archive, summary);
                Uri attachment = FileProvider.getUriForFile(
                        MainActivity.this,
                        getPackageName() + ".diagnostics.provider",
                        archive);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    try {
                        Intent email = new Intent(Intent.ACTION_SEND);
                        email.setType("application/zip");
                        email.putExtra(Intent.EXTRA_SUBJECT, "Sofa Radio — диагностический отчёт");
                        email.putExtra(Intent.EXTRA_TEXT,
                                "Диагностический отчёт Sofa Radio во вложении.\n"
                                + "Отправка выполняется вручную после подтверждения в почтовом приложении.");
                        email.putExtra(Intent.EXTRA_STREAM, attachment);
                        email.setClipData(ClipData.newUri(
                                getContentResolver(), "Sofa Radio diagnostics", attachment));
                        email.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        diagnostics.info("diagnostics.email_composer_opened");
                        startActivity(Intent.createChooser(email, "Отправить диагностический отчёт"));
                        if (statusView != null) statusView.setText(
                                "Отчёт подготовлен. Проверь адрес и нажми «Отправить» в почте.");
                    } catch (Exception error) {
                        diagnostics.error("diagnostics.email_share_failed", error);
                        if (statusView != null) statusView.setText(
                                "Не удалось открыть почтовое приложение. Проверь, что установлена почта.");
                    }
                });
            } catch (Exception error) {
                diagnostics.error("diagnostics.email_archive_failed", error);
                runOnUiThread(() -> {
                    if (statusView != null && !isFinishing()) {
                        statusView.setText("Не удалось собрать диагностический отчёт.");
                    }
                });
            }
        });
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
        searching.setOnCancelListener(ignored -> cancelled.set(true));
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
                connection = (HttpURLConnection) receiver.network.openConnection(url);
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
        if (appUpdateHelper != null) appUpdateHelper.onDestroy();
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
