package io.github.yudigaga.taplusbridge.imaging;

/** Pixel bounds, with exclusive right and bottom edges as used by Bitmap.createBitmap. */
record ImageSelection(int left, int top, int right, int bottom) {
    static ImageSelection full(int width, int height) { return new ImageSelection(0, 0, width, height); }
    static ImageSelection initial(int width, int height, float x, float y) {
        if (!(x >= 0 && x <= 1 && y >= 0 && y <= 1)) return full(width, height);
        int w = Math.max(1, Math.round(width * .80f));
        int h = Math.max(1, Math.round(Math.min(height * .65f, width * .58f)));
        return full(w, h).move(Math.round(width * x) - w / 2, Math.round(height * y) - h / 2, width, height);
    }
    int width() { return right - left; }
    int height() { return bottom - top; }

    ImageSelection move(int dx, int dy, int width, int height) {
        int x = clamp(left + dx, 0, width - width());
        int y = clamp(top + dy, 0, height - height());
        return new ImageSelection(x, y, x + width(), y + height());
    }

    ImageSelection resize(boolean west, boolean north, int x, int y, int width, int height) {
        return new ImageSelection(west ? clamp(x, 0, right - 1) : left, north ? clamp(y, 0, bottom - 1) : top,
                west ? right : clamp(x, left + 1, width), north ? bottom : clamp(y, top + 1, height));
    }

    ImageSelection scale(float factor, int width, int height) {
        int w = clamp(Math.round(width() * factor), 1, width);
        int h = clamp(Math.round(height() * factor), 1, height);
        int x = clamp((left + right - w) / 2, 0, width - w);
        int y = clamp((top + bottom - h) / 2, 0, height - h);
        return new ImageSelection(x, y, x + w, y + h);
    }

    float localX(float x, int width) { return local((x * width - left) / width()); }
    float localY(float y, int height) { return local((y * height - top) / height()); }
    private static float local(float position) { return position >= 0 && position <= 1 ? position : Float.NaN; }
    private static int clamp(int value, int min, int max) { return Math.max(min, Math.min(max, value)); }
}
