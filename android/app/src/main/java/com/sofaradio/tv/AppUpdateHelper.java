package com.sofaradio.tv;

import android.app.Activity;
import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * User-initiated update check and download. The Android package installer always
 * asks the user to confirm the update; this class never installs silently.
 */
public final class AppUpdateHelper {
    private static final String RELEASE_API =
            "https://api.github.com/repos/slauka888/sofa-radio/releases/latest";
    private static final String APK_URL =
            "https://github.com/slauka888/sofa-radio/releases/latest/download/sofa-radio.apk";
    private static final String PREFS = "sofa_radio_app_update";
    private static final String PREF_DOWNLOAD_ID = "pending_download_id";
    private static final String PREF_LATEST_VERSION = "pending_latest_version";

    private final Activity activity;
    private final SharedPreferences preferences;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private AlertDialog progressDialog;
    private boolean receiverRegistered;
    private boolean resumed;
    private boolean disposed;
    private boolean permissionPromptShown;
    private boolean installActivityStarted;

    private final BroadcastReceiver downloadReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!DownloadManager.ACTION_DOWNLOAD_COMPLETE.equals(intent.getAction())) return;
            long completedId = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L);
            long pendingId = preferences.getLong(PREF_DOWNLOAD_ID, -1L);
            if (completedId == pendingId && resumed) {
                activity.runOnUiThread(() -> inspectPendingDownload());
            }
        }
    };

    public AppUpdateHelper(Activity activity) {
        this.activity = activity;
        this.preferences = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    public void onStart() {
        if (disposed || receiverRegistered) return;
        IntentFilter filter = new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE);
        if (Build.VERSION.SDK_INT >= 33) {
            activity.registerReceiver(downloadReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            activity.registerReceiver(downloadReceiver, filter);
        }
        receiverRegistered = true;
    }

    public void onResume() {
        resumed = true;
        installActivityStarted = false;
        inspectPendingDownload();
    }

    public void onStop() {
        resumed = false;
        if (receiverRegistered) {
            try {
                activity.unregisterReceiver(downloadReceiver);
            } catch (IllegalArgumentException ignored) { }
            receiverRegistered = false;
        }
        if (progressDialog != null && progressDialog.isShowing()) {
            progressDialog.dismiss();
            progressDialog = null;
        }
    }

    public void onDestroy() {
        disposed = true;
        executor.shutdownNow();
    }

    public void checkForUpdates() {
        if (disposed) return;
        AtomicBoolean cancelled = new AtomicBoolean(false);
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.HORIZONTAL);
        content.setGravity(Gravity.CENTER_VERTICAL);
        content.setPadding(24, 18, 24, 18);
        ProgressBar spinner = new ProgressBar(activity);
        content.addView(spinner, new LinearLayout.LayoutParams(44, 44));
        TextView message = new TextView(activity);
        message.setText("Проверяем последнюю опубликованную версию Sofa Radio…");
        message.setTextSize(15);
        message.setPadding(18, 0, 0, 0);
        content.addView(message, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle("Проверка обновлений")
                .setView(content)
                .setNegativeButton("Отмена", null)
                .create();
        dialog.setOnCancelListener(ignored -> cancelled.set(true));
        dialog.setOnShowListener(ignored ->
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v -> {
                    cancelled.set(true);
                    dialog.dismiss();
                }));
        progressDialog = dialog;
        dialog.show();

        executor.execute(() -> {
            String latest = null;
            String failure = null;
            try {
                latest = fetchLatestVersion();
                String installed = installedVersion();
                int comparison = compareVersions(latest, installed);
                String resultVersion = latest;
                activity.runOnUiThread(() -> {
                    dismissProgress(dialog);
                    if (cancelled.get() || !isActivityAvailable()) return;
                    if (comparison <= 0) {
                        new AlertDialog.Builder(activity)
                                .setTitle("Обновление не требуется")
                                .setMessage("Установлена версия " + installed
                                        + ". Последняя опубликованная версия — " + resultVersion + ".")
                                .setPositiveButton("Хорошо", null)
                                .show();
                    } else {
                        new AlertDialog.Builder(activity)
                                .setTitle("Доступна новая версия")
                                .setMessage("Установлена версия " + installed + ".\n"
                                        + "Доступна версия " + resultVersion + ".\n\n"
                                        + "Скачать APK по постоянной ссылке и открыть системную установку?")
                                .setNegativeButton("Позже", null)
                                .setPositiveButton("Скачать и установить",
                                        (unused, which) -> enqueueDownload(resultVersion))
                                .show();
                    }
                });
            } catch (Exception error) {
                failure = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
            }
            if (failure != null) {
                String errorMessage = failure;
                activity.runOnUiThread(() -> {
                    dismissProgress(dialog);
                    if (cancelled.get() || !isActivityAvailable()) return;
                    new AlertDialog.Builder(activity)
                            .setTitle("Не удалось проверить обновление")
                            .setMessage("GitHub сейчас недоступен или не удалось прочитать номер релиза.\n\n"
                                    + "Можно открыть постоянную ссылку на APK вручную.")
                            .setNegativeButton("Закрыть", null)
                            .setPositiveButton("Открыть ссылку", (unused, which) -> openDirectDownload())
                            .show();
                });
            }
        });
    }

    private void dismissProgress(AlertDialog dialog) {
        if (dialog.isShowing()) dialog.dismiss();
        if (progressDialog == dialog) progressDialog = null;
    }

    private boolean isActivityAvailable() {
        return !disposed && !activity.isFinishing()
                && (Build.VERSION.SDK_INT < 17 || !activity.isDestroyed());
    }

    private String fetchLatestVersion() throws Exception {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(RELEASE_API).openConnection();
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(8000);
            connection.setReadTimeout(10000);
            connection.setUseCaches(false);
            connection.setRequestProperty("Accept", "application/vnd.github+json");
            connection.setRequestProperty("User-Agent", "SofaRadio-Android-Updater");
            int status = connection.getResponseCode();
            if (status != HttpURLConnection.HTTP_OK) {
                throw new IllegalStateException("GitHub HTTP " + status);
            }
            try (InputStream input = connection.getInputStream();
                 ByteArrayOutputStream output = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[4096];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    output.write(buffer, 0, read);
                    if (output.size() > 1024 * 1024) {
                        throw new IllegalStateException("Ответ GitHub слишком большой");
                    }
                }
                JSONObject release = new JSONObject(output.toString("UTF-8"));
                String tag = release.optString("tag_name", "");
                if (!tag.matches("v?[0-9]+\\.[0-9]+\\.[0-9]+")) {
                    throw new IllegalStateException("Некорректная версия в GitHub Release");
                }
                return tag.startsWith("v") ? tag.substring(1) : tag;
            }
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private String installedVersion() throws Exception {
        PackageInfo info = activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0);
        if (info.versionName == null || info.versionName.trim().isEmpty()) {
            throw new IllegalStateException("Не удалось определить установленную версию");
        }
        return info.versionName;
    }

    private int compareVersions(String left, String right) {
        String[] a = left.split("\\.");
        String[] b = right.split("\\.");
        if (a.length != 3 || b.length != 3) {
            throw new IllegalArgumentException("Поддерживаются версии формата X.Y.Z");
        }
        for (int i = 0; i < 3; i++) {
            int av = Integer.parseInt(a[i]);
            int bv = Integer.parseInt(b[i]);
            if (av != bv) return Integer.compare(av, bv);
        }
        return 0;
    }

    private void enqueueDownload(String version) {
        try {
            DownloadManager manager = (DownloadManager) activity.getSystemService(Context.DOWNLOAD_SERVICE);
            if (manager == null) throw new IllegalStateException("Системный менеджер загрузок недоступен");
            long previousId = preferences.getLong(PREF_DOWNLOAD_ID, -1L);
            if (previousId > 0) manager.remove(previousId);

            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(APK_URL));
            request.setTitle("Sofa Radio " + version);
            request.setDescription("Загрузка обновления приложения");
            request.setMimeType("application/vnd.android.package-archive");
            request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            request.setAllowedOverRoaming(false);
            request.setDestinationInExternalFilesDir(activity, Environment.DIRECTORY_DOWNLOADS,
                    "sofa-radio-update.apk");
            long id = manager.enqueue(request);
            preferences.edit()
                    .putLong(PREF_DOWNLOAD_ID, id)
                    .putString(PREF_LATEST_VERSION, version)
                    .apply();
            Toast.makeText(activity, "Загрузка Sofa Radio " + version + " началась.", Toast.LENGTH_LONG).show();
        } catch (Exception error) {
            new AlertDialog.Builder(activity)
                    .setTitle("Не удалось начать загрузку")
                    .setMessage(error.getMessage() == null ? "Системный менеджер загрузок недоступен." : error.getMessage())
                    .setPositiveButton("Открыть ссылку", (dialog, which) -> openDirectDownload())
                    .setNegativeButton("Закрыть", null)
                    .show();
        }
    }

    private void inspectPendingDownload() {
        if (!resumed || disposed) return;
        long id = preferences.getLong(PREF_DOWNLOAD_ID, -1L);
        if (id <= 0 || installActivityStarted) return;
        DownloadManager manager = (DownloadManager) activity.getSystemService(Context.DOWNLOAD_SERVICE);
        if (manager == null) return;

        try (android.database.Cursor cursor = manager.query(new DownloadManager.Query().setFilterById(id))) {
            if (cursor == null || !cursor.moveToFirst()) return;
            int statusColumn = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS);
            if (statusColumn < 0) return;
            int status = cursor.getInt(statusColumn);
            if (status == DownloadManager.STATUS_FAILED) {
                int reasonColumn = cursor.getColumnIndex(DownloadManager.COLUMN_REASON);
                int reason = reasonColumn < 0 ? 0 : cursor.getInt(reasonColumn);
                preferences.edit().remove(PREF_DOWNLOAD_ID).remove(PREF_LATEST_VERSION).apply();
                new AlertDialog.Builder(activity)
                        .setTitle("Загрузка не завершилась")
                        .setMessage("Android Download Manager сообщил об ошибке (" + reason + "). Проверь интернет и попробуй снова.")
                        .setPositiveButton("Повторить проверку", (dialog, which) -> checkForUpdates())
                        .setNegativeButton("Закрыть", null)
                        .show();
                return;
            }
            if (status == DownloadManager.STATUS_SUCCESSFUL) {
                startSystemInstaller(manager, id);
            }
        } catch (Exception error) {
            Toast.makeText(activity, "Не удалось проверить загруженный APK.", Toast.LENGTH_LONG).show();
        }
    }

    private void startSystemInstaller(DownloadManager manager, long id) {
        if (!resumed || installActivityStarted) return;
        if (Build.VERSION.SDK_INT >= 26 && !activity.getPackageManager().canRequestPackageInstalls()) {
            if (permissionPromptShown) return;
            permissionPromptShown = true;
            new AlertDialog.Builder(activity)
                    .setTitle("Разреши установку обновления")
                    .setMessage("Android должен разрешить Sofa Radio открыть системный установщик. Разрешение используется только после твоего нажатия на обновление.")
                    .setNegativeButton("Позже", (dialog, which) -> permissionPromptShown = false)
                    .setPositiveButton("Открыть настройки", (dialog, which) -> {
                        permissionPromptShown = false;
                        try {
                            Intent settings = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:" + activity.getPackageName()));
                            activity.startActivity(settings);
                        } catch (Exception error) {
                            openDirectDownload();
                        }
                    })
                    .show();
            return;
        }

        Uri apk = manager.getUriForDownloadedFile(id);
        if (apk == null) {
            Toast.makeText(activity, "APK загружен, но Android не вернул файл установки.", Toast.LENGTH_LONG).show();
            return;
        }
        try {
            Intent install = new Intent(Intent.ACTION_INSTALL_PACKAGE);
            install.setDataAndType(apk, "application/vnd.android.package-archive");
            install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            install.putExtra(Intent.EXTRA_RETURN_RESULT, true);
            activity.startActivity(install);
            installActivityStarted = true;
            preferences.edit().remove(PREF_DOWNLOAD_ID).remove(PREF_LATEST_VERSION).apply();
        } catch (Exception error) {
            new AlertDialog.Builder(activity)
                    .setTitle("Не удалось открыть установщик")
                    .setMessage("Открою постоянную ссылку на APK. Скачай файл и выбери его для установки вручную.")
                    .setPositiveButton("Открыть ссылку", (dialog, which) -> openDirectDownload())
                    .setNegativeButton("Закрыть", null)
                    .show();
        }
    }

    private void openDirectDownload() {
        try {
            Intent browser = new Intent(Intent.ACTION_VIEW, Uri.parse(APK_URL));
            activity.startActivity(browser);
        } catch (Exception error) {
            Toast.makeText(activity, "Не найден браузер для открытия ссылки на APK.", Toast.LENGTH_LONG).show();
        }
    }
}
