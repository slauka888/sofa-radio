package com.sofaradio.tv;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;

public final class VisualizerPresetStore {
    private static final String PACK_URL =
            "https://raw.githubusercontent.com/slauka888/sofa-radio/ux/phone-controller-compact-sheet/android/app/src/main/assets/visualizer/presets-extra.json";
    private static final String EXPECTED_SHA256 =
            "66c23b5202f1f285d3bdf34cc1f35d195abdc84e2eb8e326142c163e81baae28";
    private static final int MAX_PACK_BYTES = 64 * 1024;

    public interface ProgressListener {
        void onProgress(int percent);
    }

    private VisualizerPresetStore() { }

    private static File packFile(Context context) {
        File directory = new File(context.getFilesDir(), "visualizer");
        if (!directory.exists() && !directory.mkdirs()) {
            throw new IllegalStateException("Не удалось создать каталог визуализаций");
        }
        return new File(directory, "extra-presets.json");
    }

    public static JSONArray readDownloaded(Context context) {
        File file = packFile(context);
        if (!file.isFile()) return new JSONArray();
        try (FileInputStream input = new FileInputStream(file);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
                if (output.size() > MAX_PACK_BYTES) return new JSONArray();
            }
            return validate(new JSONArray(output.toString("UTF-8")));
        } catch (Exception ignored) {
            return new JSONArray();
        }
    }

    public static int download(Context context, ProgressListener listener) throws Exception {
        HttpURLConnection connection = null;
        File target = packFile(context);
        File temporary = new File(target.getParentFile(), target.getName() + ".part");
        try {
            connection = (HttpURLConnection) new URL(PACK_URL).openConnection();
            connection.setConnectTimeout(12000);
            connection.setReadTimeout(20000);
            connection.setInstanceFollowRedirects(true);
            connection.setUseCaches(false);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("User-Agent", "SofaRadio-Visualizer/1");
            int status = connection.getResponseCode();
            if (status != HttpURLConnection.HTTP_OK) {
                throw new IllegalStateException("Сервер вернул HTTP " + status);
            }

            int expectedLength = connection.getContentLength();
            if (expectedLength > MAX_PACK_BYTES) {
                throw new IllegalStateException("Пакет визуализаций неожиданно большой");
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (InputStream input = connection.getInputStream()) {
                byte[] buffer = new byte[4096];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    bytes.write(buffer, 0, read);
                    if (bytes.size() > MAX_PACK_BYTES) {
                        throw new IllegalStateException("Размер пакета превышает лимит");
                    }
                    if (listener != null && expectedLength > 0) {
                        listener.onProgress(Math.min(95, bytes.size() * 95 / expectedLength));
                    }
                }
            }

            byte[] payload = bytes.toByteArray();
            String actualHash = sha256(payload);
            if (!EXPECTED_SHA256.equals(actualHash)) {
                throw new SecurityException("Контрольная сумма пакета не совпала");
            }

            JSONArray presets = validate(new JSONArray(new String(payload, "UTF-8")));
            if (presets.length() == 0) {
                throw new IllegalStateException("В пакете нет доступных сцен");
            }

            try (FileOutputStream output = new FileOutputStream(temporary)) {
                output.write(payload);
                output.flush();
                output.getFD().sync();
            }
            if (target.exists() && !target.delete()) {
                throw new IllegalStateException("Не удалось заменить прежний набор сцен");
            }
            if (!temporary.renameTo(target)) {
                throw new IllegalStateException("Не удалось сохранить набор сцен");
            }
            if (listener != null) listener.onProgress(100);
            return presets.length();
        } finally {
            if (temporary.exists()) temporary.delete();
            if (connection != null) connection.disconnect();
        }
    }

    private static JSONArray validate(JSONArray source) throws Exception {
        JSONArray safe = new JSONArray();
        int limit = Math.min(source.length(), 16);
        for (int i = 0; i < limit; i++) {
            JSONObject item = source.getJSONObject(i);
            String name = item.optString("name", "").trim();
            String style = item.optString("style", "");
            JSONArray colors = item.optJSONArray("colors");
            if (name.isEmpty() || name.length() > 48) continue;
            if (!("spectrum".equals(style) || "orbit".equals(style) || "wave".equals(style))) continue;
            if (colors == null || colors.length() < 3 || colors.length() > 4) continue;
            boolean validColors = true;
            for (int colorIndex = 0; colorIndex < colors.length(); colorIndex++) {
                String color = colors.optString(colorIndex, "");
                if (!color.matches("#[0-9A-Fa-f]{6}")) validColors = false;
            }
            if (!validColors) continue;
            safe.put(item);
        }
        return safe;
    }

    private static String sha256(byte[] payload) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(payload);
        StringBuilder result = new StringBuilder(digest.length * 2);
        for (byte value : digest) result.append(String.format(java.util.Locale.US, "%02x", value & 0xff));
        return result.toString();
    }
}
