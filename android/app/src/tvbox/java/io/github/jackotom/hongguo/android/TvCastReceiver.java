package io.github.jackotom.hongguo.android;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Built-in TV LAN receiver supporting:
 * 1. Standard UPnP/DLNA MediaRenderer:1 (SSDP M-SEARCH + AVTransport/RenderingControl/ConnectionManager),
 *    so Hongguo Phone and third-party apps can discover "红果 TV" and cast HLS/MP4/MKV/TS streams.
 * 2. Hongguo Peer Direct Cast (/hongguo-peer/info & /hongguo-peer/cast), allowing Hongguo Phone to
 *    hand off complete drama queues, 25-source episodes, IPTV channels, or resolved streams directly
 *    to the TV's native player with zero phone battery relay.
 */
final class TvCastReceiver {
    static final String DEVICE_TYPE = "urn:schemas-upnp-org:device:MediaRenderer:1";
    static final String SERVICE_AVT = "urn:schemas-upnp-org:service:AVTransport:1";
    static final String SERVICE_RC = "urn:schemas-upnp-org:service:RenderingControl:1";
    static final String SERVICE_CM = "urn:schemas-upnp-org:service:ConnectionManager:1";
    private static final String SOAP_NS = "http://schemas.xmlsoap.org/soap/envelope/";
    private static final String SSDP_GROUP = "239.255.255.250";
    private static final int SSDP_PORT = 1900;
    private static final int PORT_MIN = 49152;
    private static final int PORT_MAX = 49172;
    private static final int MAX_REQ_BODY = 512 * 1024;
    private static final String PREFS_NAME = "tv_cast_receiver_v1";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService SOURCE_HANDOFF_POOL = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tv-peer-source-handoff");
        t.setDaemon(true);
        return t;
    });
    private static final ExecutorService BOOT_POOL = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "hongguo-tv-dmr-ensure");
        t.setDaemon(true);
        return t;
    });

    private static Engine activeEngine;
    private static WifiManager.MulticastLock multicastLock;

    static final class DmrState {
        final String transportState;
        final String currentUri;
        final String currentMeta;
        final long positionMs;
        final long durationMs;
        final int volume;
        final boolean muted;

        DmrState(String transportState, String currentUri, String currentMeta,
                 long positionMs, long durationMs, int volume, boolean muted) {
            this.transportState = transportState == null || transportState.isEmpty() ? "NO_MEDIA_PRESENT" : transportState;
            this.currentUri = currentUri == null ? "" : currentUri;
            this.currentMeta = currentMeta == null ? "" : currentMeta;
            this.positionMs = Math.max(0L, positionMs);
            this.durationMs = Math.max(0L, durationMs);
            this.volume = Math.max(0, Math.min(100, volume));
            this.muted = muted;
        }
    }

    interface Controller {
        void onDmrSetMedia(String uri, String meta, String title) throws Exception;
        void onDmrPlay() throws Exception;
        void onDmrPause() throws Exception;
        void onDmrStop() throws Exception;
        void onDmrSeek(long positionMs) throws Exception;
        DmrState onDmrQueryState();
        void onDmrSetVolume(int volume);
        void onDmrSetMute(boolean muted);
        String onPeerCast(JSONObject payload, String senderIp) throws Exception;
    }

    private TvCastReceiver() {}

    // ==================== Pure-Java Protocol Engine ====================

    static final class Engine {
        private final String udnUuid;
        private final String friendlyName;
        private final String appVersion;
        private final Controller controller;
        private final boolean allowLoopbackForTest;
        private final AtomicBoolean running = new AtomicBoolean(false);

        private volatile String lanIp = "";
        private volatile int httpPort = 0;
        private ServerSocket httpServer;
        private MulticastSocket ssdpSocket;
        private MulticastSocket peerUdpSocket;
        private volatile int peerUdpPort = 0;
        private ExecutorService workers;

        private volatile String lastSetUri = "";
        private volatile String lastSetMeta = "";
        private volatile String nextUri = "";
        private volatile String nextMeta = "";

        Engine(String udnUuid, String friendlyName, String appVersion, Controller controller, boolean allowLoopbackForTest) {
            this.udnUuid = udnUuid;
            this.friendlyName = friendlyName;
            this.appVersion = appVersion == null || appVersion.isEmpty() ? "1.0" : appVersion;
            this.controller = controller;
            this.allowLoopbackForTest = allowLoopbackForTest;
        }

        synchronized int startHttp(String hostIp, int preferredPort) throws IOException {
            if (running.get() && httpServer != null && !httpServer.isClosed()) {
                return httpPort;
            }
            this.lanIp = hostIp;
            InetAddress bindAddr = allowLoopbackForTest
                ? InetAddress.getByName("127.0.0.1")
                : InetAddress.getByName("0.0.0.0");
            ServerSocket ss = null;
            if (preferredPort > 0) {
                try {
                    ServerSocket cand = new ServerSocket();
                    cand.setReuseAddress(true);
                    cand.bind(new InetSocketAddress(bindAddr, preferredPort), 32);
                    ss = cand;
                } catch (IOException ignored) {}
            }
            if (ss == null && !allowLoopbackForTest) {
                for (int p = PORT_MIN; p <= PORT_MAX; p++) {
                    try {
                        ServerSocket cand = new ServerSocket();
                        cand.setReuseAddress(true);
                        cand.bind(new InetSocketAddress(bindAddr, p), 32);
                        ss = cand;
                        break;
                    } catch (IOException ignored) {}
                }
            }
            if (ss == null) {
                ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(bindAddr, 0), 32);
            }
            this.httpServer = ss;
            this.httpPort = ss.getLocalPort();
            this.running.set(true);
            this.workers = Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r, "hongguo-tv-dmr-worker");
                t.setDaemon(true);
                return t;
            });
            Thread acceptThread = new Thread(this::acceptHttpLoop, "hongguo-tv-dmr-http");
            acceptThread.setDaemon(true);
            acceptThread.start();
            return this.httpPort;
        }

        synchronized void startSsdp(NetworkInterface nif) {
            if (!running.get() || ssdpSocket != null) return;
            try {
                MulticastSocket ms = new MulticastSocket(null);
                ms.setReuseAddress(true);
                ms.bind(new InetSocketAddress(SSDP_PORT));
                InetAddress group = InetAddress.getByName(SSDP_GROUP);
                if (nif != null) {
                    try {
                        ms.joinGroup(new InetSocketAddress(group, SSDP_PORT), nif);
                    } catch (IOException fallback) {
                        ms.joinGroup(group);
                    }
                } else {
                    ms.joinGroup(group);
                }
                this.ssdpSocket = ms;
                Thread ssdpThread = new Thread(this::ssdpLoop, "hongguo-tv-dmr-ssdp");
                ssdpThread.setDaemon(true);
                ssdpThread.start();
            } catch (IOException ignored) {
                // Port 1900 may be occupied on certain Android TV ROMs; HTTP direct cast remains active.
            }
        }

        synchronized int startPeerUdp(NetworkInterface nif, int preferredUdpPort) {
            if (!running.get() || peerUdpSocket != null) return peerUdpPort;
            try {
                InetAddress bindAddr = allowLoopbackForTest
                    ? InetAddress.getByName("127.0.0.1")
                    : InetAddress.getByName("0.0.0.0");
                MulticastSocket ms = new MulticastSocket(null);
                ms.setReuseAddress(true);
                ms.setBroadcast(true);
                ms.bind(new InetSocketAddress(bindAddr, preferredUdpPort >= 0 ? preferredUdpPort : PeerDirectCast.PEER_UDP_PORT));
                if (!allowLoopbackForTest) {
                    try {
                        InetAddress group = InetAddress.getByName(SSDP_GROUP);
                        if (nif != null) {
                            try { ms.joinGroup(new InetSocketAddress(group, ms.getLocalPort()), nif); }
                            catch (IOException fallback) { ms.joinGroup(group); }
                        } else {
                            ms.joinGroup(group);
                        }
                    } catch (IOException ignored) {
                        // Broadcast & unicast on UDP 49151 still operate even if multicast join is restricted.
                    }
                }
                this.peerUdpSocket = ms;
                this.peerUdpPort = ms.getLocalPort();
                Thread udpThread = new Thread(this::peerUdpLoop, "hongguo-tv-peer-udp");
                udpThread.setDaemon(true);
                udpThread.start();
                return this.peerUdpPort;
            } catch (IOException ignored) {
                return 0;
            }
        }

        synchronized void stop() {
            running.set(false);
            if (peerUdpSocket != null) {
                try { peerUdpSocket.close(); } catch (Exception ignored) {}
                peerUdpSocket = null;
            }
            peerUdpPort = 0;
            if (ssdpSocket != null) {
                try { ssdpSocket.close(); } catch (Exception ignored) {}
                ssdpSocket = null;
            }
            if (httpServer != null) {
                try { httpServer.close(); } catch (Exception ignored) {}
                httpServer = null;
            }
            if (workers != null) {
                workers.shutdownNow();
                workers = null;
            }
            httpPort = 0;
        }

        int port() { return httpPort; }
        int udpPort() { return peerUdpPort; }
        String hostIp() { return lanIp; }
        boolean isRunning() { return running.get() && httpServer != null && !httpServer.isClosed(); }

        static String buildSsdpReply(String packetText, String hostIp, int port, String udnUuid, String appVer) {
            if (packetText == null || hostIp == null || hostIp.isEmpty() || port <= 0) return null;
            String[] lines = packetText.split("\\r?\\n");
            if (lines.length == 0 || !lines[0].trim().toUpperCase(Locale.ROOT).startsWith("M-SEARCH ")) {
                return null;
            }
            String man = "";
            String st = "";
            for (int i = 1; i < lines.length; i++) {
                String line = lines[i];
                int colon = line.indexOf(':');
                if (colon <= 0) continue;
                String k = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                String v = line.substring(colon + 1).trim();
                if ("man".equals(k)) man = v;
                else if ("st".equals(k)) st = v;
            }
            if (!man.toLowerCase(Locale.ROOT).contains("ssdp:discover") || st.isEmpty()) {
                return null;
            }
            String ownUdn = "uuid:" + udnUuid;
            String replySt;
            if ("ssdp:all".equalsIgnoreCase(st)) {
                replySt = DEVICE_TYPE;
            } else if ("upnp:rootdevice".equalsIgnoreCase(st)
                || ownUdn.equalsIgnoreCase(st)
                || DEVICE_TYPE.equalsIgnoreCase(st)
                || SERVICE_AVT.equalsIgnoreCase(st)
                || SERVICE_RC.equalsIgnoreCase(st)
                || SERVICE_CM.equalsIgnoreCase(st)) {
                replySt = st;
            } else {
                return null;
            }
            String usn = ownUdn.equalsIgnoreCase(replySt) ? ownUdn : (ownUdn + "::" + replySt);
            String location = "http://" + hostIp + ":" + port + "/dmr/description.xml";
            String safeVer = (appVer == null || appVer.isEmpty()) ? "1.0" : appVer.replaceAll("[^0-9A-Za-z._-]", "");
            return "HTTP/1.1 200 OK\r\n"
                + "CACHE-CONTROL: max-age=1800\r\n"
                + "EXT:\r\n"
                + "LOCATION: " + location + "\r\n"
                + "SERVER: Android/13 UPnP/1.0 HongguoTV/" + safeVer + "\r\n"
                + "ST: " + replySt + "\r\n"
                + "USN: " + usn + "\r\n"
                + "CONTENT-LENGTH: 0\r\n\r\n";
        }

        static String buildPeerUdpReply(String packetText, String hostIp, int httpPort,
                                        String udnUuid, String friendlyName, String appVer) {
            if (packetText == null || hostIp == null || hostIp.isEmpty() || httpPort <= 0) return null;
            if (!packetText.trim().startsWith(PeerDirectCast.DISCOVER_REQ_MAGIC)) return null;
            try {
                return new JSONObject()
                    .put("ok", true)
                    .put("app", "hongguo-tv")
                    .put("ip", hostIp)
                    .put("port", httpPort)
                    .put("udn", "uuid:" + udnUuid)
                    .put("name", friendlyName == null ? "红果 TV" : friendlyName)
                    .put("version", appVer == null ? "1.0" : appVer)
                    .toString();
            } catch (Exception e) {
                return null;
            }
        }

        private void peerUdpLoop() {
            byte[] buf = new byte[1024];
            while (running.get()) {
                MulticastSocket ms = peerUdpSocket;
                if (ms == null || ms.isClosed()) break;
                try {
                    DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                    ms.receive(pkt);
                    InetAddress sender = pkt.getAddress();
                    if (!(sender instanceof Inet4Address)) continue;
                    String senderIp = sender.getHostAddress();
                    if (!isAllowedPeerIp(senderIp)) continue;
                    String req = new String(pkt.getData(), pkt.getOffset(), pkt.getLength(), StandardCharsets.UTF_8);
                    String reply = buildPeerUdpReply(req, lanIp, httpPort, udnUuid, friendlyName, appVersion);
                    if (reply != null) {
                        byte[] out = reply.getBytes(StandardCharsets.UTF_8);
                        DatagramPacket resp = new DatagramPacket(out, out.length, sender, pkt.getPort());
                        ms.send(resp);
                    }
                } catch (IOException e) {
                    if (!running.get()) break;
                }
            }
        }

        private void ssdpLoop() {
            byte[] buf = new byte[2048];
            while (running.get()) {
                MulticastSocket ms = ssdpSocket;
                if (ms == null || ms.isClosed()) break;
                try {
                    DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                    ms.receive(pkt);
                    InetAddress sender = pkt.getAddress();
                    if (!(sender instanceof Inet4Address)) continue;
                    String senderIp = sender.getHostAddress();
                    if (!isAllowedPeerIp(senderIp)) continue;
                    String req = new String(pkt.getData(), pkt.getOffset(), pkt.getLength(), StandardCharsets.ISO_8859_1);
                    String reply = buildSsdpReply(req, lanIp, httpPort, udnUuid, appVersion);
                    if (reply != null) {
                        byte[] out = reply.getBytes(StandardCharsets.US_ASCII);
                        DatagramPacket resp = new DatagramPacket(out, out.length, sender, pkt.getPort());
                        ms.send(resp);
                    }
                } catch (IOException e) {
                    if (!running.get()) break;
                }
            }
        }

        private void acceptHttpLoop() {
            while (running.get()) {
                ServerSocket ss = httpServer;
                if (ss == null || ss.isClosed()) break;
                try {
                    Socket client = ss.accept();
                    ExecutorService pool = workers;
                    if (pool != null && !pool.isShutdown()) {
                        pool.execute(() -> handleHttpClient(client));
                    } else {
                        client.close();
                    }
                } catch (IOException e) {
                    if (!running.get()) break;
                }
            }
        }

        private boolean isAllowedPeerIp(String ip) {
            if (ip == null || ip.isEmpty()) return false;
            if (allowLoopbackForTest && ("127.0.0.1".equals(ip) || "localhost".equalsIgnoreCase(ip))) return true;
            return DlnaNetwork.isPrivateIpv4(ip);
        }

        private void handleHttpClient(Socket socket) {
            try (Socket s = socket) {
                s.setSoTimeout(8_000);
                InetAddress remote = s.getInetAddress();
                String senderIp = remote == null ? "" : remote.getHostAddress();
                if (!isAllowedPeerIp(senderIp)) return;

                BufferedInputStream in = new BufferedInputStream(s.getInputStream(), 8192);
                OutputStream out = s.getOutputStream();

                String reqLine = readAsciiLine(in);
                if (reqLine == null || reqLine.isEmpty()) return;
                String[] parts = reqLine.split(" ");
                if (parts.length < 2) {
                    writeHttp(out, 400, "text/plain", "Bad Request", null);
                    return;
                }
                String method = parts[0].toUpperCase(Locale.ROOT);
                String rawTarget = parts[1];
                int qIdx = rawTarget.indexOf('?');
                String path = qIdx >= 0 ? rawTarget.substring(0, qIdx) : rawTarget;

                Map<String, String> headers = new LinkedHashMap<>();
                String hLine;
                int headerCount = 0;
                while ((hLine = readAsciiLine(in)) != null && !hLine.isEmpty()) {
                    if (++headerCount > 64) {
                        writeHttp(out, 400, "text/plain", "Too Many Headers", null);
                        return;
                    }
                    int colon = hLine.indexOf(':');
                    if (colon > 0) {
                        headers.put(hLine.substring(0, colon).trim().toLowerCase(Locale.ROOT), hLine.substring(colon + 1).trim());
                    }
                }

                int contentLen = 0;
                String cl = headers.get("content-length");
                if (cl != null && !cl.isEmpty()) {
                    try { contentLen = Integer.parseInt(cl); } catch (NumberFormatException e) { contentLen = -1; }
                }
                if (contentLen < 0 || contentLen > MAX_REQ_BODY) {
                    writeHttp(out, 413, "text/plain", "Payload Too Large", null);
                    return;
                }
                byte[] body = contentLen > 0 ? readExactBytes(in, contentLen) : new byte[0];

                routeHttp(method, path, headers, body, senderIp, out);
            } catch (Exception ignored) {
            }
        }

        private void routeHttp(String method, String path, Map<String, String> headers,
                               byte[] body, String senderIp, OutputStream out) throws Exception {
            if ("GET".equals(method) && "/dmr/description.xml".equals(path)) {
                writeHttp(out, 200, "text/xml; charset=\"utf-8\"", buildDescriptionXml(), null);
                return;
            }
            if ("GET".equals(method) && "/dmr/scpd/avtransport.xml".equals(path)) {
                writeHttp(out, 200, "text/xml; charset=\"utf-8\"",
                    buildCompactScpd("SetAVTransportURI", "SetNextAVTransportURI", "Play", "Pause", "Stop",
                        "Seek", "GetTransportInfo", "GetPositionInfo", "GetMediaInfo", "GetDeviceCapabilities", "GetTransportSettings"), null);
                return;
            }
            if ("GET".equals(method) && "/dmr/scpd/rendering.xml".equals(path)) {
                writeHttp(out, 200, "text/xml; charset=\"utf-8\"",
                    buildCompactScpd("GetVolume", "SetVolume", "GetMute", "SetMute"), null);
                return;
            }
            if ("GET".equals(method) && "/dmr/scpd/connection.xml".equals(path)) {
                writeHttp(out, 200, "text/xml; charset=\"utf-8\"",
                    buildCompactScpd("GetProtocolInfo", "GetCurrentConnectionIDs", "GetCurrentConnectionInfo"), null);
                return;
            }
            if (path.startsWith("/dmr/event/")) {
                if ("SUBSCRIBE".equals(method)) {
                    Map<String, String> extra = new LinkedHashMap<>();
                    extra.put("SID", "uuid:" + UUID.randomUUID());
                    extra.put("TIMEOUT", "Second-1800");
                    writeHttp(out, 200, "text/plain", "", extra);
                    return;
                }
                if ("UNSUBSCRIBE".equals(method)) {
                    writeHttp(out, 200, "text/plain", "", null);
                    return;
                }
            }
            if ("POST".equals(method) && "/dmr/control/avtransport".equals(path)) {
                handleAvTransportSoap(headers, body, out);
                return;
            }
            if ("POST".equals(method) && "/dmr/control/rendering".equals(path)) {
                handleRenderingSoap(headers, body, out);
                return;
            }
            if ("POST".equals(method) && "/dmr/control/connection".equals(path)) {
                handleConnectionSoap(headers, body, out);
                return;
            }
            if ("GET".equals(method) && PeerDirectCast.INFO_PATH.equals(path)) {
                JSONObject info = new JSONObject()
                    .put("ok", true)
                    .put("app", "hongguo-tv")
                    .put("name", friendlyName)
                    .put("udn", "uuid:" + udnUuid)
                    .put("version", appVersion)
                    .put("capabilities", new JSONArray(Arrays.asList("hongguo", "source", "iptv", "stream")));
                writeHttp(out, 200, "application/json; charset=utf-8", info.toString(), null);
                return;
            }
            if ("POST".equals(method) && PeerDirectCast.CAST_PATH.equals(path)) {
                try {
                    JSONObject payload = new JSONObject(new String(body, StandardCharsets.UTF_8));
                    String msg = controller.onPeerCast(payload, senderIp);
                    JSONObject ok = new JSONObject()
                        .put("ok", true)
                        .put("message", msg == null || msg.isEmpty() ? "已在电视端打开播放" : msg);
                    writeHttp(out, 200, "application/json; charset=utf-8", ok.toString(), null);
                } catch (Exception err) {
                    String errMsg = err.getMessage() == null || err.getMessage().isEmpty() ? "直投请求参数无效" : err.getMessage();
                    JSONObject fail = new JSONObject().put("ok", false).put("error", errMsg);
                    writeHttp(out, 200, "application/json; charset=utf-8", fail.toString(), null);
                }
                return;
            }
            writeHttp(out, 404, "text/plain", "Not Found", null);
        }

        private void handleAvTransportSoap(Map<String, String> headers, byte[] body, OutputStream out) throws IOException {
            DlnaXml.Node actionNode = extractSoapActionNode(body);
            if (actionNode == null) {
                writeSoapFault(out, "401", "Invalid Action");
                return;
            }
            String action = resolveActionName(headers.get("soapaction"), actionNode.name);
            Map<String, String> respFields = new LinkedHashMap<>();
            try {
                switch (action) {
                    case "SetAVTransportURI": {
                        String uri = actionNode.value("CurrentURI");
                        String meta = actionNode.value("CurrentURIMetaData");
                        validateCastStreamUri(uri);
                        lastSetUri = uri;
                        lastSetMeta = meta;
                        String title = extractDidlTitle(meta);
                        controller.onDmrSetMedia(uri, meta, title);
                        break;
                    }
                    case "SetNextAVTransportURI": {
                        String uri = actionNode.value("NextURI");
                        if (!uri.isEmpty()) validateCastStreamUri(uri);
                        nextUri = uri;
                        nextMeta = actionNode.value("NextURIMetaData");
                        break;
                    }
                    case "Play":
                        controller.onDmrPlay();
                        break;
                    case "Pause":
                        controller.onDmrPause();
                        break;
                    case "Stop":
                        controller.onDmrStop();
                        break;
                    case "Seek": {
                        String target = actionNode.value("Target");
                        long ms = DlnaControl.timeMs(target);
                        controller.onDmrSeek(ms);
                        break;
                    }
                    case "GetTransportInfo": {
                        DmrState st = controller.onDmrQueryState();
                        respFields.put("CurrentTransportState", st.transportState);
                        respFields.put("CurrentTransportStatus", "OK");
                        respFields.put("CurrentSpeed", "1");
                        break;
                    }
                    case "GetPositionInfo": {
                        DmrState st = controller.onDmrQueryState();
                        String trackUri = st.currentUri.isEmpty() ? lastSetUri : st.currentUri;
                        String trackMeta = st.currentMeta.isEmpty() ? lastSetMeta : st.currentMeta;
                        String durStr = formatUpnpTime(st.durationMs);
                        String posStr = formatUpnpTime(st.positionMs);
                        respFields.put("Track", trackUri.isEmpty() ? "0" : "1");
                        respFields.put("TrackDuration", durStr);
                        respFields.put("TrackMetaData", trackMeta);
                        respFields.put("TrackURI", trackUri);
                        respFields.put("RelTime", posStr);
                        respFields.put("AbsTime", posStr);
                        respFields.put("RelCount", "2147483647");
                        respFields.put("AbsCount", "2147483647");
                        break;
                    }
                    case "GetMediaInfo": {
                        DmrState st = controller.onDmrQueryState();
                        String curUri = st.currentUri.isEmpty() ? lastSetUri : st.currentUri;
                        String curMeta = st.currentMeta.isEmpty() ? lastSetMeta : st.currentMeta;
                        respFields.put("NrTracks", curUri.isEmpty() ? "0" : "1");
                        respFields.put("MediaDuration", formatUpnpTime(st.durationMs));
                        respFields.put("CurrentURI", curUri);
                        respFields.put("CurrentURIMetaData", curMeta);
                        respFields.put("NextURI", nextUri);
                        respFields.put("NextURIMetaData", nextMeta);
                        respFields.put("PlayMedium", "NETWORK");
                        respFields.put("RecordMedium", "NOT_IMPLEMENTED");
                        respFields.put("WriteStatus", "NOT_IMPLEMENTED");
                        break;
                    }
                    case "GetDeviceCapabilities":
                        respFields.put("PlayMedia", "NETWORK,NONE");
                        respFields.put("RecMedia", "NOT_IMPLEMENTED");
                        respFields.put("RecQualityModes", "NOT_IMPLEMENTED");
                        break;
                    case "GetTransportSettings":
                        respFields.put("PlayMode", "NORMAL");
                        respFields.put("RecQualityMode", "NOT_IMPLEMENTED");
                        break;
                    default:
                        writeSoapFault(out, "401", "Invalid Action");
                        return;
                }
                writeSoapResponse(out, SERVICE_AVT, action, respFields);
            } catch (IllegalArgumentException badArg) {
                writeSoapFault(out, "402", "Invalid Args");
            } catch (Exception err) {
                writeSoapFault(out, "501", "Action Failed");
            }
        }

        private void handleRenderingSoap(Map<String, String> headers, byte[] body, OutputStream out) throws IOException {
            DlnaXml.Node actionNode = extractSoapActionNode(body);
            if (actionNode == null) {
                writeSoapFault(out, "401", "Invalid Action");
                return;
            }
            String action = resolveActionName(headers.get("soapaction"), actionNode.name);
            Map<String, String> respFields = new LinkedHashMap<>();
            try {
                switch (action) {
                    case "GetVolume":
                        respFields.put("CurrentVolume", Integer.toString(controller.onDmrQueryState().volume));
                        break;
                    case "SetVolume": {
                        int vol = Integer.parseInt(actionNode.value("DesiredVolume"));
                        controller.onDmrSetVolume(Math.max(0, Math.min(100, vol)));
                        break;
                    }
                    case "GetMute":
                        respFields.put("CurrentMute", controller.onDmrQueryState().muted ? "1" : "0");
                        break;
                    case "SetMute": {
                        String v = actionNode.value("DesiredMute");
                        controller.onDmrSetMute("1".equals(v) || "true".equalsIgnoreCase(v));
                        break;
                    }
                    default:
                        writeSoapFault(out, "401", "Invalid Action");
                        return;
                }
                writeSoapResponse(out, SERVICE_RC, action, respFields);
            } catch (Exception e) {
                writeSoapFault(out, "402", "Invalid Args");
            }
        }

        private void handleConnectionSoap(Map<String, String> headers, byte[] body, OutputStream out) throws IOException {
            DlnaXml.Node actionNode = extractSoapActionNode(body);
            if (actionNode == null) {
                writeSoapFault(out, "401", "Invalid Action");
                return;
            }
            String action = resolveActionName(headers.get("soapaction"), actionNode.name);
            Map<String, String> respFields = new LinkedHashMap<>();
            switch (action) {
                case "GetProtocolInfo":
                    respFields.put("Source", "");
                    respFields.put("Sink", String.join(",",
                        "http-get:*:video/mp4:*",
                        "http-get:*:application/vnd.apple.mpegurl:*",
                        "http-get:*:application/x-mpegURL:*",
                        "http-get:*:video/mp2t:*",
                        "http-get:*:video/x-matroska:*",
                        "http-get:*:video/*:*",
                        "http-get:*:audio/*:*"));
                    break;
                case "GetCurrentConnectionIDs":
                    respFields.put("ConnectionIDs", "0");
                    break;
                case "GetCurrentConnectionInfo":
                    respFields.put("RcsID", "0");
                    respFields.put("AVTransportID", "0");
                    respFields.put("ProtocolInfo", "");
                    respFields.put("PeerConnectionManager", "");
                    respFields.put("PeerConnectionID", "-1");
                    respFields.put("Direction", "Input");
                    respFields.put("Status", "OK");
                    break;
                default:
                    writeSoapFault(out, "401", "Invalid Action");
                    return;
            }
            writeSoapResponse(out, SERVICE_CM, action, respFields);
        }

        private void validateCastStreamUri(String rawUri) {
            URI checked = TvBoxHttp.validateUri(rawUri, allowLoopbackForTest);
            if (checked == null || (!allowLoopbackForTest && TvBoxHttp.isLoopbackHost(checked.getHost()))) {
                throw new IllegalArgumentException("Invalid CurrentURI");
            }
        }

        private String buildDescriptionXml() throws IOException {
            StringBuilder sb = new StringBuilder(1024);
            sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>");
            sb.append("<root xmlns=\"urn:schemas-upnp-org:device-1-0\">");
            sb.append("<specVersion><major>1</major><minor>0</minor></specVersion>");
            sb.append("<device>");
            appendXmlTag(sb, "deviceType", DEVICE_TYPE);
            appendXmlTag(sb, "friendlyName", friendlyName);
            appendXmlTag(sb, "manufacturer", "Hongguo");
            appendXmlTag(sb, "modelName", "Hongguo TV MediaRenderer");
            appendXmlTag(sb, "modelNumber", appVersion);
            appendXmlTag(sb, "UDN", "uuid:" + udnUuid);
            sb.append("<serviceList>");
            appendServiceXml(sb, SERVICE_AVT, "urn:upnp-org:serviceId:AVTransport",
                "/dmr/scpd/avtransport.xml", "/dmr/control/avtransport", "/dmr/event/avtransport");
            appendServiceXml(sb, SERVICE_RC, "urn:upnp-org:serviceId:RenderingControl",
                "/dmr/scpd/rendering.xml", "/dmr/control/rendering", "/dmr/event/rendering");
            appendServiceXml(sb, SERVICE_CM, "urn:upnp-org:serviceId:ConnectionManager",
                "/dmr/scpd/connection.xml", "/dmr/control/connection", "/dmr/event/connection");
            sb.append("</serviceList></device></root>");
            return sb.toString();
        }

        private static void appendServiceXml(StringBuilder sb, String type, String id,
                                             String scpd, String control, String event) throws IOException {
            sb.append("<service>");
            appendXmlTag(sb, "serviceType", type);
            appendXmlTag(sb, "serviceId", id);
            appendXmlTag(sb, "SCPDURL", scpd);
            appendXmlTag(sb, "controlURL", control);
            appendXmlTag(sb, "eventSubURL", event);
            sb.append("</service>");
        }

        private static String buildCompactScpd(String... actions) throws IOException {
            StringBuilder sb = new StringBuilder(512);
            sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>");
            sb.append("<scpd xmlns=\"urn:schemas-upnp-org:service-1-0\">");
            sb.append("<specVersion><major>1</major><minor>0</minor></specVersion><actionList>");
            for (String act : actions) {
                sb.append("<action>");
                appendXmlTag(sb, "name", act);
                sb.append("</action>");
            }
            sb.append("</actionList><serviceStateTable/></scpd>");
            return sb.toString();
        }

        private static DlnaXml.Node extractSoapActionNode(byte[] body) {
            try {
                DlnaXml.Node env = DlnaXml.parse(body);
                if (!"Envelope".equals(env.name)) return null;
                DlnaXml.Node b = env.child("Body");
                if (b == null || b.children.isEmpty()) return null;
                return b.children.get(0);
            } catch (Exception e) {
                return null;
            }
        }

        private static String resolveActionName(String soapActionHeader, String xmlLocalName) {
            if (xmlLocalName != null && !xmlLocalName.isEmpty()) return xmlLocalName;
            if (soapActionHeader == null) return "";
            String clean = soapActionHeader.replace("\"", "").trim();
            int hash = clean.lastIndexOf('#');
            return hash >= 0 ? clean.substring(hash + 1) : clean;
        }

        private static String extractDidlTitle(String metaXml) {
            if (metaXml == null || metaXml.isEmpty()) return "";
            try {
                DlnaXml.Node root = DlnaXml.parse(metaXml.getBytes(StandardCharsets.UTF_8));
                for (DlnaXml.Node child : root.children) {
                    if ("item".equals(child.name)) {
                        String t = child.value("title");
                        if (!t.isEmpty()) return t;
                    }
                }
            } catch (Exception ignored) {}
            return "";
        }

        private static void writeSoapResponse(OutputStream out, String serviceNs, String action,
                                              Map<String, String> fields) throws IOException {
            StringBuilder sb = new StringBuilder(512);
            sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>");
            sb.append("<s:Envelope xmlns:s=\"").append(SOAP_NS)
                .append("\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>");
            sb.append("<u:").append(action).append("Response xmlns:u=\"").append(serviceNs).append("\">");
            for (Map.Entry<String, String> e : fields.entrySet()) {
                appendXmlTag(sb, e.getKey(), e.getValue() == null ? "" : e.getValue());
            }
            sb.append("</u:").append(action).append("Response></s:Body></s:Envelope>");
            writeHttp(out, 200, "text/xml; charset=\"utf-8\"", sb.toString(), null);
        }

        private static void writeSoapFault(OutputStream out, String errCode, String errDesc) throws IOException {
            StringBuilder sb = new StringBuilder(384);
            sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>");
            sb.append("<s:Envelope xmlns:s=\"").append(SOAP_NS)
                .append("\"><s:Body><s:Fault><faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail>");
            sb.append("<UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\">");
            appendXmlTag(sb, "errorCode", errCode);
            appendXmlTag(sb, "errorDescription", errDesc);
            sb.append("</UPnPError></detail></s:Fault></s:Body></s:Envelope>");
            writeHttp(out, 500, "text/xml; charset=\"utf-8\"", sb.toString(), null);
        }

        private static void appendXmlTag(StringBuilder sb, String tag, String value) throws IOException {
            sb.append('<').append(tag).append('>').append(DlnaXml.escape(value == null ? "" : value))
                .append("</").append(tag).append('>');
        }

        static String formatUpnpTime(long ms) {
            long totalSec = Math.max(0L, ms / 1000L);
            long h = totalSec / 3600L;
            long m = (totalSec % 3600L) / 60L;
            long s = totalSec % 60L;
            return String.format(Locale.ROOT, "%02d:%02d:%02d", h, m, s);
        }

        private static void writeHttp(OutputStream out, int status, String contentType,
                                      String utf8Body, Map<String, String> extraHeaders) throws IOException {
            byte[] payload = (utf8Body == null ? "" : utf8Body).getBytes(StandardCharsets.UTF_8);
            String reason = status == 200 ? "OK" : status == 400 ? "Bad Request"
                : status == 404 ? "Not Found" : status == 413 ? "Payload Too Large" : "Internal Server Error";
            StringBuilder hdr = new StringBuilder(256);
            hdr.append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n");
            hdr.append("Content-Type: ").append(contentType).append("\r\n");
            hdr.append("Content-Length: ").append(payload.length).append("\r\n");
            hdr.append("Connection: close\r\n");
            if (extraHeaders != null) {
                for (Map.Entry<String, String> e : extraHeaders.entrySet()) {
                    hdr.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
                }
            }
            hdr.append("\r\n");
            out.write(hdr.toString().getBytes(StandardCharsets.US_ASCII));
            if (payload.length > 0) out.write(payload);
            out.flush();
        }

        private static String readAsciiLine(InputStream in) throws IOException {
            ByteArrayOutputStream buf = new ByteArrayOutputStream(128);
            int b;
            while ((b = in.read()) != -1) {
                if (b == '\n') break;
                if (b != '\r') buf.write(b);
                if (buf.size() > 8192) throw new IOException("Header line too long");
            }
            if (b == -1 && buf.size() == 0) return null;
            return new String(buf.toByteArray(), StandardCharsets.ISO_8859_1);
        }

        private static byte[] readExactBytes(InputStream in, int len) throws IOException {
            byte[] out = new byte[len];
            int off = 0;
            while (off < len) {
                int n = in.read(out, off, len - off);
                if (n < 0) throw new EOFException("Incomplete HTTP body");
                off += n;
            }
            return out;
        }
    }

    // ==================== Android TV Lifecycle & Player Integration ====================

    static boolean isEnabled(Context context) {
        if (!BuildConfig.IS_TV || context == null) return false;
        SharedPreferences prefs = context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        return prefs.getBoolean("enabled", true);
    }

    static synchronized JSONObject setEnabled(Context context, boolean enabled) {
        if (context == null) return new JSONObject();
        Context app = context.getApplicationContext();
        SharedPreferences prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        prefs.edit().putBoolean("enabled", enabled).apply();
        if (BuildConfig.IS_TV && enabled) {
            ensureStartedIfTv(app);
        } else {
            stopService();
        }
        return statusJson(app);
    }

    static void ensureStartedAsync(Context context) {
        if (!BuildConfig.IS_TV || context == null) return;
        final Context app = context.getApplicationContext();
        BOOT_POOL.execute(() -> {
            try { ensureStartedIfTv(app); } catch (Throwable ignored) {}
        });
    }

    static synchronized void ensureStartedIfTv(Context context) {
        if (!BuildConfig.IS_TV || context == null || !isEnabled(context)) return;
        Context app = context.getApplicationContext();
        LanBinding lan = detectLanBinding();
        if (lan == null) return;
        if (activeEngine != null && activeEngine.isRunning() && lan.ip.equals(activeEngine.hostIp())) {
            return;
        }
        stopService();
        try {
            WifiManager wm = (WifiManager) app.getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                multicastLock = wm.createMulticastLock("hongguo-tv-dmr-receiver");
                multicastLock.setReferenceCounted(false);
                multicastLock.acquire();
            }
        } catch (Throwable ignored) {}

        try {
            String udn = readOrCreateUdn(app);
            String name = buildFriendlyName();
            Engine engine = new Engine(udn, name, BuildConfig.VERSION_NAME, buildAndroidController(app), false);
            engine.startHttp(lan.ip, PeerDirectCast.DEFAULT_HTTP_PORT);
            engine.startSsdp(lan.nif);
            engine.startPeerUdp(lan.nif, PeerDirectCast.PEER_UDP_PORT);
            activeEngine = engine;
        } catch (Throwable ignored) {
            stopService();
        }
    }

    static synchronized void stopService() {
        if (activeEngine != null) {
            activeEngine.stop();
            activeEngine = null;
        }
        if (multicastLock != null) {
            try { if (multicastLock.isHeld()) multicastLock.release(); } catch (Throwable ignored) {}
            multicastLock = null;
        }
    }

    static synchronized JSONObject statusJson(Context context) {
        JSONObject out = new JSONObject();
        try {
            boolean enabled = isEnabled(context);
            if (BuildConfig.IS_TV && enabled && (activeEngine == null || !activeEngine.isRunning())) {
                ensureStartedIfTv(context);
            }
            boolean running = activeEngine != null && activeEngine.isRunning();
            out.put("supported", BuildConfig.IS_TV);
            out.put("enabled", enabled);
            out.put("running", running);
            out.put("deviceName", buildFriendlyName());
            out.put("ip", running ? activeEngine.hostIp() : "");
            out.put("port", running ? activeEngine.port() : 0);
        } catch (Exception ignored) {}
        return out;
    }

    private static String readOrCreateUdn(Context app) {
        SharedPreferences prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String saved = prefs.getString("udn", "");
        if (saved != null && saved.matches("[0-9a-fA-F-]{36}")) return saved;
        String created = UUID.randomUUID().toString();
        prefs.edit().putString("udn", created).apply();
        return created;
    }

    static String buildFriendlyName() {
        String prefix = BuildConfig.NATIVE_UI ? "红果原生 TV" : "红果 TV";
        String model = Build.MODEL == null ? "" : Build.MODEL.replaceAll("[\\p{Cc}<>&\"']", "").trim();
        if (model.isEmpty() || model.length() > 24) return prefix;
        return prefix + " (" + model + ")";
    }

    private static Controller buildAndroidController(final Context app) {
        return new Controller() {
            @Override public void onDmrSetMedia(String uri, String meta, String title) {
                MAIN.post(() -> TvBoxPlayerActivity.launchOrUpdateDmr(app, title, uri, meta));
            }
            @Override public void onDmrPlay() {
                MAIN.post(TvBoxPlayerActivity::dmrPlay);
            }
            @Override public void onDmrPause() {
                MAIN.post(TvBoxPlayerActivity::dmrPause);
            }
            @Override public void onDmrStop() {
                MAIN.post(TvBoxPlayerActivity::dmrStop);
            }
            @Override public void onDmrSeek(long positionMs) {
                MAIN.post(() -> TvBoxPlayerActivity.dmrSeek(positionMs));
            }
            @Override public DmrState onDmrQueryState() {
                int vol = 80;
                boolean muted = false;
                try {
                    AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
                    if (am != null) {
                        int max = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                        int cur = Math.max(0, am.getStreamVolume(AudioManager.STREAM_MUSIC));
                        vol = Math.round((cur * 100f) / max);
                        if (Build.VERSION.SDK_INT >= 23) {
                            muted = am.isStreamMute(AudioManager.STREAM_MUSIC);
                        } else {
                            muted = cur == 0;
                        }
                    }
                } catch (Throwable ignored) {}
                TvBoxPlayerActivity.DmrSnapshot snap = TvBoxPlayerActivity.dmrSnapshot();
                return new DmrState(snap.state, snap.uri, snap.meta, snap.positionMs, snap.durationMs, vol, muted);
            }
            @Override public void onDmrSetVolume(int volume) {
                try {
                    AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
                    if (am != null) {
                        int max = Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                        int target = Math.round((Math.max(0, Math.min(100, volume)) * max) / 100f);
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, target, AudioManager.FLAG_SHOW_UI);
                    }
                } catch (Throwable ignored) {}
            }
            @Override public void onDmrSetMute(boolean muted) {
                try {
                    AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
                    if (am != null) {
                        if (Build.VERSION.SDK_INT >= 23) {
                            am.adjustStreamVolume(AudioManager.STREAM_MUSIC,
                                muted ? AudioManager.ADJUST_MUTE : AudioManager.ADJUST_UNMUTE,
                                AudioManager.FLAG_SHOW_UI);
                        } else if (muted) {
                            am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, AudioManager.FLAG_SHOW_UI);
                        }
                    }
                } catch (Throwable ignored) {}
            }
            @Override public String onPeerCast(JSONObject payload, String senderIp) throws Exception {
                return handleAndroidPeerCast(app, payload);
            }
        };
    }

    private static String handleAndroidPeerCast(final Context app, JSONObject payload) throws Exception {
        if (payload == null) throw new IOException("直投载荷为空");
        String kind = payload.optString("kind", "").trim();
        if ("hongguo".equals(kind)) {
            final JSONObject series = LibraryStore.series(payload.getJSONObject("series"));
            if (!series.optString("seriesId", "").matches("[0-9]{6,30}")) {
                throw new IOException("剧集 ID 格式无效");
            }
            final JSONObject episode = LibraryStore.episode(payload.getJSONObject("episode"));
            JSONArray rawEps = payload.getJSONArray("episodes");
            if (rawEps.length() == 0 || rawEps.length() > 1000) throw new IOException("分集列表数量超出范围");
            final JSONArray checkedEps = new JSONArray();
            Set<String> seenVids = new HashSet<>();
            Set<Integer> seenIdx = new HashSet<>();
            for (int i = 0; i < rawEps.length(); i++) {
                JSONObject ep = LibraryStore.episode(rawEps.getJSONObject(i));
                if (!seenVids.add(ep.getString("vid")) || !seenIdx.add(ep.getInt("index"))) {
                    throw new IOException("分集列表存在重复项");
                }
                checkedEps.put(ep);
            }
            final int startMs = (int) Math.max(0L, Math.min(Integer.MAX_VALUE, payload.optLong("positionMs", 0L)));
            final String quality = PlayerOptions.quality(payload.optString("quality", "auto"));
            final double speed = PlayerOptions.speed(payload.optDouble("speed", 1.0));
            final boolean autoplay = payload.optBoolean("autoplay", true);
            final boolean hasDanmaku = payload.has("danmaku");
            final boolean danmaku = payload.optBoolean("danmaku", false);

            MAIN.post(() -> {
                Intent intent = new Intent(app, PlayerActivity.class)
                    .putExtra("series", series.toString())
                    .putExtra("episode", episode.toString())
                    .putExtra("episodes", checkedEps.toString())
                    .putExtra("quality", quality)
                    .putExtra("speed", speed)
                    .putExtra("autoplay", autoplay)
                    .putExtra("startPositionMs", startMs);
                if (hasDanmaku) intent.putExtra("danmaku", danmaku);
                launchActivityOnTv(app, intent);
                Toast.makeText(app, "已接收手机红果直投：《" + series.optString("title", "短剧")
                    + "》第 " + episode.optInt("index", 1) + " 集", Toast.LENGTH_LONG).show();
            });
            return "电视正在原生播放《" + series.optString("title", "短剧") + "》";
        }

        if ("source".equals(kind)) {
            final String sourceId = payload.optString("sourceId", "").trim();
            final String rawSeriesId = payload.optString("rawSeriesId", "").trim();
            final String title = payload.optString("title", "外部影视").trim();
            final String coverUrl = payload.optString("coverUrl", "").trim();
            final int targetIndex = Math.max(1, payload.optInt("episodeIndex", 1));
            final int startMs = (int) Math.max(0L, Math.min(Integer.MAX_VALUE, payload.optLong("positionMs", 0L)));
            if ("hongguo".equals(sourceId) || !SourceModuleRuntime.IDS.contains(sourceId) || rawSeriesId.isEmpty()) {
                throw new IOException("电视端未收录该外部来源");
            }
            SOURCE_HANDOFF_POOL.execute(() -> resolveAndLaunchExternalSourceOnTv(app, sourceId, rawSeriesId, title, coverUrl, targetIndex, startMs));
            return "电视正在独立解析「" + title + "」第 " + targetIndex + " 集";
        }

        if ("iptv".equals(kind)) {
            final String channelName = payload.optString("channelName", "电视直播").trim();
            JSONArray urls = payload.optJSONArray("urls");
            if (urls == null || urls.length() == 0) throw new IOException("缺少直播线路");
            JSONArray lines = new JSONArray();
            for (int i = 0; i < urls.length() && i < 12; i++) {
                String u = urls.optString(i, "").trim();
                URI checked = TvBoxHttp.validateUri(u, false);
                if (checked != null && !TvBoxHttp.isLoopbackHost(checked.getHost())) {
                    lines.put(new JSONObject()
                        .put("flag", "直播线" + (lines.length() + 1))
                        .put("episodes", new JSONArray().put(new JSONObject()
                            .put("name", channelName)
                            .put("url", checked.toASCIIString()))));
                }
            }
            if (lines.length() == 0) throw new IOException("直播线路地址无效");
            final JSONObject tvPayload = new JSONObject()
                .put("siteKey", "__dmr__")
                .put("siteName", "手机直播直投")
                .put("vodId", "")
                .put("vodName", channelName)
                .put("lines", lines)
                .put("lineIndex", 0)
                .put("epIndex", 0);
            MAIN.post(() -> {
                String id = TvBoxPlayerActivity.stashLaunchPayload(tvPayload);
                launchActivityOnTv(app, new Intent(app, TvBoxPlayerActivity.class).putExtra("launchId", id));
                Toast.makeText(app, "已接收手机直播直投：" + channelName, Toast.LENGTH_SHORT).show();
            });
            return "电视已切换至直播频道：" + channelName;
        }

        if ("stream".equals(kind)) {
            final String title = payload.optString("title", "手机直投").trim();
            final String epName = payload.optString("episodeName", "第1集").trim();
            final String rawUrl = payload.optString("url", "").trim();
            final long posMs = Math.max(0L, payload.optLong("positionMs", 0L));
            URI checked = TvBoxHttp.validateUri(rawUrl, false);
            if (checked == null || TvBoxHttp.isLoopbackHost(checked.getHost())) {
                throw new IOException("流地址仅限手机回环，请改用 DLNA 投屏");
            }
            final JSONObject tvPayload = new JSONObject()
                .put("siteKey", "__dmr__")
                .put("siteName", "手机直投")
                .put("vodId", "")
                .put("vodName", title)
                .put("lines", new JSONArray().put(new JSONObject()
                    .put("flag", "直投")
                    .put("episodes", new JSONArray().put(new JSONObject()
                        .put("name", epName)
                        .put("url", checked.toASCIIString())))))
                .put("lineIndex", 0)
                .put("epIndex", 0)
                .put("resumeMs", posMs);
            MAIN.post(() -> {
                String id = TvBoxPlayerActivity.stashLaunchPayload(tvPayload);
                launchActivityOnTv(app, new Intent(app, TvBoxPlayerActivity.class).putExtra("launchId", id));
                Toast.makeText(app, "已接收手机直投：" + title, Toast.LENGTH_SHORT).show();
            });
            return "电视已开始播放：" + title;
        }

        throw new IOException("不支持的直投类型：" + kind);
    }

    private static void resolveAndLaunchExternalSourceOnTv(Context app, String sourceId, String rawSeriesId,
                                                           String fallbackTitle, String fallbackCover,
                                                           int targetIndex, int startMs) {
        try {
            SourceService svc = SourceService.shared(app);
            CountDownLatch detailLatch = new CountDownLatch(1);
            AtomicReference<JSONObject> detailRef = new AtomicReference<>();
            AtomicReference<String> errRef = new AtomicReference<>();

            // Ensure non-adult source is enabled, or check detail directly if already enabled
            MAIN.post(() -> {
                try {
                    JSONObject req = new JSONObject()
                        .put("operation", "detail")
                        .put("sourceId", sourceId)
                        .put("seriesId", rawSeriesId);
                    svc.submit(req, new SourceService.Reply() {
                        @Override public void success(Object result, String playbackSession) {
                            if (result instanceof JSONObject) detailRef.set((JSONObject) result);
                            detailLatch.countDown();
                        }
                        @Override public void failure(String code, String message) {
                            errRef.set(message == null ? code : message);
                            detailLatch.countDown();
                        }
                    });
                } catch (Exception e) {
                    errRef.set(e.getMessage());
                    detailLatch.countDown();
                }
            });
            if (!detailLatch.await(30, TimeUnit.SECONDS) || detailRef.get() == null) {
                String msg = errRef.get() == null ? "电视端读取来源详情超时" : errRef.get();
                MAIN.post(() -> Toast.makeText(app, "直投取源未完成：" + msg, Toast.LENGTH_LONG).show());
                return;
            }
            JSONObject detail = detailRef.get();
            JSONArray eps = detail.optJSONArray("episodes");
            if (eps == null || eps.length() == 0) {
                MAIN.post(() -> Toast.makeText(app, "电视端未获取到剧集分集", Toast.LENGTH_LONG).show());
                return;
            }
            int idx = Math.max(0, Math.min(eps.length() - 1, targetIndex - 1));
            JSONObject chosenRaw = eps.getJSONObject(idx);
            String epId = chosenRaw.optString("episodeId", chosenRaw.optString("vid", ""));
            int epIndex = chosenRaw.optInt("index", idx + 1);
            String realRawSid = detail.optString("seriesId", rawSeriesId);
            String session = svc.openPlaybackSession(sourceId, realRawSid, epId);
            String playbackUrl = SourceMediaProxy.openBySessionId(session);

            String compositeSeriesId = sourceId + ":" + realRawSid;
            String cover = detail.optString("coverUrl", detail.optString("cover", fallbackCover));
            JSONObject seriesObj = new JSONObject()
                .put("seriesId", compositeSeriesId)
                .put("title", detail.optString("title", fallbackTitle))
                .put("coverUrl", cover)
                .put("episodeCount", eps.length());
            JSONObject epObj = new JSONObject()
                .put("vid", epId)
                .put("index", epIndex);
            JSONArray playerEps = new JSONArray();
            for (int i = 0; i < eps.length() && i < 1000; i++) {
                JSONObject r = eps.getJSONObject(i);
                if (!r.optBoolean("playable", true)) continue;
                String vid = r.optString("episodeId", r.optString("vid", "ep_" + (i + 1)));
                playerEps.put(new JSONObject()
                    .put("vid", vid)
                    .put("index", r.optInt("index", i + 1)));
            }
            JSONObject info = new JSONObject()
                .put("url", playbackUrl)
                .put("vid", epId)
                .put("seriesId", compositeSeriesId)
                .put("source", "source")
                .put("requestedQuality", "auto");
            PlaybackSources.Plan plan = PlaybackSources.registerInitial(info, compositeSeriesId, epId, "auto");
            JSONObject launchParams = new JSONObject()
                .put("quality", "auto")
                .put("playInfo", plan.json());
            MAIN.post(() -> {
                try {
                    Intent intent = PlayLauncher.build(app, seriesObj, epObj, playerEps, plan.url, false, launchParams)
                        .putExtra("startPositionMs", startMs);
                    launchActivityOnTv(app, intent);
                    Toast.makeText(app, "电视已独立播放《" + seriesObj.optString("title", fallbackTitle) + "》", Toast.LENGTH_SHORT).show();
                } catch (Exception launchErr) {
                    SourcePlaybackSessions.close(session);
                    Toast.makeText(app, "启动播放器失败：" + launchErr.getMessage(), Toast.LENGTH_LONG).show();
                }
            });
        } catch (Exception e) {
            MAIN.post(() -> Toast.makeText(app, "外部来源直投失败：" + (e.getMessage() == null ? "请改用 DLNA 投屏" : e.getMessage()), Toast.LENGTH_LONG).show());
        }
    }

    private static void launchActivityOnTv(Context app, Intent intent) {
        Activity fg = TvBoxHook.foregroundActivity();
        if (fg != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
            TvPlay.launch(fg, intent);
        } else {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            UpdateInstallCheckpoint.playerLaunching();
            app.startActivity(intent);
        }
    }

    private static final class LanBinding {
        final String ip;
        final NetworkInterface nif;
        LanBinding(String ip, NetworkInterface nif) { this.ip = ip; this.nif = nif; }
    }

    private static LanBinding detectLanBinding() {
        try {
            LanBinding fallback = null;
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            if (ifaces == null) return null;
            for (NetworkInterface nif : Collections.list(ifaces)) {
                if (!nif.isUp() || nif.isLoopback() || nif.isVirtual()) continue;
                String name = nif.getName() == null ? "" : nif.getName().toLowerCase(Locale.ROOT);
                if (name.startsWith("tun") || name.startsWith("utun") || name.startsWith("ppp")
                    || name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("dummy")) {
                    continue;
                }
                boolean preferred = name.startsWith("wlan") || name.startsWith("eth") || name.startsWith("en");
                for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                    if (!(addr instanceof Inet4Address) || addr.isLoopbackAddress() || addr.isLinkLocalAddress()) continue;
                    String ip = addr.getHostAddress();
                    if (ip == null || !DlnaNetwork.isPrivateIpv4(ip)) continue;
                    if (preferred) return new LanBinding(ip, nif);
                    if (fallback == null) fallback = new LanBinding(ip, nif);
                }
            }
            return fallback;
        } catch (Exception e) {
            return null;
        }
    }
}
