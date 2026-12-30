package com.sofaradio.tv;

import android.annotation.SuppressLint;
import android.app.Activity;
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

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Foreground and user-initiated stable/preview updater. Downloads are SHA-256
 * checked before Android's system installer is opened; installation is never silent.
 */
public final class AppUpdateHelper {
    private static final String STABLE_RELEASE_API =
            "https://api.github.com/repos/slauka888/sofa-radio/releases/latest";
    private static final String PREVIEW_RELEASES_API =
            "https://api.github.com/repos/slauka888/sofa-radio/releases?per_page=30";
    private static final String PREFS = "sofa_radio_app_update";
    private static final String PREF_CHANNEL = "update_channel";
    private static final String PREF_DOWNLOAD_ID = "pending_download_id";
    private static final String PREF_DOWNLOAD_SHA256 = "pending_download_sha256";
    private static final String PREF_VERIFIED_DOWNLOAD_ID = "verified_download_id";
    private static final String PREF_LAST_AUTOMATIC_CHECK = "last_automatic_check_ms";
    private static final long AUTOMATIC_CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L;

    private static final String CHANNEL_STABLE = "stable";
    private static final String CHANNEL_PREVIEW = "preview";
    private static final String APK_ASSET_NAME = "sofa-radio.apk";
    private static final String RELEASE_ASSET_PREFIX =
            "https://github.com/slauka888/sofa-radio/releases/download/";

    private final Activity activity;
    private final SharedPreferences preferences;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean checksumVerificationRunning = new AtomicBoolean(false);
    private final AtomicBoolean automaticCheckRunning = new AtomicBoolean(false);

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
        checkForUpdatesAutomatically();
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

    /**
     * Checks the selected release channel once per day when the app comes to the
     * foreground. It only offers an update; Android's installer still requires
     * an explicit user confirmation.
     */
    private String defaultUpdateChannel() {
        try {
            return installedVersion().contains("-preview.")
                    ? CHANNEL_PREVIEW : CHANNEL_STABLE;
        } catch (Exception ignored) {
            return CHANNEL_STABLE;
        }
    }

    private void checkForUpdatesAutomatically() {
        if (disposed || !resumed || !isActivityAvailable()
                || preferences.getLong(PREF_DOWNLOAD_ID, -1L) > 0
                || (progressDialog != null && progressDialog.isShowing())) return;

        long now = System.currentTimeMillis();
        long lastCheck = preferences.getLong(PREF_LAST_AUTOMATIC_CHECK, 0L);
        if (lastCheck > 0L && now - lastCheck < AUTOMATIC_CHECK_INTERVAL_MS) return;
        if (!automaticCheckRunning.compareAndSet(false, true)) return;

        executor.execute(() -> {
            ReleaseInfo release = null;
            String installed = null;
            String channel = preferences.getString(PREF_CHANNEL, defaultUpdateChannel());
            try {
                release = fetchLatestRelease(channel);
                installed = installedVersion();
            } catch (Exception ignored) {
                // Update checks are best-effort. Manual checks show the detailed error.
            } finally {
                preferences.edit().putLong(PREF_LAST_AUTOMATIC_CHECK,
                        System.currentTimeMillis()).apply();
                automaticCheckRunning.set(false);
            }

            if (release == null || installed == null
                    || AppVersionUtils.compare(release.version, installed) <= 0) return;

            ReleaseInfo available = release;
            String installedVersion = installed;
            String channelName = CHANNEL_PREVIEW.equals(channel)
                    ? "тестовом канале" : "стабильном канале";
            activity.runOnUiThread(() -> {
                if (!resumed || !isActivityAvailable()) return;
                new AlertDialog.Builder(activity)
                        .setTitle("Доступно обновление Sofa Radio")
                        .setMessage("Установлена версия " + installedVersion + ".\n"
                                + "Новая версия в " + channelName + ": "
                                + available.version + ".\n\n"
                                + "Скачать APK, проверить SHA-256 и открыть системный установщик Android?")
                        .setNegativeButton("Позже", null)
                        .setPositiveButton("Скачать и установить",
                                (dialog, which) -> enqueueDownload(available))
                        .show();
            });
        });
    }

