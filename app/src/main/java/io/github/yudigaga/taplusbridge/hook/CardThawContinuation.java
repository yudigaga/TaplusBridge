package io.github.yudigaga.taplusbridge.hook;

import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;
import java.util.Objects;

final class CardThawContinuation {
    private final Intent approved;
    private boolean consumed;

    CardThawContinuation(Intent approved) { this.approved = new Intent(approved); }

    @SuppressWarnings("deprecation")
    Intent consume(int code, Bundle reply) {
        if (consumed) return null;
        consumed = true;
        if (code != 1 || reply == null || reply.size() != 1 || !(reply.get("target") instanceof Intent target)
                || target.getSelector() != null || target.getClipData() != null
                || !Objects.equals(approved.getAction(), target.getAction())) return null;
        ComponentName component = target.getComponent();
        String expectedPackage = approved.getComponent() == null ? approved.getPackage()
                : approved.getComponent().getPackageName();
        if (component == null || !HostPolicy.validTarget(expectedPackage)
                || !expectedPackage.equals(component.getPackageName())
                || (target.getPackage() != null && !expectedPackage.equals(target.getPackage()))
                || (approved.getComponent() != null && !approved.getComponent().equals(component))) return null;
        if (!Objects.equals(approved.getData(), target.getData())
                || !Objects.equals(approved.getType(), target.getType())
                || (!Intent.ACTION_MAIN.equals(approved.getAction())
                    && !Objects.equals(approved.getCategories(), target.getCategories()))) return null;
        return new Intent(target);
    }
}
