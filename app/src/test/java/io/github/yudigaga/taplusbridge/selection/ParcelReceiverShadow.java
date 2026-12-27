package io.github.yudigaga.taplusbridge.selection;

import android.os.Bundle;
import android.os.ResultReceiver;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.RealObject;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

/** Robolectric's default receiver skips the Binder stored in a parceled ResultReceiver. */
@Implements(ResultReceiver.class)
public final class ParcelReceiverShadow {
    @RealObject private ResultReceiver receiver;
    @Implementation protected void send(int code, Bundle data) {
        Shadow.directlyOn(receiver, ResultReceiver.class, "send",
                ClassParameter.from(int.class, code), ClassParameter.from(Bundle.class, data));
    }
}