    /** The user explicitly chooses the update stream; stable is the default. */
    public void checkForUpdates() {
        if (disposed || !isActivityAvailable()) return;
        String savedChannel = preferences.getString(PREF_CHANNEL, defaultUpdateChannel());
        int selected = CHANNEL_PREVIEW.equals(savedChannel) ? 1 : 0;
        String[] channels = new String[] {
                "Стабильный — обычные проверенные обновления",
                "Тестовый — новые функции до релиза"
        };
        new AlertDialog.Builder(activity)
                .setTitle("Канал обновлений")
                .setSingleChoiceItems(channels, selected, (dialog, which) -> {
                    String channel = which == 1 ? CHANNEL_PREVIEW : CHANNEL_STABLE;
                    preferences.edit().putString(PREF_CHANNEL, channel).apply();
                    dialog.dismiss();
                    checkSelectedChannel(channel);
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private void checkSelectedChannel(String channel) {
        if (disposed || !isActivityAvailable()) return;
        AtomicBoolean cancelled = new AtomicBoolean(false);

        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.HORIZONTAL);
        content.setGravity(Gravity.CENTER_VERTICAL);
        content.setPadding(24, 18, 24, 18);
        ProgressBar spinner = new ProgressBar(activity);
        content.addView(spinner, new LinearLayout.LayoutParams(44, 44));
        TextView message = new TextView(activity);
        message.setText(CHANNEL_PREVIEW.equals(channel)
                ? "Проверяем последнюю тестовую сборку Sofa Radio…"
                : "Проверяем последнюю стабильную версию Sofa Radio…");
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
            ReleaseInfo release = null;
            String installed = null;
            String failure = null;
            try {
                release = fetchLatestRelease(channel);
                installed = installedVersion();
            } catch (Exception error) {
                failure = error.getMessage() == null
                        ? error.getClass().getSimpleName() : error.getMessage();
            }

            final ReleaseInfo resultRelease = release;
            final String installedVersion = installed;
            final String errorMessage = failure;
            if (errorMessage == null && resultRelease != null && installedVersion != null) {
                final int comparison = AppVersionUtils.compare(
                        resultRelease.version, installedVersion);
                activity.runOnUiThread(() -> {
                    dismissProgress(dialog);
                    if (cancelled.get() || !isActivityAvailable()) return;
                    if (comparison <= 0) {
                        new AlertDialog.Builder(activity)
                                .setTitle("Обновление не требуется")
                                .setMessage("Установлена версия " + installedVersion
                                        + ". В выбранном канале последняя версия — "
                                        + resultRelease.version + ".")
                                .setPositiveButton("Хорошо", null)
                                .show();
                    } else {
                        String channelName = CHANNEL_PREVIEW.equals(channel)
                                ? "Тестовый канал" : "Стабильный канал";
                        new AlertDialog.Builder(activity)
                                .setTitle("Доступно обновление")
                                .setMessage("Канал: " + channelName + "\n"
                                        + "Установлена версия: " + installedVersion + "\n"
                                        + "Доступна версия: " + resultRelease.version + "\n\n"
                                        + "APK будет проверен по SHA-256, затем откроется системный установщик Android.")
                                .setNegativeButton("Позже", null)
                                .setPositiveButton("Скачать и установить",
                                        (unused, which) -> enqueueDownload(resultRelease))
                                .show();
                    }
                });
            } else {
                String reason = errorMessage == null
                        ? "GitHub не вернул подходящий опубликованный APK." : errorMessage;
                activity.runOnUiThread(() -> {
                    dismissProgress(dialog);
                    if (cancelled.get() || !isActivityAvailable()) return;
                    new AlertDialog.Builder(activity)
                            .setTitle("Не удалось проверить обновление")
                            .setMessage(reason)
                            .setPositiveButton("Понятно", null)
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

    private ReleaseInfo fetchLatestRelease(String channel) throws Exception {
        if (CHANNEL_PREVIEW.equals(channel)) {
            JSONArray releases = readJsonArray(PREVIEW_RELEASES_API);
            for (int i = 0; i < releases.length(); i++) {
                JSONObject release = releases.optJSONObject(i);
                if (release == null || release.optBoolean("draft", true)
                        || !release.optBoolean("prerelease", false)) continue;
                ReleaseInfo parsed = parseRelease(release, true);
                if (parsed != null) return parsed;
            }
            throw new IllegalStateException("Тестовых сборок пока нет. Сначала должна быть опубликована проверенная preview-сборка.");
        }
        return parseRelease(readJsonObject(STABLE_RELEASE_API), false);
    }

    private ReleaseInfo parseRelease(JSONObject release, boolean preview) throws Exception {
        if (release == null || release.optBoolean("draft", true)
                || release.optBoolean("prerelease", false) != preview) {
            throw new IllegalStateException("GitHub вернул релиз не того канала.");
        }

        String tag = release.optString("tag_name", "");
        String version = tag.startsWith("v") ? tag.substring(1) : tag;
        if (!AppVersionUtils.isSupported(version)) {
            throw new IllegalStateException("Некорректная версия релиза Sofa Radio: " + tag);
        }

        JSONArray assets = release.optJSONArray("assets");
        if (assets == null) throw new IllegalStateException("В релизе отсутствует APK.");
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.optJSONObject(i);
            if (asset == null || !APK_ASSET_NAME.equals(asset.optString("name"))) continue;
            String downloadUrl = asset.optString("browser_download_url", "");
            Uri uri = Uri.parse(downloadUrl);
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || !"github.com".equalsIgnoreCase(uri.getHost())
                    || !downloadUrl.startsWith(RELEASE_ASSET_PREFIX)) {
                throw new IllegalStateException("Ссылка на APK не прошла проверку безопасности.");
            }

            String digest = asset.optString("digest", "");
            if (!digest.matches("sha256:[0-9a-fA-F]{64}")) {
                throw new IllegalStateException("GitHub не предоставил SHA-256 для APK; установка отменена.");
            }
            return new ReleaseInfo(version, downloadUrl, digest.toLowerCase(Locale.US));
        }
        throw new IllegalStateException("В релизе нет файла " + APK_ASSET_NAME + ".");
    }

    private JSONObject readJsonObject(String url) throws Exception {
        String response = readHttp(url);
        return new JSONObject(response);
    }

    private JSONArray readJsonArray(String url) throws Exception {
        String response = readHttp(url);
        return new JSONArray(response);
    }

    private String readHttp(String address) throws Exception {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(address).openConnection();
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
                return output.toString("UTF-8");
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

    private void enqueueDownload(ReleaseInfo release) {
        try {
            DownloadManager manager = (DownloadManager) activity.getSystemService(Context.DOWNLOAD_SERVICE);
            if (manager == null) throw new IllegalStateException("Системный менеджер загрузок недоступен");
            long previousId = preferences.getLong(PREF_DOWNLOAD_ID, -1L);
            if (previousId > 0) manager.remove(previousId);

            String safeVersion = release.version.replaceAll("[^0-9A-Za-z.-]", "_");
            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(release.downloadUrl));
            request.setTitle("Sofa Radio " + release.version);
            request.setDescription("Загрузка и проверка обновления");
            request.setMimeType("application/vnd.android.package-archive");
            request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            request.setAllowedOverRoaming(false);
            request.setDestinationInExternalFilesDir(activity, Environment.DIRECTORY_DOWNLOADS,
                    "sofa-radio-" + safeVersion + ".apk");
            long id = manager.enqueue(request);
            preferences.edit()
                    .putLong(PREF_DOWNLOAD_ID, id)
                    .putString(PREF_DOWNLOAD_SHA256, release.digest)
                    .remove(PREF_VERIFIED_DOWNLOAD_ID)
                    .apply();
            Toast.makeText(activity, "Загрузка Sofa Radio " + release.version + " началась.",
                    Toast.LENGTH_LONG).show();
        } catch (Exception error) {
            showMessage("Не удалось начать загрузку",
                    error.getMessage() == null ? "Системный менеджер загрузок недоступен." : error.getMessage());
        }
    }

    private void inspectPendingDownload() {
        if (!resumed || disposed || !isActivityAvailable()) return;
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
                clearPendingDownload();
                showMessage("Загрузка не завершилась",
                        "Android Download Manager сообщил об ошибке (" + reason + "). Проверь интернет и попробуй снова.");
                return;
            }
            if (status == DownloadManager.STATUS_SUCCESSFUL) {
                long verifiedId = preferences.getLong(PREF_VERIFIED_DOWNLOAD_ID, -1L);
                if (verifiedId == id) {
                    startSystemInstaller(manager, id);
                } else {
                    verifyDownloadedApk(manager, id);
                }
            }
        } catch (Exception error) {
            Toast.makeText(activity, "Не удалось проверить загруженный APK.", Toast.LENGTH_LONG).show();
        }
    }

    private void verifyDownloadedApk(DownloadManager manager, long id) {
        if (!checksumVerificationRunning.compareAndSet(false, true)) return;
        executor.execute(() -> {
            String expected = preferences.getString(PREF_DOWNLOAD_SHA256, "");
            boolean matches = false;
            String failure = null;
            try {
                Uri apk = manager.getUriForDownloadedFile(id);
                if (apk == null) throw new IllegalStateException("Android не вернул файл загрузки.");
                String actual = sha256(apk);
                matches = expected.equals("sha256:" + actual);
                if (!matches) failure = "SHA-256 загруженного APK не совпадает с опубликованным GitHub digest.";
            } catch (Exception error) {
                failure = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
            }

            final boolean verified = matches;
            final String reason = failure;
            activity.runOnUiThread(() -> {
                checksumVerificationRunning.set(false);
                if (disposed || !isActivityAvailable()
                        || preferences.getLong(PREF_DOWNLOAD_ID, -1L) != id) return;
                if (!verified) {
                    manager.remove(id);
                    clearPendingDownload();
                    showMessage("Проверка APK не пройдена",
                            reason == null ? "Файл не прошёл проверку. Установка отменена." : reason);
                    return;
                }
                preferences.edit().putLong(PREF_VERIFIED_DOWNLOAD_ID, id).apply();
                inspectPendingDownload();
            });
        });
    }

    private String sha256(Uri apk) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        long total = 0;
        try (InputStream input = activity.getContentResolver().openInputStream(apk)) {
            if (input == null) throw new IllegalStateException("Не удалось открыть загруженный APK.");
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > 200L * 1024L * 1024L) {
                    throw new IllegalStateException("Размер APK превышает безопасный предел.");
                }
                digest.update(buffer, 0, read);
            }
        }
        StringBuilder result = new StringBuilder(64);
        for (byte value : digest.digest()) {
            result.append(String.format(Locale.US, "%02x", value & 0xff));
        }
        return result.toString();
    }

    private void startSystemInstaller(DownloadManager manager, long id) {
        if (!resumed || installActivityStarted) return;
        if (preferences.getLong(PREF_VERIFIED_DOWNLOAD_ID, -1L) != id) {
            verifyDownloadedApk(manager, id);
            return;
        }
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
                            showMessage("Не удалось открыть настройки",
                                    "Разреши установку APK для Sofa Radio в настройках Android.");
                        }
                    })
                    .show();
            return;
        }

        Uri apk = manager.getUriForDownloadedFile(id);
        if (apk == null) {
            showMessage("Не удалось открыть установщик",
                    "APK проверен, но Android не вернул ссылку на загруженный файл.");
            return;
        }
        try {
            Intent install = new Intent(Intent.ACTION_INSTALL_PACKAGE);
            install.setDataAndType(apk, "application/vnd.android.package-archive");
            install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            install.putExtra(Intent.EXTRA_RETURN_RESULT, true);
            activity.startActivity(install);
            installActivityStarted = true;
            clearPendingDownload();
        } catch (Exception error) {
            showMessage("Не удалось открыть установщик",
                    "Не удалось открыть системную установку Android. Попробуй ещё раз из приложения.");
        }
    }

    private void clearPendingDownload() {
        preferences.edit()
                .remove(PREF_DOWNLOAD_ID)
                .remove(PREF_DOWNLOAD_SHA256)
                .remove(PREF_VERIFIED_DOWNLOAD_ID)
                .apply();
    }

    private void showMessage(String title, String message) {
        if (!isActivityAvailable()) return;
        new AlertDialog.Builder(activity)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton("Хорошо", null)
                .show();
    }

    private static final class ReleaseInfo {
        final String version;
        final String downloadUrl;
        final String digest;

        ReleaseInfo(String version, String downloadUrl, String digest) {
            this.version = version;
            this.downloadUrl = downloadUrl;
            this.digest = digest;
        }
    }
}
