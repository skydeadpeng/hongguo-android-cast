package io.github.jackotom.hongguo.android;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicBoolean;

/** Entry to the digest adapter. On arm64 it is libhongguo_sdk.so in this process. A 32-bit process on a
 *  64-bit kernel (many TVs: armv8l) cannot map the AArch64 SDK image, so it runs the same adapter as the
 *  static arm64 program libhongguo_sdkx.so in a child process. Anything else simply has no SDK route
 *  and playback keeps using the signed-request ladder. */
final class SdkDigestBridge {
    private static volatile int state; // 0 unknown, 1 in-process library, 2 child process, -1 unavailable
    private static volatile String libraryDirectory;
    private static volatile File cachedImageFile;

    private SdkDigestBridge() { }

    /** The app's nativeLibraryDir, where the installer extracts the child-process adapter. */
    static void libraryDirectory(String directory) { libraryDirectory = directory; }

    /** Verified on-disk SDK image path, read only if the OS reclaims an idle child process. */
    static void imageFile(File file) { cachedImageFile = file; }

    /** True once this process can reach a digest adapter. */
    static synchronized boolean supported() {
        if (state == 0) {
            boolean loaded = false;
            try {
                if (android.os.Build.VERSION.SDK_INT >= 21) {
                    for (String abi : android.os.Build.SUPPORTED_ABIS) {
                        if ("arm64-v8a".equals(abi)) {
                            try { System.loadLibrary("hongguo_sdk"); state = 1; loaded = true; }
                            catch (Throwable ignored) { }
                            break;
                        }
                    }
                }
            } catch (Throwable ignored) { }
            if (!loaded) {
                try { state = Host.usable(libraryDirectory) ? 2 : -1; }
                catch (Throwable unavailable) { state = -1; }
            }
            trace("bridge state=" + state + " arch=" + System.getProperty("os.arch") + " libDir=" + libraryDirectory);
        }
        return state > 0;
    }

    private static void trace(String message) {
        try { android.util.Log.i("HongguoSDK", message); } catch (Throwable ignored) { }
    }

    /** True when the adapter runs in a child process (a 32-bit app on a 64-bit kernel). */
    static boolean childProcess() { return state == 2; }

    /** Maps the verified image; `carrier` is 1 for a memfd (Android 11+) and 0 for ashmem. */
    static int load(byte[] image, int carrier) { return state == 2 ? Host.load(image, carrier) : nativeLoad(image, carrier); }
    static String detail() { return state == 2 ? Host.detail() : nativeDetail(); }

    static native int nativeLoad(byte[] image, int carrier);
    static native int nativeDigest(byte[] payload, int selector, int seconds, byte[] out);
    static native int nativeReady();
    static native String nativeDetail();

    /** The raw digest call, as a seam so the adapter below stays testable without the library. */
    interface Native {
        int digest(byte[] payload, int selector, int seconds, byte[] out);
        String detail();
    }

    static final Native NATIVE = new Native() {
        @Override public int digest(byte[] payload, int selector, int seconds, byte[] out) {
            return state == 2 ? Host.digest(payload, selector, seconds, out) : nativeDigest(payload, selector, seconds, out);
        }
        @Override public String detail() { return SdkDigestBridge.detail(); }
    };

    /** The image faulted or overran its call. It is not offered another chance in this process. */
    static final class Broken extends java.io.IOException { Broken(String message) { super(message); } }

    /** The signing core over a 20-byte digest call: the signature binds the first 16 bytes, exactly as
     *  the reference's own adapter slices them. */
    static SdkSigner.Core core(Native nativeDigest) {
        return (payload, selector, seconds) -> {
            byte[] out = new byte[20];
            int status = nativeDigest.digest(payload, selector, seconds, out);
            // Statuses of the native adapter: 5 not usable, 8 the image faulted, 9 the call overran its budget.
            boolean broken = status == 5 || status == 8 || status == 9;
            String detail = "SDK 摘要失败 " + status + ": " + nativeDigest.detail();
            if (broken) throw new Broken(detail);
            if (status != 0) throw new java.io.IOException(detail);
            return java.util.Arrays.copyOf(out, 16);
        };
    }

    /** One long-lived child running libhongguo_sdkx.so. Calls are serialised; a call that does not answer
     *  in time kills the child and retires the route (5). If the OS reclaims an idle child between calls
     *  (EOF / broken pipe, never a timeout or image fault), Host restarts it up to MAX_RESTARTS times
     *  using the hash-verified on-disk image so long TV sessions stay resilient without keeping a 4.5 MB
     *  heap copy in 32-bit ART. */
    static final class Host {
        static final String NAME = "libhongguo_sdkx.so";
        static final int MAX_RESTARTS = 2;
        private static final int IMAGE_SIZE = 4501136, PAYLOAD_SIZE = 52, DIGEST_SIZE = 20;
        private static final long START_MILLIS = 5000, LOAD_MILLIS = 20000, CALL_MILLIS = 8000;
        private static Process process;
        private static DataInputStream input;
        private static OutputStream output;
        private static String lastDetail = "";
        private static boolean dead;
        private static int loadedCarrier = 1;
        private static int restarts;

        private Host() { }

        /** The executable is present and the kernel can run arm64 code. Nothing is started here. */
        static boolean usable(String directory) {
            if (directory == null) return false;
            String machine = String.valueOf(System.getProperty("os.arch")).toLowerCase(java.util.Locale.ROOT);
            if (!machine.startsWith("armv8") && !machine.startsWith("aarch64") && !machine.startsWith("arm64")) return false;
            File program = new File(directory, NAME);
            return program.isFile() && program.canExecute();
        }

