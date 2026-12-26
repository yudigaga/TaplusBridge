package io.github.yudigaga.taplusbridge.bridge;

public final class BridgeContract {
    public static final String APP_PACKAGE = "io.github.yudigaga.taplusbridge";
    public static final String HOST_PACKAGE = "com.miui.contentextension";
    public static final String AUTHORITY = APP_PACKAGE + ".bridge";
    public static final String PREPARE = "prepare";
    public static final String RESOLVE_BATCH = "resolve_batch";
    // A worst-case reply contains one 64x64 ARGB icon per destination.
    public static final int PREVIEW_LINKS = 16, PREVIEW_CHARS = 16 * 1024;
    private BridgeContract() {}
}
