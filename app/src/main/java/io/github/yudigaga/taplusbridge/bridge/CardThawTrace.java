package io.github.yudigaga.taplusbridge.bridge;

import android.content.Context;
import android.util.Log;

/** Correlates the host and worker using only diagnostic labels and numeric state. */
public final class CardThawTrace {
    public static final String ATTEMPT = "recognition_card_attempt";

    private CardThawTrace() {}

    public static String event(long attempt, String stage, String outcome) {
        return "card_thaw attempt=" + attempt + " stage=" + stage + " outcome=" + outcome;
    }

    public static void report(long attempt, String stage, String outcome) {
        if (attempt > 0) Log.i("TaplusBridge", event(attempt, stage, outcome));
    }

    public static void reportState(long attempt, String stage, String outcome, Context context, String target) {
        if (attempt <= 0) return;
        int setting;
        try { setting = context.getPackageManager().getApplicationEnabledSetting(target); }
        catch (RuntimeException unavailable) { setting = -1; }
        report(attempt, stage, outcome + " observed_setting=" + setting);
    }
}
