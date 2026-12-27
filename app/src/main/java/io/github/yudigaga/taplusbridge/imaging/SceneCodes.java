package io.github.yudigaga.taplusbridge.imaging;

import android.graphics.Bitmap;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.NotFoundException;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.ResultPoint;
import com.google.zxing.client.result.ResultParser;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.multi.GenericMultipleBarcodeReader;
import com.google.zxing.multi.MultipleBarcodeReader;
import com.google.zxing.multi.qrcode.QRCodeMultiReader;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;

/** Worker-thread decoding only. Coordinates are normalized to the supplied image. */
public final class SceneCodes {
    public record Hit(String text, String label, String format, float x, float y) {}
    private static final Map<DecodeHintType, ?> LINES = Map.of(DecodeHintType.TRY_HARDER, true, DecodeHintType.POSSIBLE_FORMATS,
            EnumSet.of(BarcodeFormat.EAN_13, BarcodeFormat.EAN_8, BarcodeFormat.UPC_A, BarcodeFormat.UPC_E,
                    BarcodeFormat.CODE_128, BarcodeFormat.CODE_39, BarcodeFormat.CODE_93, BarcodeFormat.ITF,
                    BarcodeFormat.CODABAR));
    private SceneCodes() {}

    public static List<Hit> scan(Bitmap bitmap, float x, float y) {
        if (bitmap == null || bitmap.isRecycled()) return List.of();
        int w = bitmap.getWidth(), h = bitmap.getHeight();
        float scale = Math.min(1f, 2048f / Math.max(w, h));
        Bitmap input = scale < 1
                ? Bitmap.createScaledBitmap(bitmap, Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)), true)
                : bitmap;
        if (input.getConfig() == Bitmap.Config.HARDWARE) input = input.copy(Bitmap.Config.ARGB_8888, false);
        w = input.getWidth(); h = input.getHeight();
        int[] pixels = new int[w * h];
        input.getPixels(pixels, 0, w, 0, 0, w, h);
        if (input != bitmap) input.recycle();
        return scan(pixels, w, h, x, y);
    }

    static List<Hit> scan(int[] pixels, int width, int height, float x, float y) {
        if (width < 8 || height < 8) return List.of();
        var image = new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(width, height, pixels)));
        List<Hit> hits = new ArrayList<>();
        read(image, new QRCodeMultiReader(), Map.of(DecodeHintType.TRY_HARDER, true), hits);
        read(image, new GenericMultipleBarcodeReader(new MultiFormatReader()), LINES, hits);
        Comparator<Hit> order = Comparator.comparingDouble(Hit::y).thenComparingDouble(Hit::x);
        if (x >= 0 && x <= 1 && y >= 0 && y <= 1)
            order = Comparator.comparingDouble((Hit hit) -> Math.hypot((hit.x - x) * width, (hit.y - y) * height))
                    .thenComparing(order);
        hits.sort(order);
        return List.copyOf(hits);
    }

    private static void read(BinaryBitmap image, MultipleBarcodeReader reader, Map<DecodeHintType, ?> hints,
                             List<Hit> hits) {
        Result[] results;
        try { results = reader.decodeMultiple(image, hints); }
        catch (NotFoundException absent) { return; }
        for (Result result : results) {
            if (result.getText() == null || result.getText().isBlank()) continue;
            float left = image.getWidth(), top = image.getHeight(), right = 0, bottom = 0;
            for (ResultPoint point : result.getResultPoints()) {
                if (point == null) continue;
                left = Math.min(left, point.getX()); right = Math.max(right, point.getX());
                top = Math.min(top, point.getY()); bottom = Math.max(bottom, point.getY());
            }
            hits.add(new Hit(result.getText(), label(result), result.getBarcodeFormat().name(),
                    (left + right) / (2 * image.getWidth()), (top + bottom) / (2 * image.getHeight())));
        }
    }

    private static String label(Result result) {
        return switch (ResultParser.parseResult(result).getType()) {
            case ADDRESSBOOK -> "联系人";
            case WIFI -> "Wi-Fi";
            case TEL -> "电话";
            case EMAIL_ADDRESS -> "邮箱";
            case SMS -> "短信";
            case GEO -> "位置";
            case CALENDAR -> "日程";
            case PRODUCT -> "商品";
            case ISBN -> "图书";
            case VIN -> "车辆识别码";
            case URI -> result.getText().regionMatches(true, 0, "https://", 0, 8)
                    || result.getText().regionMatches(true, 0, "http://", 0, 7) ? "网址" : "链接";
            case TEXT -> "文本";
        };
    }
}
