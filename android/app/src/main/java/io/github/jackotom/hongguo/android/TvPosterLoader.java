package io.github.jackotom.hongguo.android;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;
import java.io.File;
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.*;

/** Bounded artwork loading for native TV UI.
 *  Supports official Hongguo covers (with WebP twin rewrite), 25-source protected/encrypted covers
 *  (Douban Referer, AES-128-CBC, Beabox XOR 0x12), and TVBox /tvbox-img or HTTP/HTTPS posters. */
final class TvPosterLoader {
    private static volatile Handler mainHandler;
    private static volatile LruCache<String, Bitmap> cache;
    private static final ExecutorService WORK = new ThreadPoolExecutor(3, 3, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(96), r -> {
        Thread thread = new Thread(r, "hongguo-posters"); thread.setDaemon(true); return thread;
    });
    private static final ScheduledExecutorService TIMER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "hongguo-poster-timeout"); thread.setDaemon(true); return thread;
    });
    // Only touched on the main thread. Recycled views are checked by URL before delivery.
    private static final Map<String, List<WeakReference<ImageView>>> WAITING = new HashMap<>();

    private static Handler main() {
        Handler h = mainHandler;
        if (h == null) {
            synchronized (TvPosterLoader.class) {
                if (mainHandler == null) mainHandler = new Handler(Looper.getMainLooper());
                h = mainHandler;
            }
        }
        return h;
    }

    private static LruCache<String, Bitmap> cache() {
        LruCache<String, Bitmap> c = cache;
        if (c == null) {
            synchronized (TvPosterLoader.class) {
                if (cache == null) {
                    cache = new LruCache<String, Bitmap>(10 * 1024 * 1024) {
                        @Override protected int sizeOf(String key, Bitmap value) { return value.getAllocationByteCount(); }
                    };
                }
                c = cache;
            }
        }
        return c;
    }

    static void trimMemory() {
        LruCache<String, Bitmap> c = cache;
        if (c != null) c.evictAll();
    }

    static String normalizeArtworkUrl(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return "";
        if (trimmed.contains(TvBoxHook.IMAGE_PROXY_PATH + "?")) return trimmed;
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("https://")) return trimmed;
        return EpisodeResolver.publicHttpsUrl(trimmed);
    }

    static void bind(ImageView view, String raw, String title) {
        String url = normalizeArtworkUrl(raw);
        Object previous = view.getTag();
        if (url.equals(previous) && view.getDrawable() != null) return;
        view.setTag(url); view.setImageDrawable(null);
        view.setContentDescription(title + "，封面");
        if (url.isEmpty()) { view.setContentDescription(title + "，暂无封面"); return; }
        Bitmap ready = cache().get(url);
        if (ready != null) { view.setImageBitmap(ready); return; }
        List<WeakReference<ImageView>> subscribers = WAITING.get(url);
        if (subscribers != null) {
            for (WeakReference<ImageView> subscriber : subscribers) if (subscriber.get() == view) return;
            subscribers.add(new WeakReference<>(view)); return;
        }
        subscribers = new ArrayList<>(); subscribers.add(new WeakReference<>(view)); WAITING.put(url, subscribers);
        Context context = view.getContext().getApplicationContext();
        try { WORK.execute(() -> load(context, url)); }
        catch (RejectedExecutionException full) { WAITING.remove(url); }
    }

    private static Bitmap decodeBoundedBytes(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return null;
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        if (options.outWidth < 1 || options.outHeight < 1 || (long) options.outWidth * options.outHeight > 40_000_000L) return null;
        options.inSampleSize = 1;
        while (options.outWidth / options.inSampleSize > 480 || options.outHeight / options.inSampleSize > 640) options.inSampleSize *= 2;
        options.inJustDecodeBounds = false;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
    }

    private static void load(Context context, String url) {
        File temporary = null; Bitmap result = null;
        Thread owner = Thread.currentThread();
        ScheduledFuture<?> timeout = TIMER.schedule(owner::interrupt, 10, TimeUnit.SECONDS);
        try {
            Uri parsed = Uri.parse(url);
            if (url.contains(TvBoxHook.IMAGE_PROXY_PATH + "?") || url.toLowerCase(Locale.ROOT).startsWith("http://")) {
                byte[] bytes = TvBoxHook.fetchImageBytes(url);
                result = decodeBoundedBytes(bytes);
            } else if (SourceImageLoader.handles(parsed)) {
                byte[] bytes = SourceImageLoader.fetchDecodedBytes(parsed);
                result = decodeBoundedBytes(bytes);
            } else {
                String safeHttps = EpisodeResolver.publicHttpsUrl(url);
                if (!safeHttps.isEmpty()) {
                    String primaryFetch = CoverVariants.webp(safeHttps);
                    String[] candidates = { primaryFetch == null ? safeHttps : primaryFetch, CoverVariants.publicWebp(safeHttps) };
                    for (String candidate : candidates) {
                        if (candidate == null || candidate.isEmpty()) continue;
                        try {
                            if (temporary != null) { temporary.delete(); temporary = null; }
                            temporary = File.createTempFile("tv-poster-", ".image", context.getCacheDir());
                            NetworkGuard.download(candidate, temporary, 3 * 1024 * 1024);
                            BitmapFactory.Options options = new BitmapFactory.Options(); options.inJustDecodeBounds = true;
                            BitmapFactory.decodeFile(temporary.getPath(), options);
                            if (options.outWidth >= 1 && options.outHeight >= 1 && (long) options.outWidth * options.outHeight <= 40_000_000L) {
                                options.inSampleSize = 1;
                                while (options.outWidth / options.inSampleSize > 480 || options.outHeight / options.inSampleSize > 640) options.inSampleSize *= 2;
                                options.inJustDecodeBounds = false;
                                result = BitmapFactory.decodeFile(temporary.getPath(), options);
                            }
                            if (result != null) break;
                        } catch (Exception ignored) { }
                    }
                }
                if (result == null) {
                    // Fallback through TvBoxHttp (handles custom ports, Referer, Fake-IP DoH)
                    byte[] bytes = TvBoxHook.fetchImageBytes(url);
                    result = decodeBoundedBytes(bytes);
                }
            }
            if (result != null) cache().put(url, result);
        } catch (Exception ignored) { /* Artwork failure never prevents navigation or playback. */ }
        finally {
            timeout.cancel(false); Thread.interrupted();
            if (temporary != null) temporary.delete();
            final Bitmap bitmap = result;
            main().post(() -> {
                List<WeakReference<ImageView>> subscribers = WAITING.remove(url);
                if (subscribers == null) return;
                for (WeakReference<ImageView> reference : subscribers) {
                    ImageView view = reference.get();
                    if (view != null && url.equals(view.getTag())) {
                        if (bitmap != null) view.setImageBitmap(bitmap);
                        else view.setContentDescription(view.getContentDescription() + "，封面暂未加载");
                    }
                }
            });
        }
    }
}