        static boolean canRecover(boolean timedOut, int restartCount, File file) {
            return !timedOut && restartCount < MAX_RESTARTS && file != null && file.isFile() && file.length() == IMAGE_SIZE;
        }

        static synchronized int load(byte[] image, int carrier) {
            if (image == null || image.length != IMAGE_SIZE) return 1;
            AtomicBoolean timedOut = new AtomicBoolean();
            try {
                if (!started()) return 4;
                int status = sendLoad(image, carrier, timedOut);
                if (status == 0) loadedCarrier = carrier;
                return status;
            } catch (IOException failure) { return fail("子进程摘要加载失败: " + failure.getMessage()); }
        }

        static synchronized int digest(byte[] payload, int selector, int seconds, byte[] out) {
            if (payload == null || payload.length != PAYLOAD_SIZE || out == null || out.length != DIGEST_SIZE) return 1;
            if (dead || process == null) return 5;
            byte[] request = new byte[1 + PAYLOAD_SIZE + 8];
            request[0] = 'D';
            System.arraycopy(payload, 0, request, 1, PAYLOAD_SIZE);
            le(request, 1 + PAYLOAD_SIZE, selector);
            le(request, 1 + PAYLOAD_SIZE + 4, seconds);
            AtomicBoolean timedOut = new AtomicBoolean();
            try {
                return exchange(CALL_MILLIS, true, out, timedOut, request);
            } catch (IOException failure) {
                // Only an unexpected pipe break (e.g. TV LMK killing the idle child) is eligible for restart;
                // a timed-out call always retires the route immediately.
                if (canRecover(timedOut.get(), restarts, cachedImageFile) && restartAndReload()) {
                    AtomicBoolean retryTimedOut = new AtomicBoolean();
                    try { return exchange(CALL_MILLIS, true, out, retryTimedOut, request); }
                    catch (IOException retryFailure) { return fail("子进程重启后摘要失败: " + retryFailure.getMessage()); }
                }
                return fail("子进程摘要调用失败: " + failure.getMessage());
            }
        }

        static synchronized String detail() { return lastDetail; }

        private static int sendLoad(byte[] image, int carrier, AtomicBoolean timedOut) throws IOException {
            byte[] head = new byte[5];
            head[0] = 'L';
            le(head, 1, carrier);
            return exchange(LOAD_MILLIS, false, null, timedOut, head, image);
        }

        private static boolean restartAndReload() {
            restarts++;
            resetProcess();
            File file = cachedImageFile;
            try {
                byte[] image = LegacyFiles.readAllBytes(file);
                if (image.length != IMAGE_SIZE) return false;
                byte[] expected = DanmakuSigner.unhex(SdkAssets.IMAGE_SHA256);
                byte[] actual = MessageDigest.getInstance("SHA-256").digest(image);
                if (!MessageDigest.isEqual(actual, expected)) return false;
                if (!started()) return false;
                AtomicBoolean timedOut = new AtomicBoolean();
                int status = sendLoad(image, loadedCarrier, timedOut);
                if (status != 0) return false;
                trace("child restarted (#" + restarts + ")");
                return true;
            } catch (Exception ignored) {
                resetProcess();
                return false;
            }
        }

        private static void resetProcess() {
            Process child = process;
            process = null;
            input = null;
            output = null;
            if (child != null) child.destroy();
        }

        private static boolean started() throws IOException {
            if (dead) return false;
            if (process != null) return true;
            File program = new File(libraryDirectory, NAME);
            Process child = new ProcessBuilder(program.getAbsolutePath()).start();
            process = child;
            input = new DataInputStream(new BufferedInputStream(child.getInputStream()));
            output = new BufferedOutputStream(child.getOutputStream());
            AtomicBoolean timedOut = new AtomicBoolean();
            Thread watchdog = watch(START_MILLIS, timedOut);
            try {
                byte[] magic = new byte[4];
                input.readFully(magic);
                if (magic[0] != 'H' || magic[1] != 'G' || magic[2] != 'S' || magic[3] != 'X') throw new IOException("握手无效");
            } finally { watchdog.interrupt(); }
            return true;
        }

        private static int exchange(long millis, boolean withDigest, byte[] out, AtomicBoolean timedOut, byte[]... parts) throws IOException {
            Thread watchdog = watch(millis, timedOut);
            try {
                for (byte[] part : parts) output.write(part);
                output.flush();
                byte[] status = new byte[4];
                input.readFully(status);
                if (withDigest) input.readFully(out);
                int length = (input.readUnsignedByte()) | (input.readUnsignedByte() << 8);
                if (length > 1024) throw new IOException("说明过长");
                byte[] text = new byte[length];
                input.readFully(text);
                lastDetail = new String(text, StandardCharsets.UTF_8);
                return (status[0] & 0xff) | (status[1] & 0xff) << 8 | (status[2] & 0xff) << 16 | (status[3] & 0xff) << 24;
            } finally { watchdog.interrupt(); }
        }

        /** Kills the child if the current call does not finish in time; the blocked read then fails. */
        private static Thread watch(long millis, AtomicBoolean timedOut) {
            final Process child = process;
            Thread watchdog = new Thread(() -> {
                try { Thread.sleep(millis); }
                catch (InterruptedException finished) { return; }
                timedOut.set(true);
                if (child != null) child.destroy();
            }, "hongguo-sdkx-watchdog");
            watchdog.setDaemon(true);
            watchdog.start();
            return watchdog;
        }

        private static int fail(String detail) {
            lastDetail = detail;
            dead = true;
            resetProcess();
            return 5;
        }

        private static void le(byte[] target, int at, int value) {
            target[at] = (byte) value;
            target[at + 1] = (byte) (value >>> 8);
            target[at + 2] = (byte) (value >>> 16);
            target[at + 3] = (byte) (value >>> 24);
        }
    }
}
