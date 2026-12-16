package io.github.jackotom.hongguo.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.*;
import org.json.JSONObject;

/** Shared TV typography, poster cards and independent focus/selection states. */
final class TvUi {
    // Native TV keeps a dedicated dark palette for viewing at a distance.
    static final int BACKGROUND = 0xff151413, BAR = 0xff1c1a19, SURFACE = 0xff24211f,
        BORDER = 0xff423b37, TEXT = 0xfff7f2ed, MUTED = 0xffc2b7af, ACCENT = 0xffe5484d;
    private static final int FOCUSED = 0xff3b3430, SELECTED = 0xff4c2827, POSTER = 0xff302a27;
    private TvUi() { }
    static int dp(Context context, int value) { return Math.round(value * context.getResources().getDisplayMetrics().density); }
    static void prepareWindow(Activity activity) {
        activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        if (Build.VERSION.SDK_INT >= 21) {
            activity.getWindow().setStatusBarColor(BACKGROUND);
            activity.getWindow().setNavigationBarColor(BACKGROUND);
        }
        int flags = View.SYSTEM_UI_FLAG_FULLSCREEN
            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
        if (Build.VERSION.SDK_INT >= 19) flags |= View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
        activity.getWindow().getDecorView().setSystemUiVisibility(flags);
    }
    static int edgeInset(Context context) {
        int width = context.getResources().getConfiguration().screenWidthDp;
        return Math.max(20, Math.min(40, width / 24));
    }
    private static GradientDrawable shape(Context context, int radius, int color, int stroke, int border) {
        GradientDrawable shape = new GradientDrawable(); shape.setColor(color);
        shape.setCornerRadius(dp(context, radius));
        if (stroke != 0) shape.setStroke(dp(context, stroke), border);
        return shape;
    }
    /** Rounded rectangle for chips; package-visible for the native detail page. */
    static GradientDrawable chipShape(Context context, int radiusDp, int color) { return shape(context, radiusDp, color, 0, 0); }
    static GradientDrawable panelShape(Context context) { return shape(context, 8, SURFACE, 1, BORDER); }
    static StateListDrawable focusSurface(int radiusDp, Context context) {
        return controlSurface(radiusDp, context, SURFACE, BORDER);
    }
    private static StateListDrawable controlSurface(int radiusDp, Context context, int fill, int border) {
        StateListDrawable result = new StateListDrawable();
        result.addState(new int[]{-android.R.attr.state_enabled}, shape(context, radiusDp, BAR, 0, 0));
        result.addState(new int[]{android.R.attr.state_focused, android.R.attr.state_selected},
            shape(context, radiusDp, SELECTED, 3, TEXT));
        result.addState(new int[]{android.R.attr.state_focused}, shape(context, radiusDp, FOCUSED, 3, TEXT));
        result.addState(new int[]{android.R.attr.state_pressed}, shape(context, radiusDp, SELECTED, 2, ACCENT));
        result.addState(new int[]{android.R.attr.state_selected}, shape(context, radiusDp, SELECTED, 2, ACCENT));
        result.addState(new int[0], shape(context, radiusDp, fill, border == 0 ? 0 : 1, border));
        return result;
    }
    /** Only the outline is overlaid: a solid selector would obscure poster artwork. */
    static StateListDrawable selector(Context context) {
        StateListDrawable selector = new StateListDrawable();
        selector.addState(new int[]{android.R.attr.state_focused}, shape(context, 8, Color.TRANSPARENT, 3, TEXT));
        selector.addState(new int[]{android.R.attr.state_pressed}, shape(context, 8, Color.TRANSPARENT, 2, ACCENT));
        selector.addState(new int[0], shape(context, 8, Color.TRANSPARENT, 0, 0));
        return selector;
    }
    static int posterColumns(Context context) {
        android.content.res.Configuration c = context.getResources().getConfiguration();
        int targetWidth = c.screenHeightDp <= 400 ? 96 : 140;
        return Math.max(3, Math.min(6, (c.screenWidthDp - 2 * edgeInset(context) + 12) / (targetWidth + 12)));
    }
    static void configureGrid(GridView grid) {
        grid.setSelector(selector(grid.getContext()));
        grid.setDrawSelectorOnTop(true);
        grid.setClipToPadding(false);
        grid.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        grid.setVerticalScrollBarEnabled(false);
        if (Build.VERSION.SDK_INT >= 26) grid.setDefaultFocusHighlightEnabled(false);
    }
    static TextView text(Context context, String value, float size, int color) {
        TextView view = new TextView(context);
        view.setText(value); view.setTextColor(color); view.setTextSize(size);
        if (Build.VERSION.SDK_INT >= 21) view.setFontFeatureSettings("kern");
        return view;
    }
    static TextView heading(Context context, String label, float size) {
        TextView view = text(context, label, size, TEXT);
        view.setTypeface(null, Typeface.BOLD);
        if (Build.VERSION.SDK_INT >= 28) view.setAccessibilityHeading(true);
        return view;
    }
    static Button button(Context context, String label) {
        Button view = new Button(context);
        view.setText(label); view.setAllCaps(false); view.setTextSize(15); view.setTextColor(TEXT);
        view.setFocusable(true); view.setFocusableInTouchMode(false);
        view.setMinWidth(0); view.setMinimumWidth(0); view.setMinHeight(dp(context, 42)); view.setMinimumHeight(dp(context, 42));
        if (Build.VERSION.SDK_INT >= 21) {
            view.setBackgroundTintList(null);
            view.setStateListAnimator(null);
        }
        if (Build.VERSION.SDK_INT >= 26) view.setDefaultFocusHighlightEnabled(false);
        view.setBackground(focusSurface(8, context));
        view.setPadding(dp(context, 14), dp(context, 6), dp(context, 14), dp(context, 6));
        return view;
    }
    static Button navigationButton(Context context, String label) {
        Button view = button(context, label);
        view.setBackground(controlSurface(8, context, Color.TRANSPARENT, 0));
        return view;
    }
    static LinearLayout row(Context context) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }
    static ImageView poster(Context context, JSONObject item) {
        ImageView image = new ImageView(context); image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setBackground(chipShape(context, 8, POSTER));
        if (Build.VERSION.SDK_INT >= 21) image.setClipToOutline(true);
        TvPosterLoader.bind(image, item.optString("coverUrl", ""), item.optString("title", "短剧"));
        return image;
    }
    static View seriesCard(Context context, JSONObject item, View convert) {
        SeriesCard card = convert instanceof SeriesCard ? (SeriesCard) convert : new SeriesCard(context);
        card.title.setText(item.optString("title", "短剧"));
        int rank = item.optInt("rank", 0);
        if (rank > 0) {
            card.rankBadge.setText("#" + rank);
            int badgeBg = rank == 1 ? 0xffd49b27 : rank == 2 ? 0xff7f8a99 : rank == 3 ? 0xffb86d3b : 0xcc1c1a19;
            card.rankBadge.setBackground(chipShape(context, 6, badgeBg));
            card.rankBadge.setVisibility(View.VISIBLE);
        } else {
            card.rankBadge.setVisibility(View.GONE);
        }
        String trendBadge = item.optString("trendBadge", "").trim();
        if (trendBadge.isEmpty()) trendBadge = item.optString("radarMetric", "").trim();
        if (!trendBadge.isEmpty()) {
            card.trendBadge.setText(trendBadge);
            String tone = item.optString("trendTone", item.optString("radarTone", "up"));
            int bg = "new".equals(tone) ? 0xffe5484d : "down".equals(tone) ? 0xff5a6270 : "score".equals(tone) ? 0xff2f7d4a : 0xffc76d1d;
            card.trendBadge.setBackground(chipShape(context, 6, bg));
            card.trendBadge.setVisibility(View.VISIBLE);
        } else {
            card.trendBadge.setVisibility(View.GONE);
        }
        String history = item.optString("historyLabel", "");
        String heat = item.optString("heat", "");
        String label = item.optString("episodeLabel", ""); int count = item.optInt("episodeCount", 0);
        String metaText = !history.isEmpty() ? history
            : !heat.isEmpty() ? (count > 0 ? heat + " · 全" + count + "集" : heat)
            : !label.isEmpty() ? label
            : count > 0 ? "全 " + count + " 集" : "查看详情";
        card.meta.setText(metaText);
        TvPosterLoader.bind(card.cover, item.optString("coverUrl", ""), item.optString("title", "短剧"));
        card.setContentDescription((rank > 0 ? "第 " + rank + " 名，" : "") + card.title.getText() + "，" + card.meta.getText());
        return card;
    }
    private static final class SeriesCard extends LinearLayout {
        final FrameLayout coverBox; final ImageView cover; final TextView rankBadge, trendBadge, title, meta;
        SeriesCard(Context context) {
            super(context); setOrientation(VERTICAL); setPadding(dp(context, 4), dp(context, 4), dp(context, 4), dp(context, 8));
            setBackground(chipShape(context, 8, SURFACE)); setFocusable(false); setClickable(false);
            coverBox = new FrameLayout(context);
            cover = new ImageView(context); cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            cover.setBackground(chipShape(context, 6, POSTER));
            if (Build.VERSION.SDK_INT >= 21) cover.setClipToOutline(true);
            coverBox.addView(cover, new FrameLayout.LayoutParams(-1, -1));
            rankBadge = text(context, "", 12, 0xffffffff);
            rankBadge.setTypeface(null, Typeface.BOLD);
            rankBadge.setPadding(dp(context, 7), dp(context, 2), dp(context, 7), dp(context, 2));
            rankBadge.setVisibility(View.GONE);
            FrameLayout.LayoutParams badgeLp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
            badgeLp.leftMargin = dp(context, 6); badgeLp.topMargin = dp(context, 6);
            coverBox.addView(rankBadge, badgeLp);
            trendBadge = text(context, "", 11, 0xffffffff);
            trendBadge.setTypeface(null, Typeface.BOLD);
            trendBadge.setSingleLine();
            trendBadge.setEllipsize(TextUtils.TruncateAt.END);
            trendBadge.setMaxWidth(dp(context, 92));
            trendBadge.setPadding(dp(context, 6), dp(context, 2), dp(context, 6), dp(context, 2));
            trendBadge.setVisibility(View.GONE);
            FrameLayout.LayoutParams trendLp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.END);
            trendLp.rightMargin = dp(context, 6); trendLp.topMargin = dp(context, 6);
            coverBox.addView(trendBadge, trendLp);
            addView(coverBox, new LinearLayout.LayoutParams(-1, dp(context, 160)));
            title = text(context, "", 16, TEXT); title.setTypeface(null, Typeface.BOLD);
            title.setMaxLines(2); title.setMinLines(2); title.setEllipsize(TextUtils.TruncateAt.END);
            title.setPadding(dp(context, 8), dp(context, 8), dp(context, 8), 0);
            addView(title, new LinearLayout.LayoutParams(-1, -2));
            meta = text(context, "", 13, MUTED); meta.setSingleLine(); meta.setEllipsize(TextUtils.TruncateAt.END);
            meta.setPadding(dp(context, 8), dp(context, 2), dp(context, 8), 0);
            addView(meta, new LinearLayout.LayoutParams(-1, -2));
        }
        @Override protected void onMeasure(int width, int height) {
            int w = MeasureSpec.getSize(width) - getPaddingLeft() - getPaddingRight();
            ViewGroup.LayoutParams params = coverBox.getLayoutParams(); int imageHeight = Math.max(1, w * 4 / 3);
            if (params.height != imageHeight) { params.height = imageHeight; coverBox.setLayoutParams(params); }
            super.onMeasure(width, height);
        }
    }
    /** Top-aligned dark native TV input dialog reliable with Android TV IMEs and D-pad remotes. */
    static void promptInput(Activity activity, String title, String hint, String initial,
                            String positiveLabel, int inputType, java.util.function.Consumer<String> onConfirm) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(activity, 20), dp(activity, 12), dp(activity, 20), dp(activity, 8));
        EditText edit = new EditText(activity);
        edit.setText(initial == null ? "" : initial);
        edit.setHint(hint == null ? "" : hint);
        edit.setTextColor(TEXT);
        edit.setHintTextColor(MUTED);
        edit.setTextSize(16);
        edit.setInputType(inputType);
        edit.setSingleLine((inputType & android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE) == 0);
        if ((inputType & android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0) {
            edit.setMinLines(3);
            edit.setMaxLines(6);
            edit.setGravity(Gravity.TOP | Gravity.START);
        }
        edit.setBackground(panelShape(activity));
        edit.setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10));
        edit.setSelection(edit.getText().length());
        box.addView(edit, new LinearLayout.LayoutParams(-1, -2));
        AlertDialog dialog = new AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(box)
            .setPositiveButton(positiveLabel == null ? "确定" : positiveLabel, (d, w) -> {
                if (onConfirm != null) onConfirm.accept(edit.getText().toString().trim());
            })
            .setNeutralButton("清空", null)
            .setNegativeButton("取消", null)
            .create();
        dialog.setOnShowListener(d -> {
            Button clear = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
            if (clear != null) clear.setOnClickListener(v -> { edit.setText(""); edit.requestFocus(); });
            edit.requestFocus();
            android.view.Window w = dialog.getWindow();
            if (w != null) {
                w.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
                WindowManager.LayoutParams lp = w.getAttributes();
                lp.y = dp(activity, 24);
                w.setAttributes(lp);
                w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
            }
        });
        dialog.show();
    }
    static void error(Activity activity, String message, Runnable retry) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        AlertDialog.Builder builder = new AlertDialog.Builder(activity)
            .setTitle("提示").setMessage(message == null || message.trim().isEmpty() ? "操作未成功，请重试" : message)
            .setNegativeButton("关闭", null);
        if (retry != null) builder.setPositiveButton("重试", (dialog, which) -> retry.run());
        builder.show();
    }
    static String message(Throwable error) {
        if (error == null) return "操作未成功，请重试";
        String text = error.getMessage();
        if (error instanceof LinkageError) {
            String detail = (text == null || text.trim().isEmpty()) ? "" : (": " + (text.trim().length() > 96 ? text.trim().substring(0, 96) + "…" : text.trim()));
            return "当前站源或插件使用了高版本系统接口，与当前 Android 版本不兼容（" + error.getClass().getSimpleName() + detail + "），请切换免 Jar 直连站或在设置中自定义接口";
        }
        if (text != null && !text.trim().isEmpty()) return text.trim();
        return "操作未成功（" + error.getClass().getSimpleName() + "），请重试";
    }
}
