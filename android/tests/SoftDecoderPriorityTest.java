package io.github.jackotom.hongguo.android;

/** Verifies SoftDecoder.resolveLayerClass() priority when both Media3VodLayer and VlcSoftLayer
 *  are present on the classpath (tvNative flavor): "auto" must prefer Media3VodLayer instead of
 *  jumping straight into libVLC CPU software decode; only "sw" explicitly selects VlcSoftLayer. */
public final class SoftDecoderPriorityTest {
    private static int checks;
    private static void check(boolean v, String msg) { checks++; if (!v) throw new AssertionError(msg); }

    public static void main(String[] args) {
        check(SoftDecoder.hasMedia3(), "Media3VodLayer stub present");
        check(SoftDecoder.hasVlc(), "VlcSoftLayer stub present");

        Class<?> autoCls = SoftDecoder.resolveLayerClass("auto");
        check(autoCls != null && autoCls.getSimpleName().equals("Media3VodLayer"),
            "auto mode on tvNative MUST prefer Media3VodLayer over VlcSoftLayer; got " + autoCls);

        Class<?> m3Cls = SoftDecoder.resolveLayerClass("media3");
        check(m3Cls != null && m3Cls.getSimpleName().equals("Media3VodLayer"), "media3 resolves Media3VodLayer");

        Class<?> m3glCls = SoftDecoder.resolveLayerClass("media3_gl");
        check(m3glCls != null && m3glCls.getSimpleName().equals("Media3VodLayer"), "media3_gl resolves Media3VodLayer");

        Class<?> swCls = SoftDecoder.resolveLayerClass("sw");
        check(swCls != null && swCls.getSimpleName().equals("VlcSoftLayer"),
            "explicit sw mode resolves VlcSoftLayer; got " + swCls);

        check("Media3 兼容解码".equals(SoftDecoder.label("auto")), "auto label reflects Media3");
        check("Media3 防花屏解码".equals(SoftDecoder.label("media3_gl")), "media3_gl label");
        check("内置软解 (libVLC)".equals(SoftDecoder.label("sw")), "sw label reflects libVLC");

        Object m3 = new Media3VodLayer();
        Object vlc = new VlcSoftLayer();
        check(SoftDecoder.isMedia3Layer(m3) && !SoftDecoder.isVlcLayer(m3), "isMedia3Layer matches Media3VodLayer");
        check(SoftDecoder.isVlcLayer(vlc) && !SoftDecoder.isMedia3Layer(vlc), "isVlcLayer matches VlcSoftLayer");
        check(SoftDecoder.videoShortEdge(m3) == 720, "videoShortEdge reflects layer decoded short edge");
        check(SoftDecoder.videoShortEdge(vlc) == 0, "videoShortEdge returns 0 when layer lacks method");

        System.out.println("PASS SoftDecoderPriorityTest checks=" + checks);
    }
}
