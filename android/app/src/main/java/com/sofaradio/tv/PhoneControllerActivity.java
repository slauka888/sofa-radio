package com.sofaradio.tv;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.view.View;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

public final class PhoneControllerActivity extends Activity {
    private static final String TV_SERVICE_TYPE = "_sofaradio._tcp.";
    private static final String PHONE_SERVICE_TYPE = "_sofaradio-controller._tcp.";
    private static final int PICK_AUDIO = 901;

    private NsdManager nsdManager;
    private NsdManager.DiscoveryListener discoveryListener;
    private NsdManager.RegistrationListener registrationListener;
    private WifiManager.MulticastLock multicastLock;
    private ServerSocket presenceSocket;
    private Thread presenceThread;
    private TextView statusView;
    private WebView webView;
    private ValueCallback<Uri[]> fileChooserCallback;
    private final AtomicBoolean resolving = new AtomicBoolean(false);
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
        title.setTypeface(null, 1);
        root.addView(title);

        statusView = new TextView(this);
        statusView.setText("Ищем телевизор Sofa Radio в домашней Wi-Fi сети…");
        statusView.setTextSize(16);
        statusView.setTextColor(0xffffffff);
        statusView.setPadding(0, 18, 0, 18);
        root.addView(statusView);

        Button retry = new Button(this);
        retry.setText("Искать телевизор снова");
        retry.setAllCaps(false);
        retry.setOnClickListener(v -> restartDiscovery());
        root.addView(retry);

        webView = new WebView(this);
        webView.setVisibility(View.GONE);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(true);
        webView.setWebViewClient(new WebViewClient() {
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
            setStatus("Не удалось запустить поиск устройств в локальной сети.");
        }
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
        pageOpened = false;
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
        super.onDestroy();
    }
}
