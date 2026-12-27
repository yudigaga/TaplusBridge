package io.github.yudigaga.taplusbridge.drag;

import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/** Uses the existing expiring image grants for explicit copy and share actions. */
public final class SceneCropShare {
    private SceneCropShare() {}

    public static Uri expose(Context context, Bitmap image) throws IOException {
        File directory = new File(context.getCacheDir(), "drag");
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("image_storage_unavailable");
        DragPayload.deleteExpired(directory);
        File file = File.createTempFile("image-", ".png", directory);
        boolean handedOff = false;
        try {
            try (var output = new FileOutputStream(file)) {
                if (!image.compress(Bitmap.CompressFormat.PNG, 100, output)) throw new IOException("image_encode_failed");
            }
            if (file.length() > DragPayload.MAX_BYTES) throw new IOException("crop_too_large");
            var payload = new DragPayload("", context.getPackageName(), file, "image/png",
                    image.getWidth(), image.getHeight(), "");
            Uri uri = DragShareProvider.expose(context, payload);
            handedOff = true;
            return uri;
        } finally {
            if (!handedOff) file.delete();
        }
    }
}
