package com.sofaradio.tv;

import android.app.Activity;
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

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(22, 26, 22, 18);
        root.setBackgroundColor(0xff101018);

        TextView title = new TextView(this);
        title.setText("SOFA RADIO");
        title.setTextSize(26);
        title.setTextColor(0xffb5f36d);
        title.setTypeface(null, Typeface.BOLD);
        root.addView(title);

        statusView = new TextView(this);
        statusView.setText("Ищем телевизор Sofa Radio в домашней Wi-Fi сети…");
        statusView.setTextSize(16);
        statusView.setTextColor(0xffffffff);
        statusView.setPadding(0, 18, 0, 18);
        root.addView(statusView);

        Button diagnosticsButton = new Button(this);
        diagnosticsButton.setText("Отправить диагностику на ПК");
        diagnosticsButton.setAllCaps(false);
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
            statusView.setText("Подключаемся к " + serviceName + " напрямую по Wi-Fi…");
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


    private void showDiagnosticsDialog() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(22, 8, 22, 0);
        TextView hint = new TextView(this);
        hint.setText("Запусти Sofa Radio Debug Receiver на компьютере. Введи его локальный IPv4-адрес и код сопряжения из окна программы.");
        hint.setTextColor(0xffcccccc);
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

    private void sendDiagnosticsToPc(String host, String pin) {
        if (statusView != null) statusView.setText("Готовлю диагностический ZIP…");
        JSONObject summary = buildPhoneDiagnosticsSummary();
        diagnosticExecutor.execute(() -> {
            File archive = new File(getCacheDir(), "sofa-radio-phone-diagnostics.zip");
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
                int code = connection.getResponseCode();
                if (code < 200 || code >= 300) throw new java.io.IOException("Receiver returned HTTP " + code);
                diagnostics.info("phone.diagnostics_sent_to_pc");
                setStatus("✓ Диагностика телефона отправлена на компьютер по Wi-Fi.");
            } catch (Exception error) {
                diagnostics.error("phone.diagnostics_send_failed", error);
                setStatus("Не удалось передать ZIP. Проверьте Wi-Fi, IP, код и Firewall ПК.");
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
        diagnosticExecutor.shutdown();
        super.onDestroy();
    }
}
