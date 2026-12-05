package io.github.jackotom.hongguo.android;

import android.content.Context;
import android.os.Build;
import android.util.Log;
import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.Socket;
import java.security.KeyStore;
import java.security.Provider;
import java.security.Security;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Brings modern TLS 1.2/1.3, ALPN h2, and modern public Root CAs (DigiCert G2/G3/G5, ISRG X1/X2,
 * GlobalSign R3-R6/R46/E46, GTS R1-R4, Sectigo/USERTrust, SSL.com, etc.) to tvNative on Android
 * 4.2-7.1 (API 17-25) while keeping strict certificate and hostname validation.
 *
 * No-op on API 26+ (phone/tv WebView lines and modern Android TVs).
 */
final class LegacyTlsCompat {
    private static final String TAG = "HongguoTls";
    private static volatile boolean installed;
    private static volatile SSLSocketFactory installedFactory;
    private static volatile X509TrustManager installedTrustManager;

    private LegacyTlsCompat() {}

    static synchronized void install(Context context) {
        if (installed || Build.VERSION.SDK_INT >= 26 || context == null) return;
        installed = true;
        try {
            // Capture the platform system TrustManager before inserting Conscrypt so the
            // device's own /system/etc/security/cacerts store remains the primary verifier.
            X509TrustManager systemTm = defaultSystemTrustManager();
            Provider conscrypt = Build.VERSION.SDK_INT < 24 ? installConscryptProvider() : null;
            X509TrustManager combined = systemTm;
            int rawId = context.getResources().getIdentifier("legacy_root_cas", "raw", context.getPackageName());
            if (rawId != 0) {
                try (InputStream in = context.getResources().openRawResource(rawId)) {
                    combined = buildCompositeTrustManager(systemTm, in, Build.VERSION.SDK_INT >= 24);
                } catch (Throwable error) {
                    Log.w(TAG, "load legacy_root_cas failed: " + error.getClass().getSimpleName());
                }
            }
            if (conscrypt == null && combined == systemTm && Build.VERSION.SDK_INT >= 20) return;

            SSLContext sslContext = conscrypt != null
                ? SSLContext.getInstance("TLS", conscrypt)
                : SSLContext.getInstance("TLS");
            sslContext.init(null, new TrustManager[]{ combined }, null);
            SSLSocketFactory rawFactory = sslContext.getSocketFactory();
            SSLSocketFactory compatFactory = conscrypt != null ? rawFactory : new Tls12SocketFactory(rawFactory);
            SSLContext.setDefault(sslContext);
            HttpsURLConnection.setDefaultSSLSocketFactory(compatFactory);
            installedFactory = compatFactory;
            installedTrustManager = combined;
        } catch (Throwable error) {
            Log.w(TAG, "legacy TLS init skipped: " + error.getClass().getSimpleName());
        }
    }

    /** Applies the installed Conscrypt + modern Root CA stack to OkHttp clients when active. */
    static void configure(okhttp3.OkHttpClient.Builder builder) {
        SSLSocketFactory factory = installedFactory;
        X509TrustManager tm = installedTrustManager;
        if (factory != null && tm != null) {
            builder.sslSocketFactory(factory, tm);
        }
    }

