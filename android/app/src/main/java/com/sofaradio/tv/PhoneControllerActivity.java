package com.sofaradio.tv;

import android.app.Activity;
import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.content.Intent;
import android.net.Uri;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkRequest;
import android.net.NetworkCapabilities;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Build;
import android.text.InputType;
import android.view.View;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebResourceRequest;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.ProgressBar;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class PhoneControllerActivity extends Activity {
    private static final String TV_SERVICE_TYPE = "_sofaradio._tcp.";
    private static final String PHONE_SERVICE_TYPE = "_sofaradio-controller._tcp.";
    private static final int PICK_AUDIO = 901;

    private NsdManager nsdManager;
    private NsdManager.DiscoveryListener discoveryListener;
    private NsdManager.RegistrationListener registrationListener;
    private WifiManager.MulticastLock multicastLock;
    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback wifiNetworkCallback;
    private Network activeWifiNetwork;
    private ServerSocket presenceSocket;
    private Thread presenceThread;
    private TextView statusView;
    private WebView webView;
    private ValueCallback<Uri[]> fileChooserCallback;
    private final AtomicBoolean resolving = new AtomicBoolean(false);
    private final ExecutorService diagnosticExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService receiverDiscoveryExecutor = Executors.newSingleThreadExecutor();
    private boolean pageOpened;
    private DiagnosticsLog diagnostics;
    private String currentServiceName = "";
    private String currentRoomUrl = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        diagnostics = new DiagnosticsLog(this);
        diagnostics.info("phone_controller.started");
        buildUi();
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(22, 26, 22, 18);
        root.setBackgroundColor(0xff101018);

        TextView title = new TextView(this);
        title.setText(R.string.phone_title);
        title.setTextSize(26);
        title.setTextColor(0xffb5f36d);
        title.setTypeface(null, Typeface.BOLD);
        root.addView(title);

        statusView = new TextView(this);
        statusView.setText(R.string.phone_searching);
        statusView.setTextSize(16);
        statusView.setTextColor(0xffffffff);
        statusView.setPadding(0, 18, 0, 18);
        root.addView(statusView);

        Button diagnosticsButton = new Button(this);
        diagnosticsButton.setText("Отправить диагностику на ПК");
        diagnosticsButton.setAllCaps(false);
        diagnosticsButton.setOnClickListener(v -> discoverDiagnosticsReceiver());
        root.addView(diagnosticsButton);

        Button retry = new Button(this);
        retry.setText("Искать телевизор снова");
        retry.setAllCaps(false);
        retry.setOnClickListener(v -> restartDiscovery());
        root.addView(retry);

        webView = new WebView(this);
        webView.setVisibility(View.GONE);
        WebSettings settings = webView.getSettings();
        // JavaScript is required by the TV-hosted local controller. No JS bridge is exposed.
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(true);
        webView.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return !isSameRoomOrigin(url);
            }

            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return !isSameRoomOrigin(request.getUrl().toString());
            }

            @Override public void onPageFinished(WebView view, String url) {
                diagnostics.info("phone.controller_page_loaded");
            }
        });
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                    FileChooserParams params) {
                if (fileChooserCallback != null) fileChooserCallback.onReceiveValue(null);
                fileChooserCallback = callback;
                Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                pick.addCategory(Intent.CATEGORY_OPENABLE);
                pick.setType("audio/*");
                pick.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                startActivityForResult(pick, PICK_AUDIO);
                return true;
            }
        });
        root.addView(webView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
    }

    @Override
    protected void onStart() {
        super.onStart();
        startDiscoveryAndPresence();
        registerWifiNetworkMonitor();
    }

    private void startDiscoveryAndPresence() {
        try {
            WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wifi != null) {
                multicastLock = wifi.createMulticastLock("SofaRadioPhoneDiscovery");
                multicastLock.setReferenceCounted(false);
                multicastLock.acquire();
            }
            nsdManager = (NsdManager) getSystemService(NSD_SERVICE);
            if (nsdManager == null) {
                setStatus("Автообнаружение недоступно на этом устройстве.");
                return;
            }
            diagnostics.info("phone.mdns_start_requested");
            startPresenceEndpoint();
            advertisePhonePresence();
            browseForTelevisions();
        } catch (Exception error) {
            diagnostics.error("phone.discovery_start_failed", error);
            setStatus("Не удалось запустить поиск устройств в локальной сети.");
        }
    }

    private void registerWifiNetworkMonitor() {
        try {
            connectivityManager = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            if (connectivityManager == null) {
                diagnostics.warn("phone.network_monitor_unavailable");
                return;
            }
            Network current = connectivityManager.getActiveNetwork();
            NetworkCapabilities capabilities = current == null ? null :
                    connectivityManager.getNetworkCapabilities(current);
            if (current != null && capabilities != null
                    && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                activeWifiNetwork = current;
            }

            wifiNetworkCallback = new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network network) {
                    runOnUiThread(() -> {
                        if (network.equals(activeWifiNetwork)) return;
                        boolean switching = activeWifiNetwork != null;
                        activeWifiNetwork = network;
                        diagnostics.info(switching ? "phone.wifi_network_changed" : "phone.wifi_available");
                        restartDiscoveryForWifi();
                    });
                }

                @Override public void onLost(Network network) {
                    runOnUiThread(() -> {
                        if (!network.equals(activeWifiNetwork)) return;
                        activeWifiNetwork = null;
                        diagnostics.warn("phone.wifi_lost");
                        stopDiscoveryAndPresence();
                        setStatus("Телефон отключился от Wi-Fi. Ожидаем локальную сеть…");
                    });
                }
            };
            NetworkRequest request = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .build();
            connectivityManager.registerNetworkCallback(request, wifiNetworkCallback);
            diagnostics.info("phone.wifi_monitor_registered");
        } catch (Exception error) {
            diagnostics.error("phone.wifi_monitor_failed", error);
        }
    }

    private void restartDiscoveryForWifi() {
        stopDiscoveryAndPresence();
        startDiscoveryAndPresence();
    }

    private void stopWifiNetworkMonitor() {
        if (connectivityManager != null && wifiNetworkCallback != null) {
            try { connectivityManager.unregisterNetworkCallback(wifiNetworkCallback); }
            catch (Exception ignored) { }
        }
        wifiNetworkCallback = null;
        activeWifiNetwork = null;
    }

    private void startPresenceEndpoint() throws Exception {
        stopPresenceEndpoint();
        presenceSocket = new ServerSocket(0);
        presenceThread = new Thread(() -> {
            while (presenceSocket != null && !presenceSocket.isClosed()) {
                try (Socket client = presenceSocket.accept()) {
                    client.setSoTimeout(1500);
                    byte[] body = "{\"device\":\"Sofa Radio Controller\",\"protocol\":1}".getBytes(StandardCharsets.UTF_8);
                    OutputStream output = client.getOutputStream();
                    String header = "HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\n"
                            + "Content-Length: " + body.length + "\r\nConnection: close\r\n\r\n";
                    output.write(header.getBytes(StandardCharsets.US_ASCII));
                    output.write(body);
                    output.flush();
                } catch (Exception ignored) { }
            }
        }, "SofaRadioPhonePresence");
        presenceThread.setDaemon(true);
        presenceThread.start();
    }

    private void advertisePhonePresence() {
        NsdServiceInfo info = new NsdServiceInfo();
        info.setServiceName("Sofa-Radio-Phone-" + UUID.randomUUID().toString().substring(0, 8));
        info.setServiceType(PHONE_SERVICE_TYPE);
        info.setPort(presenceSocket.getLocalPort());
        info.setAttribute("protocol", "1");
        registrationListener = new NsdManager.RegistrationListener() {
            @Override public void onServiceRegistered(NsdServiceInfo service) {
                diagnostics.info("mdns.phone_service_registered");
            }
            @Override public void onRegistrationFailed(NsdServiceInfo service, int errorCode) {
                diagnostics.warn("mdns.phone_registration_failed_" + errorCode);
            }
            @Override public void onServiceUnregistered(NsdServiceInfo service) {
                diagnostics.info("mdns.phone_service_unregistered");
            }
            @Override public void onUnregistrationFailed(NsdServiceInfo service, int errorCode) {
                diagnostics.warn("mdns.phone_unregistration_failed_" + errorCode);
            }
        };
        nsdManager.registerService(info, NsdManager.PROTOCOL_DNS_SD, registrationListener);
    }

    private void browseForTelevisions() {
        if (discoveryListener != null) {
            try { nsdManager.stopServiceDiscovery(discoveryListener); } catch (Exception ignored) { }
            discoveryListener = null;
        }
        resolving.set(false);
        // Preserve an already loaded WebView when discovery is restarted after a
        // temporary system activity (for example, selecting an audio file).
        if (currentRoomUrl.isEmpty()) pageOpened = false;
        discoveryListener = new NsdManager.DiscoveryListener() {
            @Override public void onDiscoveryStarted(String type) {
                diagnostics.info("mdns.tv_discovery_started");
                setStatus("Ищем Sofa Radio TV в этой Wi-Fi сети…");
            }
            @Override public void onServiceFound(NsdServiceInfo service) {
                if (!TV_SERVICE_TYPE.equals(service.getServiceType())) return;
                if (!resolving.compareAndSet(false, true)) return;
                currentServiceName = service.getServiceName();
                diagnostics.info("mdns.tv_service_found");
                setStatus("Нашли телевизор. Подключаемся…");
                nsdManager.resolveService(service, new NsdManager.ResolveListener() {
                    @Override public void onResolveFailed(NsdServiceInfo failed, int errorCode) {
                        diagnostics.warn("mdns.tv_resolve_failed_" + errorCode);
                        resolving.set(false);
                    }
                    @Override public void onServiceResolved(NsdServiceInfo resolved) {
                        byte[] tokenBytes = null;
                        try {
                            Map<String, byte[]> attributes = resolved.getAttributes();
                            tokenBytes = attributes == null ? null : attributes.get("token");
                        } catch (Exception ignored) { }
                        if (tokenBytes == null || resolved.getHost() == null || resolved.getPort() <= 0) {
                            resolving.set(false);
                            setStatus("Телевизор найден, но не передал данные комнаты. Обновите Sofa Radio TV.");
                            return;
                        }
                        diagnostics.info("mdns.tv_service_resolved");
                        String token = new String(tokenBytes, StandardCharsets.UTF_8);
                        String host = resolved.getHost().getHostAddress();
                        if (host.indexOf(':') >= 0) {
                            host = "[" + host.replace("%", "%25") + "]";
                        }
                        String url = "http://" + host + ":" + resolved.getPort()
                                + "/?token=" + Uri.encode(token);
                        openRoom(url, currentServiceName);
                    }
                });
            }
            @Override public void onServiceLost(NsdServiceInfo service) {
                if (service.getServiceName().equals(currentServiceName)) {
                    diagnostics.warn("mdns.tv_service_lost");
                    resolving.set(false);
                    if (!pageOpened) setStatus("Телевизор временно не виден в сети. Продолжаем поиск…");
                }
            }
            @Override public void onDiscoveryStopped(String type) { }
            @Override public void onStartDiscoveryFailed(String type, int errorCode) {
                diagnostics.warn("mdns.tv_discovery_failed_" + errorCode);
                setStatus("Не удалось запустить mDNS-поиск. Проверьте разрешение локальной сети и Wi-Fi.");
                try { nsdManager.stopServiceDiscovery(this); } catch (Exception ignored) { }
            }
            @Override public void onStopDiscoveryFailed(String type, int errorCode) { }
        };
        nsdManager.discoverServices(TV_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discoveryListener);
    }

    private boolean isSameRoomOrigin(String candidateUrl) {
        if (currentRoomUrl.isEmpty() || candidateUrl == null) return false;
        try {
            Uri room = Uri.parse(currentRoomUrl);
            Uri candidate = Uri.parse(candidateUrl);
            return "http".equalsIgnoreCase(room.getScheme())
                    && room.getScheme().equalsIgnoreCase(candidate.getScheme())
                    && room.getHost() != null
                    && room.getHost().equalsIgnoreCase(candidate.getHost())
                    && room.getPort() == candidate.getPort();
        } catch (Exception ignored) {
            return false;
        }
    }

    private void openRoom(String url, String serviceName) {
        runOnUiThread(() -> {
            if (isFinishing() || url.equals(currentRoomUrl)) return;
            boolean reconnect = pageOpened;
            pageOpened = true;
            currentRoomUrl = url;
            diagnostics.info(reconnect ? "phone.room_address_refreshed" : "phone.room_controller_opened");
            statusView.setText(getString(R.string.phone_connecting_to_tv, serviceName));
            webView.setVisibility(View.VISIBLE);
            webView.loadUrl(url);
        });
    }

    private void restartDiscovery() {
        if (nsdManager == null) {
            startDiscoveryAndPresence();
            return;
        }
        if (pageOpened) {
            webView.stopLoading();
            webView.loadUrl("about:blank");
            webView.setVisibility(View.GONE);
            pageOpened = false;
            currentRoomUrl = "";
        }
        browseForTelevisions();
    }

    private void setStatus(String value) {
        runOnUiThread(() -> {
            if (statusView != null && !isFinishing()) statusView.setText(value);
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != PICK_AUDIO || fileChooserCallback == null) return;
        Uri[] results = null;
        if (resultCode == RESULT_OK && data != null) {
            if (data.getClipData() != null) {
                int count = data.getClipData().getItemCount();
                results = new Uri[count];
                for (int i = 0; i < count; i++) results[i] = data.getClipData().getItemAt(i).getUri();
            } else if (data.getData() != null) {
                results = new Uri[]{data.getData()};
            }
        }
        fileChooserCallback.onReceiveValue(results);
        fileChooserCallback = null;
    }


    private void discoverDiagnosticsReceiver() {
        ProgressBar spinner = new ProgressBar(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.HORIZONTAL);
        content.setGravity(android.view.Gravity.CENTER_VERTICAL);
        content.setPadding(22, 12, 22, 12);
        content.addView(spinner, new LinearLayout.LayoutParams(32, 32));
        TextView message = new TextView(this);
        message.setText("Ищем компьютеры с запущенным приёмником в домашней сети…");
        message.setTextColor(0xffffffff);
        message.setPadding(14, 0, 0, 0);
        content.addView(message, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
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
    private JSONObject buildPhoneDiagnosticsSummary() {
        JSONObject summary = new JSONObject();
        try {
            String version = "unknown";
            try { version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
            catch (Exception ignored) { }
            summary.put("app", "Sofa Radio Android Controller");
            summary.put("app_version", version);
            summary.put("android_release", Build.VERSION.RELEASE);
            summary.put("sdk_int", Build.VERSION.SDK_INT);
            summary.put("device_model", Build.MANUFACTURER + " " + Build.MODEL);
            summary.put("device_role", "phone_controller");
            summary.put("discovery_running", discoveryListener != null);
            summary.put("phone_service_advertised", registrationListener != null);
            summary.put("room_found", pageOpened);
            summary.put("analytics_enabled", false);
            summary.put("cloud_fallback_enabled", false);
            summary.put("contains_audio_files", false);
            summary.put("contains_track_names", false);
            summary.put("contains_room_token", false);
        } catch (JSONException ignored) { }
        return summary;
    }
    private void sendDiagnosticsToPc(DiagnosticsReceiverDiscovery.Receiver receiver) {
        if (statusView != null) statusView.setText(R.string.diagnostics_preparing);
        JSONObject summary = buildPhoneDiagnosticsSummary();
        diagnosticExecutor.execute(() -> {
            File archive = new File(getCacheDir(), "sofa-radio-phone-diagnostics.zip");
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
                int code = connection.getResponseCode();
                if (code < 200 || code >= 300) throw new java.io.IOException("Receiver returned HTTP " + code);
                diagnostics.info("phone.diagnostics_sent_to_pc");
                setStatus("✓ Диагностика телефона отправлена на компьютер по домашней сети.");
            } catch (Exception error) {
                diagnostics.error("phone.diagnostics_send_failed", error);
                setStatus("Не удалось передать ZIP. Проверьте, что компьютер и телефон в одной домашней сети и приёмник запущен.");
            } finally {
                if (connection != null) connection.disconnect();
                if (archive.exists()) archive.delete();
            }
        });
    }

    private void stopPresenceEndpoint() {
        if (presenceSocket != null) {
            try { presenceSocket.close(); } catch (Exception ignored) { }
            presenceSocket = null;
        }
        presenceThread = null;
    }

    private void stopDiscoveryAndPresence() {
        if (nsdManager != null && discoveryListener != null) {
            try { nsdManager.stopServiceDiscovery(discoveryListener); } catch (Exception ignored) { }
            discoveryListener = null;
        }
        if (nsdManager != null && registrationListener != null) {
            try { nsdManager.unregisterService(registrationListener); } catch (Exception ignored) { }
            registrationListener = null;
        }
        stopPresenceEndpoint();
        if (multicastLock != null) {
            try { if (multicastLock.isHeld()) multicastLock.release(); } catch (Exception ignored) { }
            multicastLock = null;
        }
    }

    @Override
    protected void onStop() {
        if (diagnostics != null) diagnostics.info("phone_controller.backgrounded");
        stopWifiNetworkMonitor();
        stopDiscoveryAndPresence();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (fileChooserCallback != null) {
            fileChooserCallback.onReceiveValue(null);
            fileChooserCallback = null;
        }
        if (webView != null) {
            webView.stopLoading();
            webView.destroy();
            webView = null;
        }
        if (diagnostics != null) diagnostics.info("phone_controller.stopped");
        receiverDiscoveryExecutor.shutdownNow();
        diagnosticExecutor.shutdown();
        super.onDestroy();
    }
}
