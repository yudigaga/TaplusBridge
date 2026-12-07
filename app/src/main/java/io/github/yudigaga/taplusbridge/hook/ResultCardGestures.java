package io.github.yudigaga.taplusbridge.hook;

import android.view.View;
import io.github.yudigaga.taplusbridge.config.ResultWindowSettings;
import java.util.function.BooleanSupplier;

final class ResultCardGestures {
    private ResultCardGestures() {}

    static boolean bind(View card, View.OnClickListener normal, View.OnClickListener smallWindow,
                        ResultWindowSettings settings, BooleanSupplier active) {
        if (smallWindow == null || card.isLongClickable()) return false;
        View.OnClickListener tap = settings.swapGestures() ? smallWindow : normal;
        View.OnClickListener hold = settings.swapGestures() ? normal : smallWindow;
        card.setOnClickListener(view -> {
            if (active.getAsBoolean()) tap.onClick(view);
        });
        card.setOnLongClickListener(view -> {
            if (active.getAsBoolean()) hold.onClick(view);
            // The parent can consume a drag MOVE without notifying the child.
            return true;
        });
        return true;
    }
}
