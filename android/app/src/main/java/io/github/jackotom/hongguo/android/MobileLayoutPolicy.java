package io.github.jackotom.hongguo.android;

/** Phone geometry only. Values are dp; media, preferences and TV navigation stay untouched. */
final class MobileLayoutPolicy {
    private MobileLayoutPolicy() { }

    static int webBottomInset(boolean television, int systemBottom, int imeBottom) {
        // IME insets already include the navigation area. Adding the two creates a second gap.
        return Math.max(0, television ? systemBottom : Math.max(systemBottom, imeBottom));
    }

    static final class Layout {
        final boolean compact;
        final int columns, optionColumns, buttonHeight, optionHeight, backWidth, padding, gap, titleSize, statusSize, actionTextSize, optionTextSize;
        Layout(boolean compact, int columns, int optionColumns, int buttonHeight, int optionHeight, int backWidth) {
            this.compact = compact; this.columns = columns; this.optionColumns = optionColumns;
            this.buttonHeight = buttonHeight; this.optionHeight = optionHeight; this.backWidth = backWidth;
            padding = compact ? 4 : 6; gap = 4;
            titleSize = compact ? 13 : 14; statusSize = compact ? 10 : 11;
            actionTextSize = compact ? 11 : 12; optionTextSize = compact ? 10 : 11;
        }

        int controlsHeight(int availableHeight, int measuredContentHeight, int topHeight) {
            // The controls scroll internally at large font sizes instead of covering the Back bar.
            int belowHeading = Math.max(48, availableHeight - Math.max(0, topHeight) - 48);
            int share = Math.max(48, (int) Math.floor(availableHeight * (compact ? .52 : .42)));
            return Math.max(48, Math.min(Math.max(48, measuredContentHeight), Math.min(belowHeading, share)));
        }
    }

    static Layout phone(int width, int height, float fontScale) {
        width = Math.max(1, width); height = Math.max(1, height);
        float scale = Float.isFinite(fontScale) && fontScale > 0 ? fontScale : 1f;
        boolean compact = height < 420 && width > height;
        int minButtonWidth = Math.max(54, (int) Math.ceil(46 * scale + 8));
        int fit = Math.max(1, width / minButtonWidth);
        int columns = fit >= 6 ? 6 : compact ? Math.min(5, fit) : Math.min(3, fit);
        int optionColumns = width >= Math.ceil(280 * scale) ? 3 : width >= Math.ceil(200 * scale) ? 2 : 1;
        int buttonHeight = Math.max(compact ? 32 : 34, (int) Math.ceil(26 * scale + 8));
        int optionHeight = Math.max(compact ? 26 : 28, (int) Math.ceil(22 * scale + 6));
        int backWidth = Math.min(Math.max(48, width / 3), Math.max(58, (int) Math.ceil(34 * scale + 24)));
        return new Layout(compact, columns, optionColumns, buttonHeight, optionHeight, backWidth);
    }
}
