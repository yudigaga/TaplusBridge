package io.github.yudigaga.taplusbridge.imaging;

import android.app.Application;
import android.content.Context;
import android.graphics.Bitmap;
import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.common.MlKit;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions;
import io.github.yudigaga.taplusbridge.bridge.BridgeContract;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public final class SceneOcr {
    private static boolean initialized;
    private SceneOcr() {}

    private static synchronized void initialize(Context context) {
        if (!BridgeContract.APP_PACKAGE.equals(Application.getProcessName())
                || !BridgeContract.APP_PACKAGE.equals(context.getPackageName()))
            throw new IllegalStateException("module_only_ocr");
        if (!initialized) {
            MlKit.initialize(context.getApplicationContext());
            initialized = true;
        }
    }

    /** Blocking, module-process worker only. The caller supplies just the selected region. */
    public static String read(Context context, Bitmap bitmap)
            throws ExecutionException, InterruptedException, TimeoutException {
        initialize(context);
        var recognizer = TextRecognition.getClient(new ChineseTextRecognizerOptions.Builder().build());
        try {
            var task = recognizer.process(InputImage.fromBitmap(bitmap, 0));
            return Tasks.await(task, 30, TimeUnit.SECONDS).getText();
        } finally { recognizer.close(); }
    }
}
