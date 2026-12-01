package io.github.jackotom.hongguo.android;

import android.graphics.Bitmap;
import android.util.Base64;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import java.io.ByteArrayOutputStream;
import java.util.EnumMap;
import java.util.Map;

/** Pure ZXing QR code renderer returning PNG data URLs for LAN push and cloud-drive login dialogs. */
final class TvBoxQr {
    private TvBoxQr() {}

    static Bitmap renderBitmap(String text, int sizePx) {
        if (text == null || text.isEmpty()) return null;
        int dim = Math.max(128, Math.min(640, sizePx));
        try {
            Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
            hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
            hints.put(EncodeHintType.MARGIN, 1);
            BitMatrix matrix = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, dim, dim, hints);
            int w = matrix.getWidth();
            int h = matrix.getHeight();
            int[] pixels = new int[w * h];
            for (int y = 0; y < h; y++) {
                int row = y * w;
                for (int x = 0; x < w; x++) {
                    pixels[row + x] = matrix.get(x, y) ? 0xFF111316 : 0xFFFFFFFF;
                }
            }
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            bmp.setPixels(pixels, 0, w, 0, 0, w, h);
            return bmp;
        } catch (Exception ignored) {
            return null;
        }
    }

    static String renderDataUrl(String text, int sizePx) {
        Bitmap bmp = renderBitmap(text, sizePx);
        if (bmp == null) return "";
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
            return "data:image/png;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
        } finally {
            bmp.recycle();
        }
    }
}
