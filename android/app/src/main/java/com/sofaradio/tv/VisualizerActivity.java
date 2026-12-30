package com.sofaradio.tv;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.ColorDrawable;
import android.media.audiofx.Visualizer;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import android.os.IBinder;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class VisualizerActivity extends Activity implements RoomHostService.Observer {
    private static final int REQUEST_AUDIO_CAPTURE = 702;
    private static final String SETTINGS_PREFS = "sofa_visualizer_settings";

    private RoomHostService roomService;
    private boolean serviceBound;
    private Visualizer visualizer;
    private int attachedSessionId = -1;
    private boolean permissionRequested;
    private VisualizerCanvas visualizerCanvas;
    private TextView trackLabel;
    private TextView statusLabel;
    private Button sceneButton;
    private Button settingsButton;
    private Button downloadButton;
    private LinearLayout overlayHeader;
    private LinearLayout overlayFooter;
    private SharedPreferences settings;
    private boolean backgroundMode = true;
    private boolean showTrackInfo = true;
    private int brightness = 85;
    private int overlayOpacity = 72;
    private float fftSensitivity = 1.0f;
    private int savedSceneIndex;
    private ProgressBar downloadProgress;
    private ExecutorService downloadExecutor;
    private final Handler visualizerHandler = new Handler(Looper.getMainLooper());
    private Runnable noSignalTimeout;
    private boolean firstFftLogged;
    private DiagnosticsLog diagnostics;

    private final ServiceConnection serviceConnection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder binder) {
            RoomHostService.LocalBinder local = (RoomHostService.LocalBinder) binder;
            roomService = local.getService();
            diagnostics.info("visualizer.room_service_connected");
            roomService.attachObserver(VisualizerActivity.this);
            renderRoomState(roomService);
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            if (roomService != null) roomService.detachObserver(VisualizerActivity.this);
            roomService = null;
            diagnostics.warn("visualizer.room_service_disconnected");
            releaseVisualizer();
            setStatus("Соединение с музыкальной комнатой потеряно");
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        enterImmersiveMode();
        downloadExecutor = Executors.newSingleThreadExecutor();
        diagnostics = new DiagnosticsLog(this);
        settings = getSharedPreferences(SETTINGS_PREFS, MODE_PRIVATE);
        loadVisualizerSettings();
        diagnostics.info("visualizer.activity_created");
        buildScreen();
        visualizerCanvas.addDownloadedPresets(VisualizerPresetStore.readDownloaded(this));
        visualizerCanvas.selectScene(savedSceneIndex);
        updateSceneButton();
        visualizerCanvas.setBackgroundMode(backgroundMode);
        visualizerCanvas.setSensitivity(fftSensitivity);
        visualizerCanvas.setBrightness(brightness / 100f);
        applyOverlayStyle();
        applyTrackInfoVisibility();
        updateFocusForMode();
        requestAudioPermissionWhenNeeded();
    }

    @Override
    protected void onStart() {
        super.onStart();
        Intent service = new Intent(this, RoomHostService.class);
        serviceBound = bindService(service, serviceConnection, BIND_AUTO_CREATE);
    }

    @Override
    protected void onStop() {
        if (roomService != null) roomService.detachObserver(this);
        releaseVisualizer();
        if (serviceBound) {
            try { unbindService(serviceConnection); } catch (IllegalArgumentException ignored) { }
            serviceBound = false;
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        releaseVisualizer();
        if (downloadExecutor != null) downloadExecutor.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (roomService != null) roomService.pauseForBackground();
    }

    @Override
    public void onBackPressed() {
        finish();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (backgroundMode && event.getRepeatCount() == 0) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                    || keyCode == KeyEvent.KEYCODE_ENTER
                    || keyCode == KeyEvent.KEYCODE_MENU
                    || keyCode == KeyEvent.KEYCODE_SETTINGS) {
                showSettings();
                return true;
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                    || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    visualizerCanvas.previousScene();
                } else {
                    visualizerCanvas.nextScene();
                }
                settings.edit().putInt("scene_index", visualizerCanvas.getSceneIndex()).apply();
                return true;
            }
        }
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
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) enterImmersiveMode();
    }

    private void enterImmersiveMode() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    private void buildScreen() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.TRANSPARENT);

        visualizerCanvas = new VisualizerCanvas(this);
        root.addView(visualizerCanvas, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        LinearLayout header = new LinearLayout(this);
        overlayHeader = header;
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(dp(34), dp(24), dp(34), dp(8));
        header.setBackgroundColor(Color.argb(150, 7, 9, 20));
        TextView brand = label("SOFA RADIO   /   VISUALIZER", 13, Color.rgb(183, 239, 103));
        brand.setLetterSpacing(0.16f);
        brand.setTypeface(null, android.graphics.Typeface.BOLD);
        header.addView(brand);
        trackLabel = label("Ждём музыку…", 22, Color.WHITE);
        trackLabel.setTypeface(null, android.graphics.Typeface.BOLD);
        trackLabel.setPadding(0, dp(6), 0, 0);
        header.addView(trackLabel);
        trackLabel.setVisibility(showTrackInfo ? View.VISIBLE : View.GONE);
        FrameLayout.LayoutParams headerParams = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP);
        root.addView(header, headerParams);

        LinearLayout footer = new LinearLayout(this);
        overlayFooter = footer;
        footer.setOrientation(LinearLayout.VERTICAL);
        footer.setPadding(dp(16), dp(10), dp(16), dp(18));
        footer.setBackgroundColor(Color.argb(170, 7, 9, 20));

        statusLabel = label("Визуализация ждёт аудиосессию плеера", 13, Color.rgb(205, 211, 232));
        statusLabel.setGravity(Gravity.CENTER);
        statusLabel.setPadding(0, 0, 0, dp(8));
        footer.addView(statusLabel, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        downloadProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        downloadProgress.setMax(100);
        downloadProgress.setProgress(0);
        downloadProgress.setVisibility(View.GONE);
        LinearLayout.LayoutParams progressParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(4));
        progressParams.setMargins(dp(80), 0, dp(80), dp(8));
        footer.addView(downloadProgress, progressParams);

        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        sceneButton = actionButton("Следующая сцена");
        sceneButton.setOnClickListener(v -> {
            visualizerCanvas.nextScene();
            settings.edit().putInt("scene_index", visualizerCanvas.getSceneIndex()).apply();
            updateSceneButton();
        });
        settingsButton = actionButton("Настройки");
        settingsButton.setOnClickListener(v -> showSettings());
        downloadButton = actionButton("Набор сцен");
        downloadButton.setOnClickListener(v -> downloadExtraScenes());
        Button closeButton = actionButton("Закрыть");
        closeButton.setOnClickListener(v -> finish());

        LinearLayout.LayoutParams sceneParams = new LinearLayout.LayoutParams(0, dp(56), 1f);
        sceneParams.setMargins(dp(4), 0, dp(4), 0);
        LinearLayout.LayoutParams settingsParams = new LinearLayout.LayoutParams(0, dp(56), 0.9f);
        settingsParams.setMargins(dp(4), 0, dp(4), 0);
        LinearLayout.LayoutParams downloadParams = new LinearLayout.LayoutParams(0, dp(56), 1f);
        downloadParams.setMargins(dp(4), 0, dp(4), 0);
        LinearLayout.LayoutParams closeParams = new LinearLayout.LayoutParams(0, dp(56), 0.66f);
        closeParams.setMargins(dp(4), 0, dp(4), 0);
        actions.addView(sceneButton, sceneParams);
        actions.addView(settingsButton, settingsParams);
        actions.addView(downloadButton, downloadParams);
        actions.addView(closeButton, closeParams);
        footer.addView(actions);
        FrameLayout.LayoutParams footerParams = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM);
        root.addView(footer, footerParams);

        setContentView(root);
        updateSceneButton();
    }

    private void loadVisualizerSettings() {
        backgroundMode = settings.getBoolean("background_mode", true);
        showTrackInfo = settings.getBoolean("show_track_info", true);
        brightness = Math.max(30, Math.min(100, settings.getInt("brightness", 85)));
        overlayOpacity = Math.max(0, Math.min(100, settings.getInt("overlay_opacity", 45)));
        fftSensitivity = Math.max(0.5f, Math.min(2.5f,
                settings.getFloat("fft_sensitivity", 1.0f)));
        savedSceneIndex = Math.max(0, settings.getInt("scene_index", 0));
    }

    private int panelAlpha() {
        return 218 - (overlayOpacity * 185 / 100);
    }

    private void applyOverlayStyle() {
        int alpha = panelAlpha();
        int visibility = backgroundMode ? View.GONE : View.VISIBLE;
        if (overlayHeader != null) {
            overlayHeader.setVisibility(visibility);
            overlayHeader.setBackgroundColor(Color.argb(alpha, 7, 9, 20));
        }
        if (overlayFooter != null) {
            overlayFooter.setVisibility(visibility);
            overlayFooter.setBackgroundColor(Color.argb(Math.min(235, alpha + 18), 7, 9, 20));
        }
    }

    private void updateFocusForMode() {
        if (backgroundMode) {
            if (visualizerCanvas != null) {
                visualizerCanvas.setFocusable(true);
                visualizerCanvas.setFocusableInTouchMode(true);
                visualizerCanvas.requestFocus();
            }
        } else if (sceneButton != null) {
            if (visualizerCanvas != null) {
                visualizerCanvas.setFocusable(false);
                visualizerCanvas.setFocusableInTouchMode(false);
            }
            sceneButton.post(sceneButton::requestFocus);
        }
    }

    private void applyTrackInfoVisibility() {
        if (trackLabel != null) {
            trackLabel.setVisibility(showTrackInfo ? View.VISIBLE : View.GONE);
        }
    }

    private void setBackgroundMode(boolean enabled) {
        backgroundMode = enabled;
        settings.edit().putBoolean("background_mode", enabled).apply();
        if (visualizerCanvas != null) visualizerCanvas.setBackgroundMode(enabled);
        applyOverlayStyle();
        diagnostics.info(enabled
                ? "visualizer.mode_room_backdrop" : "visualizer.mode_fullscreen");
        setStatus(enabled ? "Визуализатор работает фоном под интерфейсом комнаты"
                : "Полноэкранный режим визуализатора");
    }

    private void setSensitivity(float value) {
        fftSensitivity = Math.max(0.5f, Math.min(2.5f, value));
        settings.edit().putFloat("fft_sensitivity", fftSensitivity).apply();
        if (visualizerCanvas != null) visualizerCanvas.setSensitivity(fftSensitivity);
    }

    private void setBrightness(int value) {
        brightness = Math.max(30, Math.min(100, value));
        settings.edit().putInt("brightness", brightness).apply();
        if (visualizerCanvas != null) visualizerCanvas.setBrightness(brightness / 100f);
    }

    private void setOverlayOpacity(int value) {
        overlayOpacity = Math.max(0, Math.min(100, value));
        settings.edit().putInt("overlay_opacity", overlayOpacity).apply();
        applyOverlayStyle();
    }

    private void showSettings() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(true);
        scroll.setScrollbarFadingEnabled(false);
        scroll.setSmoothScrollingEnabled(true);
        final boolean[] settingsScrollLogged = {false};
        scroll.setOnScrollChangeListener((view, scrollX, scrollY, oldScrollX, oldScrollY) -> {
            if (scrollY > 0 && !settingsScrollLogged[0]) {
                settingsScrollLogged[0] = true;
                diagnostics.info("visualizer.settings_scrolled");
            }
        });
        scroll.setBackgroundColor(Color.rgb(16, 22, 34));
        scroll.setFocusable(true);
        scroll.setFocusableInTouchMode(true);
        int scrollHeight = Math.round(getResources().getDisplayMetrics().heightPixels * 0.62f);
        scroll.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, scrollHeight));
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(14), dp(8), dp(14), dp(12));
        scroll.addView(content);
        TextView modeTitle = label("РЕЖИМ ОТОБРАЖЕНИЯ", 12, Color.rgb(183, 239, 103));
        modeTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        modeTitle.setPadding(0, dp(4), 0, dp(6));
        content.addView(modeTitle);

        RadioGroup modeGroup = new RadioGroup(this);
        modeGroup.setOrientation(LinearLayout.VERTICAL);
        RadioButton backdropMode = new RadioButton(this);
        backdropMode.setId(View.generateViewId());
        backdropMode.setText("Фон комнаты — интерфейс остаётся поверх визуала");
        backdropMode.setTextColor(Color.WHITE);
        backdropMode.setTextSize(14);
        RadioButton fullscreenMode = new RadioButton(this);
        fullscreenMode.setId(View.generateViewId());
        fullscreenMode.setText("Чистый полный экран — только визуализация");
        fullscreenMode.setTextColor(Color.WHITE);
        fullscreenMode.setTextSize(14);
        modeGroup.addView(backdropMode);
        modeGroup.addView(fullscreenMode);
        backdropMode.setChecked(backgroundMode);
        fullscreenMode.setChecked(!backgroundMode);
        modeGroup.setOnCheckedChangeListener((group, checkedId) ->
                setBackgroundMode(checkedId == backdropMode.getId()));
        content.addView(modeGroup);

        TextView sceneTitle = label("СЦЕНА", 12, Color.rgb(183, 239, 103));
        sceneTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        sceneTitle.setPadding(0, dp(14), 0, dp(4));
        content.addView(sceneTitle);
        RadioGroup sceneGroup = new RadioGroup(this);
        sceneGroup.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < visualizerCanvas.getSceneCount(); i++) {
            RadioButton choice = new RadioButton(this);
            choice.setId(View.generateViewId());
            choice.setText(visualizerCanvas.getSceneName(i));
            choice.setTextColor(Color.WHITE);
            choice.setTextSize(14);
            sceneGroup.addView(choice);
            if (i == visualizerCanvas.getSceneIndex()) choice.setChecked(true);
            final int sceneIndex = i;
            choice.setOnClickListener(v -> {
                visualizerCanvas.selectScene(sceneIndex);
                updateSceneButton();
                settings.edit().putInt("scene_index", sceneIndex).apply();
            });
        }
        content.addView(sceneGroup);

        TextView sensitivityTitle = label("ЧУВСТВИТЕЛЬНОСТЬ К МУЗЫКЕ", 12,
                Color.rgb(183, 239, 103));
        sensitivityTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        sensitivityTitle.setPadding(0, dp(14), 0, dp(2));
        content.addView(sensitivityTitle);
        TextView sensitivityValue = label("", 13, Color.WHITE);
        content.addView(sensitivityValue);
        SeekBar sensitivityBar = new SeekBar(this);
        sensitivityBar.setMax(200);
        sensitivityBar.setProgress(Math.round((fftSensitivity - 0.5f) * 100f));
        sensitivityBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                float value = 0.5f + progress / 100f;
                sensitivityValue.setText(String.format(java.util.Locale.ROOT, "%.1f×", value));
                setSensitivity(value);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) { }
            @Override public void onStopTrackingTouch(SeekBar seekBar) { }
        });
        sensitivityValue.setText(String.format(java.util.Locale.ROOT, "%.1f×", fftSensitivity));
        content.addView(sensitivityBar);

        TextView brightnessTitle = label("ЯРКОСТЬ ВИЗУАЛА", 12,
                Color.rgb(183, 239, 103));
        brightnessTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        brightnessTitle.setPadding(0, dp(14), 0, dp(2));
        content.addView(brightnessTitle);
        TextView brightnessValue = label(brightness + "%", 13, Color.WHITE);
        content.addView(brightnessValue);
        SeekBar brightnessBar = new SeekBar(this);
        brightnessBar.setMax(70);
        brightnessBar.setProgress(brightness - 30);
        brightnessBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int value = progress + 30;
                brightnessValue.setText(value + "%");
                setBrightness(value);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) { }
            @Override public void onStopTrackingTouch(SeekBar seekBar) { }
        });
        content.addView(brightnessBar);

        TextView opacityTitle = label("ПРОЗРАЧНОСТЬ ПАНЕЛЕЙ", 12,
                Color.rgb(183, 239, 103));
        opacityTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        opacityTitle.setPadding(0, dp(14), 0, dp(2));
        content.addView(opacityTitle);
        TextView opacityValue = label(overlayOpacity + "%", 13, Color.WHITE);
        content.addView(opacityValue);
        SeekBar opacityBar = new SeekBar(this);
        opacityBar.setMax(100);
        opacityBar.setProgress(overlayOpacity);
        opacityBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                opacityValue.setText(progress + "%");
                setOverlayOpacity(progress);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) { }
            @Override public void onStopTrackingTouch(SeekBar seekBar) { }
        });
        content.addView(opacityBar);

        CheckBox trackInfo = new CheckBox(this);
        trackInfo.setText("Показывать название трека");
        trackInfo.setTextColor(Color.WHITE);
        trackInfo.setTextSize(14);
        trackInfo.setChecked(showTrackInfo);
        trackInfo.setOnCheckedChangeListener((button, checked) -> {
            showTrackInfo = checked;
            settings.edit().putBoolean("show_track_info", checked).apply();
            applyTrackInfoVisibility();
        });
        LinearLayout.LayoutParams checkParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        checkParams.setMargins(0, dp(12), 0, 0);
        content.addView(trackInfo, checkParams);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Настройки визуализатора")
                .setView(scroll)
                .setPositiveButton("Готово", null)
                .setNegativeButton("Закрыть", null)
                .create();
        dialog.setOnDismissListener(ignored -> updateFocusForMode());
        dialog.show();

        // Keep the settings panel inside the TV safe area and let the ScrollView
        // own the overflow instead of allowing the dialog to grow past the screen.
        int screenWidth = getResources().getDisplayMetrics().widthPixels;
        int screenHeight = getResources().getDisplayMetrics().heightPixels;
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(
                    new ColorDrawable(Color.rgb(16, 22, 34)));
            dialog.getWindow().setLayout(
                    Math.round(screenWidth * 0.78f),
                    Math.round(screenHeight * 0.84f));
        }
        ViewGroup.LayoutParams scrollParams = scroll.getLayoutParams();
        if (scrollParams != null) {
            scrollParams.height = scrollHeight;
            scroll.setLayoutParams(scrollParams);
        }
        int titleId = getResources().getIdentifier("alertTitle", "id", "android");
        TextView dialogTitle = titleId == 0 ? null : dialog.findViewById(titleId);
        if (dialogTitle != null) dialogTitle.setTextColor(Color.WHITE);
        Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        Button negative = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        if (positive != null) positive.setTextColor(Color.rgb(183, 239, 103));
        if (negative != null) negative.setTextColor(Color.rgb(205, 211, 232));
        diagnostics.info("visualizer.settings_opened");
    }

    private TextView label(String value, int size, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextColor(color);
        view.setTextSize(size);
        return view;
    }

    private Button actionButton(String value) {
        Button button = new Button(this);
        button.setText(value);
        button.setTextSize(14);
        button.setAllCaps(false);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMaxLines(1);
        button.setEllipsize(TextUtils.TruncateAt.END);
        button.setPadding(dp(8), dp(4), dp(8), dp(4));
        button.setTypeface(null, android.graphics.Typeface.BOLD);
        button.setTextColor(Color.WHITE);
        button.setFocusable(true);
        button.setMinHeight(dp(52));
        button.setBackgroundColor(Color.argb(172, 38, 42, 62));
        button.setOnFocusChangeListener((view, focused) -> {
            view.setScaleX(focused ? 1.04f : 1.0f);
            view.setScaleY(focused ? 1.04f : 1.0f);
            view.setBackgroundColor(focused
                    ? Color.argb(232, 75, 95, 76) : Color.argb(172, 38, 42, 62));
        });
        return button;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void requestAudioPermissionWhenNeeded() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED) {
            permissionRequested = true;
            diagnostics.info("visualizer.permission_granted");
            setStatus("Ждём аудиосессию плеера…");
            if (roomService != null) roomService.getDiagnostics().info("visualizer.permission_granted");
            attachVisualizerIfReady();
            return;
        }
        if (permissionRequested) return;
        permissionRequested = true;
        diagnostics.info("visualizer.permission_prompt_shown");
        new AlertDialog.Builder(this)
                .setTitle("Разрешение для визуализации")
                .setMessage("Android требует разрешение на аудиоданные, чтобы визуализировать звук именно из плеера Sofa Radio. Микрофон не записывается, звук не сохраняется и никуда не отправляется.")
                .setPositiveButton("Продолжить", (dialog, which) ->
                        requestPermissions(new String[] { Manifest.permission.RECORD_AUDIO },
                                REQUEST_AUDIO_CAPTURE))
                .setNegativeButton("Не сейчас", (dialog, which) ->
                        setStatus("Без разрешения визуал не сможет реагировать на музыку"))
                .show();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_AUDIO_CAPTURE) return;
        if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            if (roomService != null) roomService.getDiagnostics().info("visualizer.permission_granted");
            diagnostics.info("visualizer.permission_granted");
            setStatus("Разрешение получено. Подключаем звук плеера…");
            attachVisualizerIfReady();
        } else {
            diagnostics.warn("visualizer.permission_denied");
            if (roomService != null) roomService.getDiagnostics().warn("visualizer.permission_denied");
            setStatus("Нет разрешения на аудиоданные. Сцена работает в фоновом режиме без реакции на музыку.");
        }
    }

    @Override
    public void onRoomStateChanged(RoomHostService service) {
        renderRoomState(service);
    }

    private void renderRoomState(RoomHostService service) {
        String title = service.getCurrentTrack();
        diagnostics.info(title.isEmpty() ? "visualizer.room_empty" : "visualizer.room_track_available");
        trackLabel.setText(title.isEmpty() ? "Добавь музыку в общую очередь" : title);
        attachVisualizerIfReady();
    }

    private void attachVisualizerIfReady() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) return;
        if (roomService == null) return;
        int sessionId = roomService.getAudioSessionId();
        if (sessionId <= 0) {
            releaseVisualizer();
            diagnostics.warn("visualizer.audio_session_unavailable");
            setStatus("Запусти трек — пока показываем фоновую сцену без анализа звука");
            return;
        }
        if (visualizer != null && attachedSessionId == sessionId) return;

        releaseVisualizer();
        try {
            firstFftLogged = false;
            Visualizer effect = new Visualizer(sessionId);
            int[] range = Visualizer.getCaptureSizeRange();
            int captureSize = Math.min(1024, range[1]);
            captureSize = Math.max(range[0], captureSize);
            if (effect.setCaptureSize(captureSize) != Visualizer.SUCCESS) {
                effect.release();
                throw new IllegalStateException("Не удалось настроить размер аудиобуфера");
            }

            int captureRate = Math.min(Visualizer.getMaxCaptureRate(), 20000);
            int listenerStatus = effect.setDataCaptureListener(
                    new Visualizer.OnDataCaptureListener() {
                        @Override public void onWaveFormDataCapture(
                                Visualizer source, byte[] waveform, int samplingRate) {
                            visualizerCanvas.setWaveform(waveform);
                        }

                        @Override public void onFftDataCapture(
                                Visualizer source, byte[] fft, int samplingRate) {
                            visualizerCanvas.setFft(fft);
                            if (source == visualizer && !firstFftLogged) {
                                firstFftLogged = true;
                                diagnostics.info("visualizer.fft_signal_received");
                                visualizerHandler.removeCallbacks(noSignalTimeout);
                                visualizerCanvas.setAudioSignalAvailable(true);
                                if (roomService != null) {
                                    roomService.getDiagnostics().info("visualizer.fft_signal_received");
                                }
                                runOnUiThread(() -> setStatus(
                                        "Есть аудиосигнал · визуализация работает"));
                            }
                        }
                    }, captureRate, true, true);
            if (listenerStatus != Visualizer.SUCCESS) {
                effect.release();
                throw new IllegalStateException("Устройство не включило захват спектра");
            }
            if (effect.setEnabled(true) != Visualizer.SUCCESS) {
                effect.release();
                throw new IllegalStateException("Захват аудио недоступен на этом устройстве");
            }

            visualizer = effect;
            attachedSessionId = sessionId;
            visualizerCanvas.setAudioSignalAvailable(false);
            diagnostics.info("visualizer.capture_attached");
            setStatus("Эффект подключён. Проверяем, поступает ли звук…");
            noSignalTimeout = () -> {
                if (visualizer == effect && !firstFftLogged) {
                    diagnostics.warn("visualizer.no_fft_signal");
                    if (roomService != null) {
                        roomService.getDiagnostics().warn("visualizer.no_fft_signal");
                    }
                    setStatus("ТВ не отдаёт аудиоданные. Сцена продолжает анимацию; реакцию на музыку нужно проверить по диагностике.");
                }
            };
            visualizerHandler.postDelayed(noSignalTimeout, 3000);
            if (roomService != null) roomService.getDiagnostics().info("visualizer.capture_attached");
        } catch (RuntimeException error) {
            releaseVisualizer();
            visualizerCanvas.setAudioSignalAvailable(false);
            diagnostics.error("visualizer.capture_attach_failed", error);
            if (roomService != null) roomService.getDiagnostics().warn("visualizer.capture_attach_failed");
            setStatus("ТВ не предоставляет аудиозахват. Фоновая сцена работает; аудиореакция недоступна: " + safeMessage(error));
        }
    }

    private String safeMessage(Exception error) {
        String message = error.getMessage();
        if (message == null || message.trim().isEmpty()) return "ошибка аудиодвижка";
        return message.length() > 90 ? message.substring(0, 90) : message;
    }

    private void releaseVisualizer() {
        if (noSignalTimeout != null) {
            visualizerHandler.removeCallbacks(noSignalTimeout);
            noSignalTimeout = null;
        }
        if (visualizer != null) {
            try {
                visualizer.setEnabled(false);
                visualizer.setDataCaptureListener(null, 0, false, false);
            } catch (RuntimeException ignored) { }
            try { visualizer.release(); } catch (RuntimeException ignored) { }
            visualizer = null;
        }
        attachedSessionId = -1;
        firstFftLogged = false;
        if (visualizerCanvas != null) {
            visualizerCanvas.setFft(new byte[0]);
            visualizerCanvas.setWaveform(new byte[0]);
            visualizerCanvas.setAudioSignalAvailable(false);
        }
    }

    private void setStatus(String value) {
        if (statusLabel != null) statusLabel.setText(value);
    }

    private void updateSceneButton() {
        if (sceneButton != null && visualizerCanvas != null) {
            sceneButton.setText("Сцена: " + visualizerCanvas.getSceneName());
        }
    }

    private void downloadExtraScenes() {
        downloadButton.setEnabled(false);
        downloadButton.setText("Загружаем…");
        downloadProgress.setVisibility(View.VISIBLE);
        downloadProgress.setProgress(0);
        setStatus("Загружаем набор сцен. Это разовая загрузка; затем всё будет работать офлайн.");

        downloadExecutor.execute(() -> {
            try {
                int count = VisualizerPresetStore.download(this, percent ->
                        runOnUiThread(() -> downloadProgress.setProgress(percent)));
                JSONArray presets = VisualizerPresetStore.readDownloaded(this);
                runOnUiThread(() -> {
                    visualizerCanvas.addDownloadedPresets(presets);
                    updateSceneButton();
                    downloadButton.setText("Набор загружен");
                    downloadButton.setEnabled(true);
                    setStatus("Загружено сцен: " + count + ". Они сохранены на ТВ и доступны без интернета.");
                    downloadProgress.setVisibility(View.GONE);
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    downloadButton.setText("Повторить загрузку");
                    downloadButton.setEnabled(true);
                    downloadProgress.setVisibility(View.GONE);
                    setStatus("Не удалось загрузить сцены: " + safeMessage(error));
                });
            }
        });
    }
    private static final class Scene {
        final String name;
        final String style;
        final int[] colors;

        Scene(String name, String style, int[] colors) {
            this.name = name;
            this.style = style;
            this.colors = colors;
        }

        static Scene fromJson(JSONObject item) {
            JSONArray palette = item.optJSONArray("colors");
            if (palette == null || palette.length() < 3) return null;
            int[] colors = new int[palette.length()];
            try {
                for (int i = 0; i < palette.length(); i++) {
                    colors[i] = Color.parseColor(palette.getString(i));
                }
                return new Scene(item.getString("name"), item.getString("style"), colors);
            } catch (Exception ignored) {
                return null;
            }
        }
    }

    private static final class VisualizerCanvas extends View {
        private static final int BAR_COUNT = 72;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rectangle = new RectF();
        private final Path path = new Path();
        private final float[] levels = new float[BAR_COUNT];
        private final List<Scene> scenes = new ArrayList<>();
        private volatile byte[] fft = new byte[0];
        private volatile byte[] waveform = new byte[0];
        private volatile boolean audioSignalAvailable;
        private volatile boolean backgroundMode;
        private volatile float sensitivity = 1.0f;
        private volatile float brightness = 1.0f;
        private int sceneIndex;

        VisualizerCanvas(android.content.Context context) {
            super(context);
                scenes.add(new Scene("Живой спектр", "spectrum", new int[] {
                    Color.rgb(111, 239, 176), Color.rgb(75, 174, 236),
                    Color.rgb(148, 105, 245), Color.rgb(250, 116, 190)
            }));
            scenes.add(new Scene("Орбита", "orbit", new int[] {
                    Color.rgb(100, 247, 206), Color.rgb(107, 139, 255),
                    Color.rgb(222, 111, 238), Color.rgb(231, 252, 255)
            }));
            scenes.add(new Scene("Волна", "wave", new int[] {
                    Color.rgb(83, 221, 231), Color.rgb(65, 126, 224),
                    Color.rgb(142, 103, 233), Color.rgb(225, 239, 255)
            }));
        }

        private int dp(int value) {
            return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
        }

        void setFft(byte[] value) {
            fft = value.clone();
            postInvalidate();
        }

        void setWaveform(byte[] value) {
            waveform = value.clone();
            postInvalidate();
        }

        void setAudioSignalAvailable(boolean available) {
            audioSignalAvailable = available;
            postInvalidate();
        }

        void setBackgroundMode(boolean enabled) {
            backgroundMode = enabled;
            postInvalidate();
        }

        void setSensitivity(float value) {
            sensitivity = Math.max(0.5f, Math.min(2.5f, value));
            postInvalidate();
        }

        void setBrightness(float value) {
            brightness = Math.max(0.3f, Math.min(1f, value));
            postInvalidate();
        }

        int getSceneCount() { return scenes.size(); }
        int getSceneIndex() { return sceneIndex; }

        String getSceneName(int index) {
            return index >= 0 && index < scenes.size() ? scenes.get(index).name : "—";
        }

        void selectScene(int index) {
            if (index >= 0 && index < scenes.size()) sceneIndex = index;
            postInvalidate();
        }

        void addDownloadedPresets(JSONArray downloaded) {
            if (downloaded == null) return;
            for (int i = 0; i < downloaded.length(); i++) {
                Scene scene = Scene.fromJson(downloaded.optJSONObject(i));
                if (scene == null) continue;
                boolean alreadyAdded = false;
                for (Scene existing : scenes) {
                    if (existing.name.equals(scene.name)) {
                        alreadyAdded = true;
                        break;
                    }
                }
                if (!alreadyAdded) scenes.add(scene);
            }
            postInvalidate();
        }

        void nextScene() {
            if (!scenes.isEmpty()) sceneIndex = (sceneIndex + 1) % scenes.size();
            postInvalidate();
        }

        void previousScene() {
            if (!scenes.isEmpty()) sceneIndex = (sceneIndex - 1 + scenes.size()) % scenes.size();
            postInvalidate();
        }

        String getSceneName() {
            return scenes.isEmpty() ? "—" : scenes.get(sceneIndex).name;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int width = getWidth();
            int height = getHeight();
            if (width <= 0 || height <= 0) return;

            Scene scene = scenes.get(sceneIndex % scenes.size());
            int[] palette = scene.colors;
            if (backgroundMode) {
                // The translucent Activity window lets the existing TV dashboard
                // remain visible beneath the animated visualizer layer.
                canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);
            } else {
                paint.setShader(new LinearGradient(0, 0, width, height,
                        palette[0], palette[palette.length - 1], Shader.TileMode.CLAMP));
                paint.setAlpha(255);
                canvas.drawRect(0, 0, width, height, paint);
                paint.setShader(null);
                paint.setColor(Color.argb(105, 4, 6, 18));
                canvas.drawRect(0, 0, width, height, paint);
            }

            float energy = updateLevels();
            drawAmbientGlow(canvas, width, height, palette, energy);

            if ("orbit".equals(scene.style)) {
                drawOrbit(canvas, width, height, palette, energy);
            } else if ("wave".equals(scene.style)) {
                drawWave(canvas, width, height, palette, energy);
            } else {
                drawSpectrum(canvas, width, height, palette, energy);
            }

            postInvalidateDelayed(33);
        }

        private float updateLevels() {
            byte[] data = fft;
            float total = 0f;
            for (int i = 0; i < BAR_COUNT; i++) {
                float target;
                if (data.length >= 8) {
                    float position = (i + 1f) / BAR_COUNT;
                    int bin = 1 + (int) (position * position * (data.length / 2f - 2));
                    int real = data[Math.min(data.length - 1, bin * 2)];
                    int imaginaryIndex = Math.min(data.length - 1, bin * 2 + 1);
                    int imaginary = data[imaginaryIndex];
                    float magnitude = (float) Math.sqrt(real * real + imaginary * imaginary);
                    target = Math.min(1f, (float) Math.pow(
                            (magnitude * sensitivity) / 52f, 0.78));
                } else if (audioSignalAvailable) {
                    target = 0.025f;
                } else {
                    float seconds = SystemClock.uptimeMillis() / 1000f;
                    float pulse = (float) Math.sin(seconds * (1.25f + i * 0.017f) + i * 0.48f);
                    float envelope = 0.5f + 0.5f * (float) Math.sin(seconds * 1.7f + 0.6f);
                    target = 0.045f + 0.22f * (0.5f + 0.5f * pulse) * envelope;
                }
                levels[i] = levels[i] * 0.66f + target * 0.34f;
                total += levels[i];
            }
            return total / BAR_COUNT;
        }

        private int scaledAlpha(int value) {
            return Math.max(0, Math.min(255, Math.round(value * brightness)));
        }

        private void drawAmbientGlow(Canvas canvas, int width, int height, int[] palette, float energy) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(palette[1]);
            paint.setAlpha(scaledAlpha(18 + (int) (energy * 65)));
            float radius = Math.min(width, height) * (0.2f + energy * 0.18f);
            canvas.drawCircle(width * 0.5f, height * 0.48f, radius, paint);
            paint.setColor(palette[2]);
            paint.setAlpha(scaledAlpha(18));
            canvas.drawCircle(width * 0.18f, height * 0.35f, radius * 0.7f, paint);
            paint.setAlpha(scaledAlpha(16));
            canvas.drawCircle(width * 0.82f, height * 0.62f, radius * 0.85f, paint);
        }

        private void drawSpectrum(Canvas canvas, int width, int height, int[] palette, float energy) {
            float centerX = width * 0.5f;
            float baseY = height * 0.73f;
            float availableWidth = width * 0.78f;
            float gap = Math.max(3f, width / 360f);
            float barWidth = availableWidth / BAR_COUNT - gap;
            float maxHeight = height * 0.39f;
            paint.setShader(new LinearGradient(0, baseY - maxHeight, 0, baseY,
                    palette[0], palette[palette.length - 1], Shader.TileMode.CLAMP));
            for (int i = 0; i < BAR_COUNT; i++) {
                float x = centerX - availableWidth * 0.5f + i * (barWidth + gap);
                float value = levels[i];
                float barHeight = Math.max(4f, maxHeight * value);
                rectangle.set(x, baseY - barHeight, x + barWidth, baseY);
                paint.setAlpha(scaledAlpha(180 + (int) (70 * value)));
                canvas.drawRoundRect(rectangle, barWidth * 0.45f, barWidth * 0.45f, paint);
                rectangle.set(x, baseY + dp(9), x + barWidth, baseY + dp(9) + barHeight * 0.22f);
                paint.setAlpha(scaledAlpha(35));
                canvas.drawRoundRect(rectangle, barWidth * 0.35f, barWidth * 0.35f, paint);
            }
            paint.setShader(null);
            paint.setAlpha(255);
        }

        private void drawOrbit(Canvas canvas, int width, int height, int[] palette, float energy) {
            float cx = width * 0.5f;
            float cy = height * 0.49f;
            float base = Math.min(width, height) * 0.19f;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(2f, dp(2)));
            paint.setColor(Color.argb(scaledAlpha(60), 255, 255, 255));
            canvas.drawCircle(cx, cy, base * 0.82f, paint);
            canvas.drawCircle(cx, cy, base * (1.35f + energy * 0.15f), paint);
            for (int i = 0; i < BAR_COUNT; i++) {
                double angle = (Math.PI * 2.0 * i / BAR_COUNT) - Math.PI / 2.0;
                float inner = base * (0.98f + levels[i] * 0.24f);
                float outer = base * (1.1f + levels[i] * 0.94f);
                float x1 = cx + (float) Math.cos(angle) * inner;
                float y1 = cy + (float) Math.sin(angle) * inner;
                float x2 = cx + (float) Math.cos(angle) * outer;
                float y2 = cy + (float) Math.sin(angle) * outer;
                paint.setColor(palette[i % palette.length]);
                paint.setAlpha(scaledAlpha(150 + (int) (105 * levels[i])));
                paint.setStrokeWidth(Math.max(2f, dp(3)));
                canvas.drawLine(x1, y1, x2, y2, paint);
            }
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.argb(scaledAlpha(110), 255, 255, 255));
            canvas.drawCircle(cx, cy, base * (0.22f + energy * 0.08f), paint);
            paint.setColor(palette[0]);
            paint.setAlpha(scaledAlpha(120));
            canvas.drawCircle(cx, cy, base * 0.1f, paint);
            paint.setAlpha(255);
        }

        private void drawWave(Canvas canvas, int width, int height, int[] palette, float energy) {
            byte[] wave = waveform;
            float centerY = height * 0.52f;
            float amplitude = height * (0.13f + energy * 0.22f);
            path.reset();
            int samples = wave.length > 0 ? wave.length : BAR_COUNT;
            for (int i = 0; i < samples; i++) {
                float x = width * 0.09f + width * 0.82f * i / Math.max(1, samples - 1);
                float value;
                if (wave.length > 0) {
                    value = ((wave[i] & 0xff) - 128) / 128f;
                } else {
                    value = levels[i % BAR_COUNT] * ((i % 2 == 0) ? 1f : -1f);
                }
                float y = centerY - value * amplitude;
                if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
            }
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(3f, dp(4)));
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setShader(new LinearGradient(0, 0, width, 0,
                    palette[0], palette[palette.length - 1], Shader.TileMode.CLAMP));
            paint.setAlpha(scaledAlpha(220));
            canvas.drawPath(path, paint);
            paint.setShader(null);
            paint.setColor(Color.argb(scaledAlpha(50), 255, 255, 255));
            paint.setStrokeWidth(1f);
            canvas.drawLine(width * 0.08f, centerY, width * 0.92f, centerY, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setAlpha(255);
        }
    }
}
