package io.github.jackotom.hongguo.android;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import javax.net.ssl.X509TrustManager;

/** Offline unit tests for Android 4.2-6.0 compatibility components: LegacyFiles, LegacyTlsCompat, OfficialAccountVault. */
public final class LegacyCompatTest {
    private static int checks;
    private static void check(boolean value, String message) { checks++; if (!value) throw new AssertionError(message); }
    private interface Action { void run() throws Exception; }
    private static void rejects(Action action, String message) {
        checks++;
        try { action.run(); } catch (Exception expected) { return; }
        throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2) throw new IllegalArgumentException("usage: LegacyCompatTest <legacy_root_cas.pem> <untrusted_selfsigned.pem>");
        File caPem = new File(args[0]);
        File untrustedPem = new File(args[1]);
        File tempDir = Files.createTempDirectory("hongguo-legacy-compat-").toFile();
        try {
            testLegacyFiles(tempDir);
            testLegacyTlsCompat(caPem, untrustedPem);
            testPreApi23Vault(tempDir);
            System.out.println("PASS LegacyCompatTest checks=" + checks + " legacyFiles=true compositeTrustManager=true preApi23Vault=true");
        } finally {
            deleteTree(tempDir);
        }
    }

    private static void testLegacyFiles(File root) throws Exception {
        File nested = new File(root, "a/b/payload.json");
        byte[] payload = "{\"ok\":true,\"zh\":\"红果短剧\"}".getBytes(StandardCharsets.UTF_8);
        LegacyFiles.writeAllBytes(nested, payload);
        check(nested.isFile(), "writeAllBytes creates parent dirs and file");
        check(Arrays.equals(payload, LegacyFiles.readAllBytes(nested)), "readAllBytes round-trips exact bytes");

        File copied = new File(root, "a/b/copied.json");
        LegacyFiles.copy(nested, copied, false);
        check(Arrays.equals(payload, LegacyFiles.readAllBytes(copied)), "copy preserves bytes");
        rejects(() -> LegacyFiles.copy(nested, copied, false), "copy without replaceExisting rejects existing target");

        File moved = new File(root, "a/b/moved.json");
        LegacyFiles.move(copied, moved, true);
        check(!copied.exists() && moved.isFile() && Arrays.equals(payload, LegacyFiles.readAllBytes(moved)), "move relocates bytes");

        // Pre-API 21 symlink detection (Build.VERSION.SDK_INT == 19 in this test runner).
        check(!LegacyFiles.isSymbolicLink(moved), "regular file is not reported as symlink");
        File link = new File(root, "a/b/symlink.json");
        Files.createSymbolicLink(link.toPath(), moved.toPath());
        check(LegacyFiles.isSymbolicLink(link), "real symlink detected on pre-API 21 fallback");
        check(LegacyFiles.deleteIfExists(link) && !link.exists(), "deleteIfExists removes symlink");
        check(LegacyFiles.deleteIfExists(link), "deleteIfExists succeeds cleanly when absent");
    }

    private static void testLegacyTlsCompat(File caPem, File untrustedPem) throws Exception {
        check(caPem.isFile() && caPem.length() > 10_000, "legacy_root_cas.pem exists and is non-empty");
        X509TrustManager bundled;
        try (FileInputStream in = new FileInputStream(caPem)) {
            bundled = LegacyTlsCompat.loadBundledTrustManager(in);
        }
        check(bundled != null, "loadBundledTrustManager succeeds");
        X509Certificate[] roots = bundled.getAcceptedIssuers();
        check(roots != null && roots.length >= 40, "bundled root store contains >= 40 modern public roots, got " + (roots == null ? 0 : roots.length));

        Date now = new Date();
        boolean sawDigiCertG2 = false, sawIsrgX1 = false, sawGtsR4 = false, sawGlobalSignR5 = false, sawUserTrustEcc = false, sawSslComEcc = false;
        X509Certificate digiCertG2 = null;
        for (X509Certificate cert : roots) {
            cert.checkValidity(now);
            String dn = cert.getSubjectX500Principal().getName();
            if (dn.contains("DigiCert Global Root G2")) { sawDigiCertG2 = true; digiCertG2 = cert; }
            if (dn.contains("ISRG Root X1")) sawIsrgX1 = true;
            if (dn.contains("GTS Root R4")) sawGtsR4 = true;
            if (dn.contains("GlobalSign ECC Root CA - R5")) sawGlobalSignR5 = true;
            if (dn.contains("USERTrust ECC Certification Authority")) sawUserTrustEcc = true;
            if (dn.contains("SSL.com Root Certification Authority ECC")) sawSslComEcc = true;
        }
        check(sawDigiCertG2 && sawIsrgX1 && sawGtsR4 && sawGlobalSignR5 && sawUserTrustEcc && sawSslComEcc,
            "all critical modern root CAs present and valid");

        // Primary TrustManager always rejects (simulating an Android 4.2/6.0 device lacking modern roots).
        X509TrustManager rejectingPrimary = new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] c, String a) throws CertificateException { throw new CertificateException("missing root"); }
            @Override public void checkServerTrusted(X509Certificate[] c, String a) throws CertificateException { throw new CertificateException("missing root"); }
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        };
        X509TrustManager composite;
        try (FileInputStream in = new FileInputStream(caPem)) {
            composite = LegacyTlsCompat.buildCompositeTrustManager(rejectingPrimary, in, false);
        }
        check(composite instanceof LegacyTlsCompat.CompositeTrustManager, "API < 24 uses CompositeTrustManager");
        X509Certificate[] trustedChain = new X509Certificate[]{ digiCertG2 };
        composite.checkServerTrusted(trustedChain, "RSA");
        checks++;
        List<X509Certificate> verified = ((LegacyTlsCompat.CompositeTrustManager) composite).checkServerTrusted(trustedChain, "RSA", "api5-normal-lq.fqnovel.com");
        check(verified != null && verified.size() == 1, "3-arg checkServerTrusted accepts bundled root");

        // Untrusted self-signed certificate MUST be strictly rejected (no trust-all!).
        X509Certificate untrusted;
        try (FileInputStream in = new FileInputStream(untrustedPem)) {
            untrusted = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(in);
        }
        X509Certificate[] badChain = new X509Certificate[]{ untrusted };
        rejects(() -> composite.checkServerTrusted(badChain, "RSA"), "untrusted self-signed cert rejected by 2-arg checkServerTrusted");
        rejects(() -> ((LegacyTlsCompat.CompositeTrustManager) composite).checkServerTrusted(badChain, "RSA", "evil.example"),
            "untrusted self-signed cert rejected by 3-arg checkServerTrusted");

        // ARMv7 NEON runtime guard for Conscrypt / libVLC.
        check(!LegacyTlsCompat.hasArmNeon("armeabi-v7a", "Features : swp half thumb fastmult vfp edsp vfpv3 tls vfpv4 idiva\n"),
            "non-NEON ARMv7 detected cleanly to prevent SIGILL");
        check(LegacyTlsCompat.hasArmNeon("armeabi-v7a", "Features : half thumb fastmult vfp edsp neon vfpv3 tls vfpv4\n"),
            "NEON ARMv7 enables Conscrypt/libVLC");
        check(LegacyTlsCompat.hasArmNeon("armeabi-v7a", "Features : fp asimd evtstrm aes pmull sha1 sha2 crc32\n"),
            "32-bit process on ARMv8 kernel (asimd) enables Conscrypt/libVLC");
        check(LegacyTlsCompat.hasArmNeon("arm64-v8a", "Features : fp\n"),
            "arm64-v8a always enables Conscrypt/libVLC");
    }

    private static void testPreApi23Vault(File root) throws Exception {
        File vaultDir = new File(root, "vault");
        OfficialAccountVault.initKeyDirectory(vaultDir);
        OfficialAccountVault vault = new OfficialAccountVault("test_slot_v1", "aad:slot:1".getBytes(StandardCharsets.UTF_8));
        String secret = "{\"sessionid\":\"tok_12345\",\"uid\":\"987654\"}";
        String sealed1 = vault.seal(secret);
        String sealed2 = vault.seal(secret);
        check(sealed1.startsWith("v0:"), "API < 23 vault seals with v0 Encrypt-then-MAC format");
        check(!sealed1.contains("tok_12345"), "sealed ciphertext does not expose plaintext");
        check(!sealed1.equals(sealed2), "distinct random IV per seal");
        check(secret.equals(vault.open(sealed1)), "round-trip open returns exact plaintext");
        check(secret.equals(vault.open(sealed2)), "second sealed copy opens cleanly");

        // Persisted key survives new vault instance.
        OfficialAccountVault reloaded = new OfficialAccountVault("test_slot_v1", "aad:slot:1".getBytes(StandardCharsets.UTF_8));
        check(secret.equals(reloaded.open(sealed1)), "reloaded vault opens persisted ciphertext");

        // Wrong AAD must fail MAC verification.
        OfficialAccountVault wrongAad = new OfficialAccountVault("test_slot_v1", "aad:slot:2".getBytes(StandardCharsets.UTF_8));
        rejects(() -> wrongAad.open(sealed1), "wrong AAD rejected by Encrypt-then-MAC");

        // Tampered ciphertext or tag must fail MAC verification.
        String[] parts = sealed1.split(":", -1);
        check(parts.length == 4, "v0 payload has 4 colon-separated segments");
        char flipped = parts[2].charAt(0) == 'A' ? 'B' : 'A';
        String badCt = parts[0] + ":" + parts[1] + ":" + flipped + parts[2].substring(1) + ":" + parts[3];
        rejects(() -> vault.open(badCt), "tampered ciphertext rejected");
        char flippedTag = parts[3].charAt(0) == 'A' ? 'B' : 'A';
        String badTag = parts[0] + ":" + parts[1] + ":" + parts[2] + ":" + flippedTag + parts[3].substring(1);
        rejects(() -> vault.open(badTag), "tampered HMAC tag rejected");
        rejects(() -> vault.open("iv:ct"), "API < 23 rejects non-v0 GCM ciphertext cleanly");

        // AccountTokenVault pre-API 23 scope-bound AAD test.
        AccountTokenVault tokenVault = new AccountTokenVault();
        String sealedToken = tokenVault.seal("secret_token_xyz", "https://example.invalid|u1");
        check("secret_token_xyz".equals(tokenVault.open(sealedToken, "https://example.invalid|u1")), "AccountTokenVault pre-23 round-trip");
        rejects(() -> tokenVault.open(sealedToken, "https://example.invalid|u2"), "AccountTokenVault rejects mismatched scope AAD");
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) for (File c : children) deleteTree(c);
        f.delete();
    }
}
