package io.github.yudigaga.taplusbridge.imaging;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.os.BadParcelableException;
import android.os.Process;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;

/** Decode a single supplied image in memory. The stream's owner controls cancellation and close. */
public final class SceneImageInput {
    private static final int MAX_BYTES = 24 * 1024 * 1024;
    static final int MAX_PIXELS = 4_000_000;
    private SceneImageInput() {}

    static boolean readable(Context context, Uri uri) {
        if (uri == null || !"content".equals(uri.getScheme())) return false;
        String authority = uri.getAuthority();
        return authority != null && !authority.isEmpty() && !authority.contains("@")
                && !authority.startsWith(context.getPackageName() + ".")
                && context.checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION)
                == PackageManager.PERMISSION_GRANTED;
    }

    @SuppressWarnings("deprecation")
    static Uri sharedUri(Context context, Intent request) {
        if (!Intent.ACTION_SEND.equals(request.getAction()) || request.getType() == null
                || !request.getType().startsWith("image/") || (request.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) == 0)
            return null;
        try {
            var clip = request.getClipData();
            Uri uri = request.getParcelableExtra(Intent.EXTRA_STREAM);
            if (clip != null) {
                if (clip.getItemCount() != 1) return null;
                Uri supplied = clip.getItemAt(0).getUri();
                if (uri != null && !uri.equals(supplied)) return null;
                uri = supplied;
            }
            return readable(context, uri) ? uri : null;
        } catch (BadParcelableException | ClassCastException malformed) { return null; }
    }

    public static Bitmap read(InputStream stream) throws IOException {
        var bytes = new ByteArrayOutputStream() {
            ByteBuffer view() { return ByteBuffer.wrap(buf, 0, count); }
        };
        byte[] chunk = new byte[32768];
        int count;
        while ((count = stream.read(chunk)) != -1) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
            if (count > MAX_BYTES - bytes.size()) throw new IOException("image_too_large");
            bytes.write(chunk, 0, count);
        }
        if (bytes.size() == 0) throw new IOException("empty_image");
        var source = ImageDecoder.createSource(bytes.view());
        return ImageDecoder.decodeBitmap(source, (decoder, info, ignored) -> {
            int w = info.getSize().getWidth(), h = info.getSize().getHeight();
            double scale = Math.min(3072.0 / Math.max(w, h), Math.sqrt(MAX_PIXELS / ((double) w * h)));
            if (scale < 1) decoder.setTargetSize(Math.max(1, (int) (w * scale)), Math.max(1, (int) (h * scale)));
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
        });
    }
}
