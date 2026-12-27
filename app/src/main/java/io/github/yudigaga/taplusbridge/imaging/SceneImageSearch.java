package io.github.yudigaga.taplusbridge.imaging;

import android.content.Context;
import android.graphics.Bitmap;
import io.github.yudigaga.taplusbridge.lens.LensUploadClient;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.CookieManager;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** Session cookies are confined to the single user-confirmed search. */
final class SceneImageSearch implements LensUploadClient.CookieBridge {
    private final CookieManager cookies = new CookieManager();
    private final LensUploadClient client = new LensUploadClient(this);

    String search(Context context, Bitmap crop, BooleanSupplier stopped) throws IOException {
        File image = File.createTempFile("crop-", ".png", context.getCacheDir());
        try {
            try (var output = new FileOutputStream(image)) {
                if (!crop.compress(Bitmap.CompressFormat.PNG, 100, output)) throw new IOException("image_encode_failed");
            }
            var result = client.upload(image, "image/png", crop.getWidth(), crop.getHeight(), Locale.getDefault(), stopped);
            if (result.url != null && ("navigation_ready".equals(result.status) || "page_ready".equals(result.status)
                    || "needs_interaction".equals(result.status))) return result.url;
            throw new IOException("image_search_failed");
        } finally { image.delete(); }
    }

    void cancel() { client.cancel(); }
    @Override public String get(String url) throws IOException {
        return String.join("; ", cookies.get(URI.create(url), Map.of()).getOrDefault("Cookie", List.of()));
    }
    @Override public void set(String url, String value) throws IOException {
        cookies.put(URI.create(url), Map.of("Set-Cookie", List.of(value)));
    }
    @Override public void flush() {}
}
