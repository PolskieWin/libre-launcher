package org.libre.launcher.value;

import java.io.File;

public class NativeLibraryExtractable {
    public final File path;
    public final ExtractSettings extractInfo;
    public final boolean lwjglNative;

    public NativeLibraryExtractable(File path, ExtractSettings extractInfo) {
        this(path, extractInfo, false);
    }

    public NativeLibraryExtractable(File path, ExtractSettings extractInfo, boolean lwjglNative) {
        this.path = path;
        this.extractInfo = extractInfo;
        this.lwjglNative = lwjglNative;
    }
}
