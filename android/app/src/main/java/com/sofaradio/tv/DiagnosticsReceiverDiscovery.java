package com.sofaradio.tv;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;

import org.json.JSONObject;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Discovers the local desktop diagnostics receiver using LAN broadcast only. */
public final class DiagnosticsReceiverDiscovery {
    private static final String SERVICE = "sofa-radio-diagnostics-v1";
    private static final int DISCOVERY_PORT = 8791;
    private static final int DISCOVERY_WINDOW_MS = 1800;

    private DiagnosticsReceiverDiscovery() { }

    public static final class Receiver {
        public final String host;
        public final String name;
        public final String platform;
        public final int port;
        public final String pin;
        public final Network network;

        Receiver(String host, String name, String platform, int port, String pin, Network network) {
            this.host = host;
            this.name = name;
            this.platform = platform;
            this.port = port;
            this.pin = pin;
            this.network = network;
        }

        public String displayName() {
            String value = name == null || name.trim().isEmpty() ? "Компьютер" : name.trim();
            return platform == null || platform.trim().isEmpty() ? value : value + " · " + platform;
        }
    }

    private static final class NetworkTarget {
        final Network network;
        final InetAddress broadcast;
        final byte[] localAddress;
        final int prefixLength;

        NetworkTarget(Network network, InetAddress broadcast, byte[] localAddress, int prefixLength) {
            this.network = network;
            this.broadcast = broadcast;
            this.localAddress = localAddress;
            this.prefixLength = prefixLength;
        }
    }

    /** Must be called off the UI thread. Scans only attached Wi-Fi/Ethernet LAN interfaces. */
    public static List<Receiver> discover(Context context) throws IOException {
        ConnectivityManager manager = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (manager == null) return Collections.emptyList();

        List<NetworkTarget> targets = new ArrayList<>();
        for (Network network : manager.getAllNetworks()) {
            NetworkCapabilities caps = manager.getNetworkCapabilities(network);
            if (caps == null || !(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) {
                continue;
            }
            LinkProperties properties = manager.getLinkProperties(network);
            if (properties == null) continue;
            for (LinkAddress link : properties.getLinkAddresses()) {
                InetAddress address = link.getAddress();
                int prefix = link.getPrefixLength();
                if (!(address instanceof Inet4Address) || prefix < 1 || prefix > 30) continue;
                InetAddress broadcast = broadcastAddress((Inet4Address) address, prefix);
                targets.add(new NetworkTarget(network, broadcast, address.getAddress(), prefix));
            }
        }

        Map<String, Receiver> found = new LinkedHashMap<>();
        for (NetworkTarget target : targets) {
            discoverOnNetwork(target, found);
        }
        return new ArrayList<>(found.values());
    }

    private static void discoverOnNetwork(NetworkTarget target, Map<String, Receiver> found) {
        String nonce = UUID.randomUUID().toString();
        try (DatagramSocket socket = new DatagramSocket(null)) {
            target.network.bindSocket(socket);
            socket.setBroadcast(true);
            socket.bind(new InetSocketAddress(0));
            socket.setSoTimeout(200);

            JSONObject request = new JSONObject();
            request.put("service", SERVICE);
            request.put("action", "discover");
            request.put("version", 1);
            request.put("nonce", nonce);
            byte[] bytes = request.toString().getBytes(StandardCharsets.UTF_8);
            DatagramPacket outgoing = new DatagramPacket(bytes, bytes.length,
                    new InetSocketAddress(target.broadcast, DISCOVERY_PORT));
            socket.send(outgoing);
            socket.send(outgoing);

            long deadline = System.currentTimeMillis() + DISCOVERY_WINDOW_MS;
            while (System.currentTimeMillis() < deadline) {
                byte[] buffer = new byte[2048];
                DatagramPacket incoming = new DatagramPacket(buffer, buffer.length);
                try {
                    socket.receive(incoming);
                } catch (SocketTimeoutException timeout) {
                    continue;
                }
                if (!isSameSubnet(incoming.getAddress().getAddress(), target.localAddress, target.prefixLength)) {
                    continue;
                }
                try {
                    JSONObject response = new JSONObject(new String(incoming.getData(), incoming.getOffset(),
                            incoming.getLength(), StandardCharsets.UTF_8));
                    if (!SERVICE.equals(response.optString("service"))
                            || !"found".equals(response.optString("action"))
                            || response.optInt("version") != 1
                            || !nonce.equals(response.optString("nonce"))) {
                        continue;
                    }
                    int port = response.optInt("port", -1);
                    String pin = response.optString("pin", "").toUpperCase(java.util.Locale.ROOT);
                    if (port < 1 || port > 65535 || !pin.matches("[A-F0-9]{8}")) continue;
                    String host = incoming.getAddress().getHostAddress();
                    String key = host + ":" + port;
                    found.put(key, new Receiver(host, response.optString("name", "Компьютер"),
                            response.optString("platform", ""), port, pin, target.network));
                } catch (Exception ignored) {
                    // Ignore malformed or unrelated LAN broadcasts.
                }
            }
        } catch (Exception ignored) {
            // A disconnected or unavailable interface must not prevent scanning another LAN interface.
        }
    }

    private static InetAddress broadcastAddress(Inet4Address address, int prefixLength) throws IOException {
        byte[] bytes = address.getAddress();
        long ip = ((bytes[0] & 0xffL) << 24) | ((bytes[1] & 0xffL) << 16)
                | ((bytes[2] & 0xffL) << 8) | (bytes[3] & 0xffL);
        long mask = (0xffffffffL << (32 - prefixLength)) & 0xffffffffL;
        long broadcast = ip | (~mask & 0xffffffffL);
        byte[] result = new byte[] {
                (byte) ((broadcast >>> 24) & 0xff),
                (byte) ((broadcast >>> 16) & 0xff),
                (byte) ((broadcast >>> 8) & 0xff),
                (byte) (broadcast & 0xff)
        };
        return InetAddress.getByAddress(result);
    }

    private static boolean isSameSubnet(byte[] candidate, byte[] local, int prefixLength) {
        if (candidate == null || local == null || candidate.length != 4 || local.length != 4) return false;
        int wholeBytes = prefixLength / 8;
        int remainingBits = prefixLength % 8;
        for (int i = 0; i < wholeBytes; i++) {
            if (candidate[i] != local[i]) return false;
        }
        if (remainingBits > 0) {
            int mask = (0xff << (8 - remainingBits)) & 0xff;
            if (((candidate[wholeBytes] & 0xff) & mask) != ((local[wholeBytes] & 0xff) & mask)) {
                return false;
            }
        }
        return true;
    }
}
