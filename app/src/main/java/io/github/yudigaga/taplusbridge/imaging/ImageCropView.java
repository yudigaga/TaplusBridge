package io.github.yudigaga.taplusbridge.imaging;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import java.util.function.Consumer;

// Created exclusively by AndroidView with the current image and its selection callback.
@android.annotation.SuppressLint("ViewConstructor")
final class ImageCropView extends View {
    private final Bitmap image;
    private final Consumer<ImageSelection> changed;
    private final ScaleGestureDetector pinch;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF frame = new RectF();
    private final float density;
    private ImageSelection selection, anchor;
    private int downX, downY;
    private boolean corner, west, north, moving, scaling;
    private float ratio;

    ImageCropView(Context context, Bitmap bitmap, ImageSelection initial, Consumer<ImageSelection> changed) {
        super(context);
        this.image = bitmap;
        this.changed = changed;
        this.selection = initial;
        density = getResources().getDisplayMetrics().density;
        setContentDescription("拖动框内移动选区，拖动四角或双指缩放，拖动框外重新框选");
        pinch = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector detector) {
                update(selection.scale(detector.getScaleFactor(), image.getWidth(), image.getHeight()));
                return true;
            }
        });
    }

    void select(ImageSelection next) {
        if (!selection.equals(next)) { selection = next; invalidate(); }
    }

    private void update(ImageSelection next) {
        if (!selection.equals(next)) { select(next); changed.accept(next); }
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        ratio = Math.min(width / (float) image.getWidth(), height / (float) image.getHeight());
        float x = (width - image.getWidth() * ratio) * .5f;
        float y = (height - image.getHeight() * ratio) * .5f;
        frame.set(x, y, width - x, height - y);
    }

    @Override protected void onDraw(Canvas canvas) {
        canvas.drawColor(0xff171a20);
        paint.setAlpha(255);
        canvas.drawBitmap(image, null, frame, paint);
        float left = frame.left + ratio * selection.left(), top = frame.top + ratio * selection.top();
        float right = frame.left + ratio * selection.right(), bottom = frame.top + ratio * selection.bottom();
        canvas.save();
        canvas.clipOutRect(left, top, right, bottom);
        canvas.drawColor(0x99000000);
        canvas.restore();
        paint.setColor(0xffb1d6ff);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(density * 2);
        canvas.drawRect(left, top, right, bottom, paint);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xffffffff);
        float radius = density * 5;
        canvas.drawCircle(left, top, radius, paint);
        canvas.drawCircle(left, bottom, radius, paint);
        canvas.drawCircle(right, top, radius, paint);
        canvas.drawCircle(right, bottom, radius, paint);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (ratio <= 0 || !isEnabled()) return false;
        int width = image.getWidth(), height = image.getHeight();
        int x = Math.max(0, Math.min(width, Math.round((event.getX() - frame.left) / ratio)));
        int y = Math.max(0, Math.min(height, Math.round((event.getY() - frame.top) / ratio)));
        pinch.onTouchEvent(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                getParent().requestDisallowInterceptTouchEvent(true);
                anchor = selection;
                scaling = false;
                downX = x; downY = y;
                west = x < (anchor.left() + anchor.right()) / 2;
                north = y < (anchor.top() + anchor.bottom()) / 2;
                float slop = 24 * density / ratio;
                corner = Math.abs(x - (west ? anchor.left() : anchor.right())) < slop
                        && Math.abs(y - (north ? anchor.top() : anchor.bottom())) < slop;
                moving = !anchor.equals(ImageSelection.full(width, height)) && x >= anchor.left() && x <= anchor.right()
                        && y >= anchor.top() && y <= anchor.bottom();
            }
            case MotionEvent.ACTION_POINTER_DOWN -> scaling = true;
            case MotionEvent.ACTION_MOVE -> {
                if (scaling) return true;
                if (corner) update(anchor.resize(west, north, x, y, width, height));
                else if (moving) update(anchor.move(x - downX, y - downY, width, height));
                else if (Math.abs(x - downX) * ratio > 4 * density && Math.abs(y - downY) * ratio > 4 * density)
                    update(new ImageSelection(Math.min(x, downX), Math.min(y, downY), Math.max(x, downX), Math.max(y, downY)));
            }
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                getParent().requestDisallowInterceptTouchEvent(false);
                if (event.getActionMasked() == MotionEvent.ACTION_UP) performClick();
            }
        }
        return true;
    }

    @Override public boolean performClick() { super.performClick(); return true; }
}
