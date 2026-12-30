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
import android.view.View;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.ConsoleMessage;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebResourceRequest;
import android.webkit.WebViewClient;
import android.widget.Button;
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
    private LinearLayout onboardingPanel;
    private WebView webView;
    private ValueCallback<Uri[]> fileChooserCallback;
    private final AtomicBoolean resolving = new AtomicBoolean(false);
    private final ExecutorService diagnosticExecutor = Executors.newSingleThreadExecutor();
    private final ExecutorService receiverDiscoveryExecutor = Executors.newSingleThreadExecutor();
    private boolean pageOpened;
    private DiagnosticsLog diagnostics;
    private String currentServiceName = "";
    private String currentRoomUrl = "";
    private AppUpdateHelper appUpdateHelper;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        diagnostics = new DiagnosticsLog(this);
        diagnostics.info("phone_controller.started");
        appUpdateHelper = new AppUpdateHelper(this);
        buildUi();

        // CI-only preview: permit one fixed emulator host/port/token, never an arbitrary URL.
        String previewUrl = getIntent().getStringExtra("sofaradio.debug.preview_url");
        if (isAllowedDebugPreviewUrl(previewUrl)) {
            diagnostics.info("phone.debug_webview_preview_opened");
            openRoom(previewUrl, "Тестовая комната");
        }
        handleJoinIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleJoinIntent(intent);
    }

    private void handleJoinIntent(Intent intent) {
        if (intent == null) return;
        Uri link = intent.getData();
        if (link == null || !"sofaradio".equalsIgnoreCase(link.getScheme())
                || !"join".equalsIgnoreCase(link.getHost())) return;
        String roomUrl = link.getQueryParameter("room");
        if (RoomLinkUtils.isValidLocalRoomUrl(roomUrl)) {
            diagnostics.info("phone.qr_room_link_opened");
            openRoom(roomUrl, "Телевизор по QR");
        } else {
            diagnostics.info("phone.qr_join_requested");
            setStatus("Ищем телевизор в этой домашней сети…");
        }
    }

    private boolean isAllowedDebugPreviewUrl(String value) {
        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) == 0
                || value == null) return false;
        try {
            Uri uri = Uri.parse(value);
            return "http".equalsIgnoreCase(uri.getScheme())
                    && "10.0.2.2".equals(uri.getHost())
                    && uri.getPort() == 8765
                    && (uri.getPath() == null || uri.getPath().isEmpty() || "/".equals(uri.getPath()))
                    && "ci-preview".equals(uri.getQueryParameter("token"));
        } catch (Exception ignored) {
            return false;
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xff0a0f15);

        onboardingPanel = new LinearLayout(this);
        onboardingPanel.setOrientation(LinearLayout.VERTICAL);
        onboardingPanel.setPadding(dp(22), dp(24), dp(22), dp(14));

        TextView title = new TextView(this);
        title.setText("SOFA RADIO");
        title.setTextSize(25);
        title.setTextColor(0xffb7ef67);
        title.setTypeface(null, Typeface.BOLD);
        title.setLetterSpacing(0.075f);
        onboardingPanel.addView(title);

        TextView tagline = new TextView(this);
        tagline.setText("МУЗЫКАЛЬНАЯ КОМНАТА В ДОМАШНЕЙ СЕТИ");
        tagline.setTextSize(10);
        tagline.setTextColor(0xff8998a5);
        tagline.setTypeface(null, Typeface.BOLD);
        tagline.setLetterSpacing(0.07f);
        tagline.setPadding(0, dp(4), 0, dp(26));
        onboardingPanel.addView(tagline);

        TextView section = new TextView(this);
        section.setText("Подключение к телевизору");
        section.setTextSize(22);
        section.setTextColor(0xffffffff);
        section.setTypeface(null, Typeface.BOLD);
        onboardingPanel.addView(section);

        TextView explanation = new TextView(this);
        explanation.setText("Телевизор найдётся автоматически, если оба устройства подключены к одной домашней сети.");
        explanation.setTextSize(14);
        explanation.setTextColor(0xff9aa8b4);
        explanation.setLineSpacing(dp(2), 1.0f);
        explanation.setPadding(0, dp(5), 0, dp(16));
        onboardingPanel.addView(explanation);

        statusView = new TextView(this);
        statusView.setText(R.string.phone_searching);
        statusView.setTextSize(15);
        statusView.setTextColor(0xffe9f0e6);
        statusView.setLineSpacing(dp(2), 1.0f);
        statusView.setPadding(dp(16), dp(15), dp(16), dp(15));
        statusView.setBackground(phonePanelBackground());
        onboardingPanel.addView(statusView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(0, dp(14), 0, dp(4));

        Button retry = phoneButton("Найти телевизор", true);
        retry.setOnClickListener(v -> {
            diagnostics.info("phone.discovery_retry_requested");
            restartDiscovery();
        });
        Button diagnosticsButton = phoneButton("Диагностика на ПК", false);
        diagnosticsButton.setOnClickListener(v -> {
            diagnostics.info("phone.diagnostics_discovery_requested");
            discoverDiagnosticsReceiver();
        });

        LinearLayout.LayoutParams actionParams = new LinearLayout.LayoutParams(
                0, dp(54), 1f);
        actionParams.setMargins(0, 0, dp(8), 0);
        actions.addView(retry, actionParams);
        actions.addView(diagnosticsButton, new LinearLayout.LayoutParams(
                0, dp(54), 1f));
        onboardingPanel.addView(actions);

        TextView updateButton = new TextView(this);
        updateButton.setText("Проверить обновление Sofa Radio");
        updateButton.setTextSize(13);
        updateButton.setTextColor(0xffa3a3b8);
        updateButton.setGravity(android.view.Gravity.CENTER);
        updateButton.setMinHeight(dp(48));
        updateButton.setPadding(dp(8), dp(8), dp(8), dp(8));
        updateButton.setOnClickListener(v -> {
            diagnostics.info("phone.update_check_requested");
            appUpdateHelper.checkForUpdates();
        });
        onboardingPanel.addView(updateButton, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48)));

        root.addView(onboardingPanel, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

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

            @Override public void onReceivedError(WebView view, WebResourceRequest request,
                                                  android.webkit.WebResourceError error) {
                if (request != null && request.isForMainFrame()) {
                    diagnostics.warn("phone.controller_page_load_failed");
                    runOnUiThread(() -> {
                        if (isFinishing() || onboardingPanel == null) return;
                        onboardingPanel.setVisibility(View.VISIBLE);
                        webView.setVisibility(View.GONE);
                        pageOpened = false;
                        currentRoomUrl = "";
                        setStatus("Не удалось открыть пульт. Проверьте связь с телевизором и попробуйте снова.");
                    });
                }
            }
        });
        webView.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onConsoleMessage(ConsoleMessage consoleMessage) {
                if (consoleMessage != null) {
                    String message = consoleMessage.message();
                    String prefix = "SOFA_RADIO_EVENT:";
                    if (message != null && message.startsWith(prefix)) {
                        recordControllerEvent(message.substring(prefix.length()));
                        return true;
                    }
                }
                return super.onConsoleMessage(consoleMessage);
            }

            @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                diagnostics.info("phone.controller_file_picker_opened");
                if (fileChooserCallback != null) fileChooserCallback.onReceiveValue(null);
                fileChooserCallback = callback;
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("audio/*");
                intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                startActivityForResult(intent, PICK_AUDIO);
                return true;
            }
        });
        root.addView(webView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
        applySystemBarInsets(root);
    }

    /**
     * Android 15 enforces edge-to-edge for targetSdk 35. Apply system bars and
     * display cutout insets to the native root so the embedded WebView's fixed
     * top status and bottom queue sheet stay outside Android's status/navigation bars.
     */
    private void applySystemBarInsets(View root) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return;
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            int left;
            int top;
            int right;
            int bottom;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                android.graphics.Insets safe = insets.getInsets(
                        android.view.WindowInsets.Type.systemBars()
                                | android.view.WindowInsets.Type.displayCutout());
                left = safe.left;
                top = safe.top;
                right = safe.right;
                bottom = safe.bottom;
            } else {
                left = insets.getSystemWindowInsetLeft();
                top = insets.getSystemWindowInsetTop();
                right = insets.getSystemWindowInsetRight();
                bottom = insets.getSystemWindowInsetBottom();
            }
            view.setPadding(left, top, right, bottom);
            return insets.consumeSystemWindowInsets();
        });
        root.requestApplyInsets();
    }

    /**
     * Accept only a fixed allow-list of UI event names from the TV-hosted page.
     * No track titles, file names, room tokens, URLs, IP addresses or raw console text
     * are copied into the local diagnostics archive.
     */
    private void recordControllerEvent(String event) {
        if (diagnostics == null || event == null) return;
        switch (event) {
            case "websocket.connect_started":
                diagnostics.info("phone.controller_websocket_connect_started");
                break;
            case "websocket.connected":
                diagnostics.info("phone.controller_websocket_connected");
                break;
            case "websocket.closed":
                diagnostics.warn("phone.controller_websocket_closed");
                break;
            case "websocket.reconnecting":
                diagnostics.info("phone.controller_websocket_reconnecting");
                break;
            case "websocket.error":
                diagnostics.warn("phone.controller_websocket_error");
                break;
            case "websocket.missing_token":
                diagnostics.warn("phone.controller_missing_room_token");
                break;
            case "state.parse_failed":
                diagnostics.warn("phone.controller_state_parse_failed");
                break;
            case "queue.opened":
                diagnostics.info("phone.controller_queue_opened");
                break;
            case "queue.closed":
                diagnostics.info("phone.controller_queue_closed");
                break;
            case "command.toggle":
                diagnostics.info("phone.controller_command_toggle");
                break;
            case "command.previous":
                diagnostics.info("phone.controller_command_previous");
                break;
            case "command.next":
                diagnostics.info("phone.controller_command_next");
                break;
            case "command.play_queue_item":
                diagnostics.info("phone.controller_queue_item_selected");
                break;
            case "upload.started":
                diagnostics.info("phone.controller_upload_started");
                break;
            case "upload.succeeded":
                diagnostics.info("phone.controller_upload_succeeded");
                break;
            case "upload.failed":
                diagnostics.warn("phone.controller_upload_failed");
                break;
            default:
                // Ignore unknown messages so arbitrary web content cannot pollute diagnostics.
                break;
        }
    }

    private Button phoneButton(String value, boolean primary) {
        Button button = new Button(this);
        button.setId(View.generateViewId());
        button.setText(value);
        button.setTextSize(13);
        button.setTypeface(null, Typeface.BOLD);
        button.setAllCaps(false);
        button.setMinHeight(dp(54));
        button.setPadding(dp(12), dp(8), dp(12), dp(8));
        int[][] states = new int[][] {
                new int[] { android.R.attr.state_focused },
                new int[] { android.R.attr.state_pressed },
                new int[] {}
        };
        int accent = 0xffb7ef67;
        android.graphics.drawable.StateListDrawable backgrounds = new android.graphics.drawable.StateListDrawable();
        backgrounds.addState(states[0], phoneButtonBackground(accent, 0xffffffff));
        backgrounds.addState(states[1], phoneButtonBackground(0xff7dae49, accent));
        backgrounds.addState(states[2], phoneButtonBackground(primary ? accent : 0xff1f2a34,
                primary ? accent : 0xff394854));
        button.setBackground(backgrounds);
        button.setTextColor(new android.content.res.ColorStateList(states, new int[] {
                0xff0c1217, 0xffffffff, primary ? 0xff0c1217 : 0xffffffff
        }));
        return button;
    }

    private android.graphics.drawable.GradientDrawable phoneButtonBackground(int fill, int stroke) {
        android.graphics.drawable.GradientDrawable background = new android.graphics.drawable.GradientDrawable();
        background.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
        background.setCornerRadius(dp(14));
        background.setColor(fill);
        background.setStroke(dp(1), stroke);
        return background;
    }

    private android.graphics.drawable.GradientDrawable phonePanelBackground() {
        android.graphics.drawable.GradientDrawable background = new android.graphics.drawable.GradientDrawable();
        background.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
        background.setCornerRadius(dp(18));
        background.setColor(0xff141c24);
        background.setStroke(dp(1), 0xff2a3742);
        return background;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
    @Override
    protected void onStart() {
        super.onStart();
        if (appUpdateHelper != null) appUpdateHelper.onStart();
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
            onboardingPanel.setVisibility(View.GONE);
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
            onboardingPanel.setVisibility(View.VISIBLE);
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
        diagnostics.info("phone.diagnostics_upload_confirmed");
        if (statusView != null) statusView.setText(R.string.diagnostics_preparing);
        JSONObject summary = buildPhoneDiagnosticsSummary();
        diagnosticExecutor.execute(() -> {
            File archive = new File(getCacheDir(), "sofa-radio-phone-diagnostics.zip");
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
    protected void onResume() {
        super.onResume();
        if (appUpdateHelper != null) appUpdateHelper.onResume();
    }

    @Override
    protected void onStop() {
        if (appUpdateHelper != null) appUpdateHelper.onStop();
        if (diagnostics != null) diagnostics.info("phone_controller.backgrounded");
        stopWifiNetworkMonitor();
        stopDiscoveryAndPresence();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (appUpdateHelper != null) appUpdateHelper.onDestroy();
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
