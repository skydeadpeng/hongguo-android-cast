package io.github.jackotom.hongguo.android;

/** Pure URL-template checks for the webp cover twin; no network, no android.graphics. */
public final class CoverVariantTest {
    static int checks;
    static void check(boolean value, String message) { checks++; if (!value) throw new AssertionError(message); }
    public static void main(String[] unused) {
        // byteimg template: trailing ".image" selects the HEIC original; ".webp" is its twin
        check("https://p3-novel.byteimg.com/novel-pic/abc~tplv-shrink:640:0.webp"
                .equals(CoverVariants.webp("https://p3-novel.byteimg.com/novel-pic/abc~tplv-shrink:640:0.image")),
            "tplv .image becomes .webp");
        check("https://p3.fqnovelpic.com/x/y.webp".equals(CoverVariants.webp("https://p3.fqnovelpic.com/x/y.heic")),
            "plain .heic becomes .webp");
        check("https://p3.byteimg.com/a.webp".equals(CoverVariants.webp("https://p3.byteimg.com/a.HEIC")),
            "uppercase .HEIC still matched case-insensitively");
        // already-decodable formats and non-covers must stay untouched
        check(CoverVariants.webp("https://p3.byteimg.com/a.webp") == null, ".webp needs no twin");
        check(CoverVariants.webp("https://p3.byteimg.com/a.jpg") == null, ".jpg needs no twin");
        check(CoverVariants.webp("https://p3.byteimg.com/a.jpeg") == null, ".jpeg needs no twin");
        check(CoverVariants.webp("https://p3.byteimg.com/a.png") == null, ".png needs no twin");
        check(CoverVariants.webp("data:image/jpeg;base64,AAAA") == null, "data URLs stay");
        check(CoverVariants.webp("https://p3.byteimg.com/a.image?sign=1") == null, "query URLs are not rewritten");
        check(CoverVariants.webp(null) == null, "null stays null");
        check(CoverVariants.webp("") == null, "empty stays null");
        // signed video_detail/v1 HEIC cover -> unsigned public WebP twin on p3-novel.byteimg.com
        check("https://p3-novel.byteimg.com/novel-pic/0104dcebb96f21b4ad5ab3596d70c9c1~tplv-shrink:640:0.webp"
                .equals(CoverVariants.publicWebp("https://p3-reading-sign.fqnovelpic.com/novel-pic/0104dcebb96f21b4ad5ab3596d70c9c1~tplv-81nmtwyey9-superreso-aifit:400:0.heic?lk3s=253f70db&x-expires=1")),
            "signed fqnovelpic .heic maps to public WebP twin");
        check("https://p3-novel.byteimg.com/novel-pic/abc_123-XYZ~tplv-shrink:640:0.webp"
                .equals(CoverVariants.publicWebp("https://p6-novel.byteimg.com/novel-pic/abc_123-XYZ~tplv-noop.IMAGE?sign=1")),
            "signed byteimg .IMAGE maps to public WebP twin");
        check(CoverVariants.publicWebp("https://p3-novel.byteimg.com/novel-pic/abc_123-XYZ~tplv-shrink:640:0.webp") == null,
            "already-webp public twin returns null");
        check(CoverVariants.publicWebp("http://p3-reading-sign.fqnovelpic.com/novel-pic/0104dcebb96f21b4ad5ab3596d70c9c1~tplv.heic") == null,
            "non-https rejected");
        check(CoverVariants.publicWebp("https://evil.example.com/novel-pic/0104dcebb96f21b4ad5ab3596d70c9c1~tplv.heic") == null,
            "foreign host rejected");
        check(checks >= 10, "expected at least ten checks, ran " + checks);
        System.out.println("CoverVariantTest ok: " + checks + " checks");
    }
}
