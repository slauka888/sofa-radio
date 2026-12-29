package com.sofaradio.tv;

import android.content.Context;

import org.json.JSONObject;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Local-only diagnostics. No network access, user content, track names, IPs or room tokens.
 */
public final class DiagnosticsLog {
    private static final long MAX_LOG_BYTES = 512L * 1024L;
    private final File directory;
    private final File currentLog;
    private final File previousLog;

    public DiagnosticsLog(Context context) {
        directory = new File(context.getFilesDir(), "diagnostics");
        if (!directory.exists()) directory.mkdirs();
        currentLog = new File(directory, "events.jsonl");
        previousLog = new File(directory, "events.previous.jsonl");
    }

    public synchronized void info(String event) {
        write("INFO", event, null);
    }

    public synchronized void warn(String event) {
        write("WARN", event, null);
    }

    public synchronized void error(String event, Throwable error) {
        String details = "";
        if (error != null) {
            StringBuilder stack = new StringBuilder();
            stack.append(error.getClass().getName()).append(": ");
            String message = error.getMessage();
            if (message != null) stack.append(message.replace('\n', ' ').replace('\r', ' '));
            for (StackTraceElement element : error.getStackTrace()) {
                stack.append("\n at ").append(element.toString());
                if (stack.length() > 12000) break;
            }
            details = stack.toString();
        }
        write("ERROR", event, details);
    }

    private void write(String level, String event, String details) {
        try {
            rotateIfNeeded();
            JSONObject row = new JSONObject();
            row.put("time", isoNow());
            row.put("level", level);
            row.put("event", event);
            if (details != null && !details.isEmpty()) row.put("details", details);
            try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(
                    new FileOutputStream(currentLog, true), StandardCharsets.UTF_8))) {
                writer.write(row.toString());
                writer.newLine();
            }
        } catch (Exception ignored) {
            // Diagnostics must never interrupt playback or room control.
        }
    }

    private void rotateIfNeeded() {
        if (!currentLog.exists() || currentLog.length() < MAX_LOG_BYTES) return;
        if (previousLog.exists()) previousLog.delete();
        currentLog.renameTo(previousLog);
    }

    public synchronized File exportZip(File target, JSONObject summary) throws IOException {
        if (target.getParentFile() != null && !target.getParentFile().exists()) {
            target.getParentFile().mkdirs();
        }
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(target))) {
            if (summary != null) {
                zip.putNextEntry(new ZipEntry("diagnostics.json"));
                zip.write(summary.toString(2).getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
            addFile(zip, currentLog, "events.jsonl");
            addFile(zip, previousLog, "events.previous.jsonl");
        }
        return target;
    }

    private void addFile(ZipOutputStream zip, File file, String name) throws IOException {
        if (!file.isFile()) return;
        zip.putNextEntry(new ZipEntry(name));
        try (java.io.FileInputStream input = new java.io.FileInputStream(file)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) zip.write(buffer, 0, read);
        }
        zip.closeEntry();
    }

    private static String isoNow() {
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        return format.format(new Date());
    }
}