    /** Both Conscrypt's BoringSSL and libVLC ship armeabi-v7a binaries compiled with NEONv1.
     *  Detect NEON support before loading them on 32-bit ARM so non-NEON ARMv7 CPUs (e.g.
     *  Tegra 2 or non-NEON kernels) degrade cleanly instead of crashing with SIGILL. */
    @SuppressWarnings("deprecation")
    static boolean hasArmNeon() {
        String abi = Build.VERSION.SDK_INT >= 21 && Build.SUPPORTED_ABIS != null && Build.SUPPORTED_ABIS.length > 0
            ? Build.SUPPORTED_ABIS[0] : Build.CPU_ABI;
        if (abi == null || !abi.startsWith("armeabi")) return true;
        StringBuilder info = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/cpuinfo"))) {
            for (String line; (line = reader.readLine()) != null; ) {
                info.append(line).append('\n');
            }
        } catch (Throwable ignored) {
            return true;
        }
        return hasArmNeon(abi, info.toString());
    }

    static boolean hasArmNeon(String abi, String cpuinfo) {
        if (abi == null || !abi.startsWith("armeabi")) return true;
        if (cpuinfo == null || cpuinfo.isEmpty()) return true;
        for (String line : cpuinfo.split("\n")) {
            String lower = line.toLowerCase(Locale.ROOT).trim();
            if (lower.startsWith("features")) {
                for (String token : lower.split("[\\s:]+")) {
                    if ("neon".equals(token) || "asimd".equals(token)) return true;
                }
                return false;
            }
        }
        return true;
    }

    private static Provider installConscryptProvider() {
        if (!hasArmNeon()) {
            Log.w(TAG, "conscrypt skipped: 32-bit ARM CPU lacks NEON");
            return null;
        }
        try {
            Class<?> cls = Class.forName("org.conscrypt.Conscrypt");
            // OkHttp 3.12's AndroidPlatform.supportsAlpn() checks for android.net.Network (API 21+)
            // OR a provider named "GMSCore_OpenSSL". Naming Conscrypt "GMSCore_OpenSSL" on API < 21
            // (when GMS is absent, the norm on Android 4.x TVs) enables ALPN h2 for player/v1.
            Provider provider;
            if (Build.VERSION.SDK_INT < 21 && Security.getProvider("GMSCore_OpenSSL") == null) {
                provider = (Provider) cls.getMethod("newProvider", String.class).invoke(null, "GMSCore_OpenSSL");
            } else {
                provider = (Provider) cls.getMethod("newProvider").invoke(null);
            }
            if (provider != null) {
                Security.insertProviderAt(provider, 1);
                return provider;
            }
        } catch (Throwable error) {
            Log.w(TAG, "conscrypt unavailable: " + error.getClass().getSimpleName());
        }
        return null;
    }

    static X509TrustManager defaultSystemTrustManager() throws Exception {
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init((KeyStore) null);
        for (TrustManager tm : tmf.getTrustManagers()) {
            if (tm instanceof X509TrustManager) return (X509TrustManager) tm;
        }
        throw new IllegalStateException("No default X509TrustManager");
    }

    /** Builds a strict composite X509TrustManager: tries system roots first, then bundled public roots. */
    static X509TrustManager buildCompositeTrustManager(X509TrustManager primary, InputStream pemStream, boolean useExtended) throws Exception {
        X509TrustManager bundled = loadBundledTrustManager(pemStream);
        if (bundled == null) return primary;
        if (useExtended && Build.VERSION.SDK_INT >= 24) {
            return new ExtendedCompositeTrustManager(primary, bundled);
        }
        return new CompositeTrustManager(primary, bundled);
    }

    static X509TrustManager loadBundledTrustManager(InputStream pemStream) throws Exception {
        CertificateFactory cf = CertificateFactory.getInstance("X.509");
        Collection<? extends Certificate> certs = cf.generateCertificates(pemStream);
        if (certs == null || certs.isEmpty()) return null;
        KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
        ks.load(null, null);
        int count = 0;
        for (Certificate cert : certs) {
            if (cert instanceof X509Certificate) {
                ks.setCertificateEntry("ca_" + (count++), cert);
            }
        }
        if (count == 0) return null;
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(ks);
        for (TrustManager tm : tmf.getTrustManagers()) {
            if (tm instanceof X509TrustManager) return (X509TrustManager) tm;
        }
        return null;
    }

    private static X509Certificate[] mergeIssuers(X509TrustManager a, X509TrustManager b) {
        List<X509Certificate> out = new ArrayList<>();
        if (a != null && a.getAcceptedIssuers() != null) Collections.addAll(out, a.getAcceptedIssuers());
        if (b != null && b.getAcceptedIssuers() != null) Collections.addAll(out, b.getAcceptedIssuers());
        return out.toArray(new X509Certificate[0]);
    }

    @SuppressWarnings("unchecked")
    private static List<X509Certificate> checkServerTrustedHost(X509TrustManager tm, X509Certificate[] chain, String authType, String host) throws CertificateException {
        try {
            Method m = tm.getClass().getMethod("checkServerTrusted", X509Certificate[].class, String.class, String.class);
            Object res = m.invoke(tm, chain, authType, host);
            if (res instanceof List) return (List<X509Certificate>) res;
        } catch (InvocationTargetException ite) {
            Throwable cause = ite.getTargetException();
            if (cause instanceof CertificateException) throw (CertificateException) cause;
            throw new CertificateException(cause);
        } catch (NoSuchMethodException ignored) {
            // Fall through to standard 2-arg checkServerTrusted.
        } catch (IllegalAccessException ignored) {
            // Fall through to standard 2-arg checkServerTrusted.
        }
        tm.checkServerTrusted(chain, authType);
        return Arrays.asList(chain);
    }

    /** API 17-23 safe composite TrustManager (never references X509ExtendedTrustManager). */
    static final class CompositeTrustManager implements X509TrustManager {
        private final X509TrustManager primary;
        private final X509TrustManager secondary;
        private final X509Certificate[] issuers;

        CompositeTrustManager(X509TrustManager primary, X509TrustManager secondary) {
            this.primary = primary;
            this.secondary = secondary;
            this.issuers = mergeIssuers(primary, secondary);
        }

        @Override public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            try { primary.checkClientTrusted(chain, authType); }
            catch (CertificateException first) {
                try { secondary.checkClientTrusted(chain, authType); }
                catch (CertificateException second) { throw first; }
            }
        }

        @Override public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            try { primary.checkServerTrusted(chain, authType); }
            catch (CertificateException first) {
                try { secondary.checkServerTrusted(chain, authType); }
                catch (CertificateException second) { throw first; }
            }
        }

        /** Required by android.net.http.X509TrustManagerExtensions (OkHttp CertificateChainCleaner). */
        @SuppressWarnings("unused")
        public List<X509Certificate> checkServerTrusted(X509Certificate[] chain, String authType, String host) throws CertificateException {
            try { return checkServerTrustedHost(primary, chain, authType, host); }
            catch (CertificateException first) {
                try { return checkServerTrustedHost(secondary, chain, authType, host); }
                catch (CertificateException second) { throw first; }
            }
        }

        @Override public X509Certificate[] getAcceptedIssuers() { return issuers.clone(); }
    }

    /** API 24+ extended TrustManager so endpoint identification works on both system and bundled roots. */
    @android.annotation.TargetApi(24)
    private static final class ExtendedCompositeTrustManager extends X509ExtendedTrustManager {
        private final X509TrustManager primary;
        private final X509TrustManager secondary;
        private final X509Certificate[] issuers;

        ExtendedCompositeTrustManager(X509TrustManager primary, X509TrustManager secondary) {
            this.primary = primary;
            this.secondary = secondary;
            this.issuers = mergeIssuers(primary, secondary);
        }

        @Override public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            try { primary.checkClientTrusted(chain, authType); }
            catch (CertificateException first) {
                try { secondary.checkClientTrusted(chain, authType); }
                catch (CertificateException second) { throw first; }
            }
        }

        @Override public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket) throws CertificateException {
            try { checkClientSocket(primary, chain, authType, socket); }
            catch (CertificateException first) {
                try { checkClientSocket(secondary, chain, authType, socket); }
                catch (CertificateException second) { throw first; }
            }
        }

        @Override public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine) throws CertificateException {
            try { checkClientEngine(primary, chain, authType, engine); }
            catch (CertificateException first) {
                try { checkClientEngine(secondary, chain, authType, engine); }
                catch (CertificateException second) { throw first; }
            }
        }

        @Override public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            try { primary.checkServerTrusted(chain, authType); }
            catch (CertificateException first) {
                try { secondary.checkServerTrusted(chain, authType); }
                catch (CertificateException second) { throw first; }
            }
        }

        @Override public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket) throws CertificateException {
            try { checkServerSocket(primary, chain, authType, socket); }
            catch (CertificateException first) {
                try { checkServerSocket(secondary, chain, authType, socket); }
                catch (CertificateException second) { throw first; }
            }
        }

        @Override public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine) throws CertificateException {
            try { checkServerEngine(primary, chain, authType, engine); }
            catch (CertificateException first) {
                try { checkServerEngine(secondary, chain, authType, engine); }
                catch (CertificateException second) { throw first; }
            }
        }

        @SuppressWarnings("unused")
        public List<X509Certificate> checkServerTrusted(X509Certificate[] chain, String authType, String host) throws CertificateException {
            try { return checkServerTrustedHost(primary, chain, authType, host); }
            catch (CertificateException first) {
                try { return checkServerTrustedHost(secondary, chain, authType, host); }
                catch (CertificateException second) { throw first; }
            }
        }

        @Override public X509Certificate[] getAcceptedIssuers() { return issuers.clone(); }

        private static void checkClientSocket(X509TrustManager tm, X509Certificate[] chain, String authType, Socket socket) throws CertificateException {
            if (tm instanceof X509ExtendedTrustManager) ((X509ExtendedTrustManager) tm).checkClientTrusted(chain, authType, socket);
            else tm.checkClientTrusted(chain, authType);
        }

        private static void checkClientEngine(X509TrustManager tm, X509Certificate[] chain, String authType, SSLEngine engine) throws CertificateException {
            if (tm instanceof X509ExtendedTrustManager) ((X509ExtendedTrustManager) tm).checkClientTrusted(chain, authType, engine);
            else tm.checkClientTrusted(chain, authType);
        }

        private static void checkServerSocket(X509TrustManager tm, X509Certificate[] chain, String authType, Socket socket) throws CertificateException {
            if (tm instanceof X509ExtendedTrustManager) ((X509ExtendedTrustManager) tm).checkServerTrusted(chain, authType, socket);
            else tm.checkServerTrusted(chain, authType);
        }

        private static void checkServerEngine(X509TrustManager tm, X509Certificate[] chain, String authType, SSLEngine engine) throws CertificateException {
            if (tm instanceof X509ExtendedTrustManager) ((X509ExtendedTrustManager) tm).checkServerTrusted(chain, authType, engine);
            else tm.checkServerTrusted(chain, authType);
        }
    }

    /** Fallback wrapper when Conscrypt native library is unavailable on API 17-19: enables TLSv1.2/1.1 without SSLv3. */
    private static final class Tls12SocketFactory extends SSLSocketFactory {
        private final SSLSocketFactory delegate;

        Tls12SocketFactory(SSLSocketFactory delegate) { this.delegate = delegate; }

        @Override public String[] getDefaultCipherSuites() { return delegate.getDefaultCipherSuites(); }
        @Override public String[] getSupportedCipherSuites() { return delegate.getSupportedCipherSuites(); }

        @Override public Socket createSocket() throws IOException { return patch(delegate.createSocket(), null); }
        @Override public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException { return patch(delegate.createSocket(s, host, port, autoClose), host); }
        @Override public Socket createSocket(String host, int port) throws IOException { return patch(delegate.createSocket(host, port), host); }
        @Override public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException { return patch(delegate.createSocket(host, port, localHost, localPort), host); }
        @Override public Socket createSocket(InetAddress host, int port) throws IOException { return patch(delegate.createSocket(host, port), null); }
        @Override public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort) throws IOException { return patch(delegate.createSocket(address, port, localAddress, localPort), null); }

        private static Socket patch(Socket socket, String host) {
            if (socket instanceof SSLSocket) {
                SSLSocket ssl = (SSLSocket) socket;
                String[] supported = ssl.getSupportedProtocols();
                if (supported != null) {
                    List<String> want = new ArrayList<>();
                    for (String proto : new String[]{ "TLSv1.3", "TLSv1.2", "TLSv1.1" }) {
                        for (String s : supported) {
                            if (proto.equals(s)) { want.add(proto); break; }
                        }
                    }
                    if (!want.isEmpty()) ssl.setEnabledProtocols(want.toArray(new String[0]));
                }
                // Android 4.2-4.4 OpenSSLSocketFactoryImpl.createSocket(Socket, host, port, autoClose)
                // does not automatically enable SNI unless setHostname(host) is invoked.
                if (host != null && !host.isEmpty() && !isIpLiteral(host)) {
                    try {
                        socket.getClass().getMethod("setHostname", String.class).invoke(socket, host);
                    } catch (Throwable ignored) { }
                }
            }
            return socket;
        }

        private static boolean isIpLiteral(String host) {
            if (host.indexOf(':') >= 0) return true;
            for (int i = 0; i < host.length(); i++) {
                char c = host.charAt(i);
                if ((c < '0' || c > '9') && c != '.') return false;
            }
            return true;
        }
    }
}
