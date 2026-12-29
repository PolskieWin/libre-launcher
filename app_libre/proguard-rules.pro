# Add project specific ProGuard rules here.
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,SourceFile,LineNumberTable

# Preserve native JNI methods and their enclosing classes
-keepclasseswithmembernames class * {
    native <methods>;
}

# Launcher core classes, UI controllers, and reflection targets
-keep class git.artdeell.mojoexec.** { *; }
-keep class org.libre.launcher.** { *; }
-keep class com.kdt.mcgui.** { *; }
-keep class org.lwjgl.** { *; }
-keep class java.awt.** { *; }
-keep class javax.swing.** { *; }
-keep class sun.awt.** { *; }
-keep class net.java.openjdk.cacio.** { *; }
-keep class io.github.controlwear.** { *; }
-keep class com.github.** { *; }

# Gson + R8 Full Mode: preserve TypeToken generic signatures, adapters, and data models
-keep class com.google.gson.reflect.TypeToken { *; }
-keep class * extends com.google.gson.reflect.TypeToken { *; }
-keep class * extends com.google.gson.TypeAdapter { *; }
-keep class * implements com.google.gson.TypeAdapterFactory
-keep class * implements com.google.gson.JsonSerializer
-keep class * implements com.google.gson.JsonDeserializer
-keepclassmembers,allowobfuscation class * {
    @com.google.gson.annotations.SerializedName <fields>;
}
-keep class org.libre.launcher.home.** { *; }
-keep class org.libre.launcher.utils.** { *; }
-keep class org.libre.launcher.modding.** { *; }
-keep class org.libre.launcher.authenticator.** { *; }
-keep class org.libre.launcher.input.** { *; }
-keep class org.libre.launcher.instances.** { *; }
-keep class org.libre.launcher.librepack.** { *; }
-keep class org.libre.launcher.mobileglues.** { *; }
-keep class org.libre.launcher.tasks.** { *; }

# Serialization models and data classes (Gson)
-keepclassmembers enum * { *; }
-keep class * implements android.os.Parcelable {
    public static final android.os.Parcelable$Creator *;
}
-keepclassmembers class * implements java.io.Serializable {
    static final long serialVersionUID;
    private static final java.io.ObjectStreamField[] serialPersistentFields;
    private void writeObject(java.io.ObjectOutputStream);
    private void readObject(java.io.ObjectInputStream);
    java.lang.Object writeReplace();
    java.lang.Object readResolve();
}

# Math and expression parsing
-keep class net.objecthunter.exp4j.** { *; }
-keepclassmembers class net.objecthunter.exp4j.** { *; }

# File dialog bridge: methods are looked up by name from native code
-keep class org.libre.launcher.game.platform.dialog.FileDialogBridge { *; }

# Home screen tiles are saved as JSON with Gson, the field names must stay
-keep class org.libre.launcher.home.HomeTile { *; }

# JNA and dynamic linkers
-keep class com.sun.jna.** { *; }
-dontwarn java.awt.**
-dontwarn javax.swing.**
-dontwarn sun.awt.**
-dontwarn com.sun.jna.**

# Submodule JNI bridges (SDL, GLFW/dnbootstrap) & file chooser views
-keep class org.libsdl.app.** { *; }
-keep class git.mojo.sdl.** { *; }
-keep class git.artdeell.** { *; }
-keep class com.kdt.** { *; }
-keep class com.ipaulpro.afilechooser.** { *; }
-keep class fr.spse.extended_view.** { *; }
-keep class fr.spse.gamepad_remapper.** { *; }
-keep class top.defaults.checkerboarddrawable.** { *; }
-keep class com.caverock.androidsvg.** { *; }
-dontwarn org.jetbrains.annotations.**
-dontwarn javax.annotation.**
