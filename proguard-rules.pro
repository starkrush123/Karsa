# Keep readable class and method names for CrashLog and problem reports.
-dontobfuscate
-keepattributes Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,AnnotationDefault,SourceFile,LineNumberTable

# Native JNI callbacks and classes instantiated from C, C++, Rust, and LuaJava.
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
-keep class com.google.android.accessibility.utils.output.NativeAudioDsp { *; }
-keep class com.google.android.accessibility.braille.translate.** { *; }
-keep class com.google.android.accessibility.braille.brltty.** { *; }
-keep class com.google.android.accessibility.whisper.** { *; }
-keep class com.google.android.accessibility.luamemory.** { *; }
-keep class party.iroiro.luajava.** { *; }
-keep class com.google.ai.edge.litertlm.** { *; }
-keep class com.googlecode.tesseract.android.** { *; }
-keep class com.googlecode.leptonica.android.** { *; }
# Keep MediaPipe and Flogger un-inlined so Graph.<clinit> finds its caller on the stack.
-keep class com.google.mediapipe.** { *; }
-keep class com.google.common.flogger.** { *; }
-keep class ai.onnxruntime.** { *; }

# Shizuku user service, AIDL binders, and root shell entrypoints.
-keep class com.google.android.accessibility.talkback.shizuku.** { *; }
-keep class com.google.android.accessibility.talkback.audio.AccessibilityAudioOutput { *; }
-keep class io.github.starkrush123.karsa.addon.** { *; }
-keep class rikka.shizuku.** { *; }
-keep class rikka.sui.** { *; }
-keep class moe.shizuku.server.** { *; }

# Classes loaded by name from XML preferences, layouts, SettingsIndex, macros, and Lua scripting.
-keep class * extends androidx.fragment.app.Fragment {
    public <init>();
}
-keep class * extends androidx.preference.Preference {
    public <init>(android.content.Context, ...);
}
-keep class * extends android.view.View {
    public <init>(android.content.Context, android.util.AttributeSet, ...);
}
-keep class com.google.android.accessibility.talkback.preference.** { *; }
-keep class com.google.android.accessibility.material.preference.** { *; }
-keep class com.google.android.accessibility.talkback.macros.** { *; }
-keep class com.google.android.accessibility.talkback.scripting.** { *; }
-keep class com.google.android.accessibility.talkback.speechcontrol.** { *; }
-keep class com.google.android.accessibility.talkback.directtouch.** { *; }
-keep class com.google.android.accessibility.talkback.braille.** { *; }
-keep class com.google.android.accessibility.brailleime.** { *; }

# Third-party libraries that instantiate generated or manifest-declared classes via reflection.
-keep class * extends androidx.room.RoomDatabase {
    <init>();
}
-keep class * extends androidx.work.InputMerger {
    <init>();
}
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class * extends androidx.work.WorkerFactory {
    <init>();
}
-keep class * implements androidx.startup.Initializer {
    <init>();
}
-keep class * implements com.google.firebase.components.ComponentRegistrar {
    <init>();
}
-keep class com.google.mlkit.** { *; }
-keep class * implements androidx.camera.core.CameraXConfig$Provider {
    <init>();
}
-keep class * implements com.google.android.datatransport.runtime.backends.BackendFactory {
    <init>();
}
-keep class * implements androidx.versionedparcelable.VersionedParcelable {
    <init>();
}
-keep class * implements com.google.android.gms.common.internal.ReflectedParcelable {
    <init>(...);
    public static final android.os.Parcelable$Creator CREATOR;
}
-keep class * extends com.google.protobuf.GeneratedMessageLite { *; }

# Gson data models and enums serialized to JSON.
-keep class com.google.android.accessibility.gemineye.** { *; }
-keep class com.google.android.accessibility.braille.common.BrailleImeAction { *; }
-keep class * extends com.google.gson.TypeAdapter { *; }
-keep class * implements com.google.gson.TypeAdapterFactory { *; }
-keep class * extends com.google.gson.reflect.TypeToken { *; }

# Suppress missing optional compile-only annotations from third-party libraries.
-dontwarn org.checkerframework.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
-dontwarn com.google.j2objc.annotations.**
-dontwarn com.google.android.wearable.**
-dontwarn android.support.wearable.**
-dontwarn com.google.android.accessibility.talkback.actor.gemini.ArateaEndpoint
-dontwarn party.iroiro.luajava.**
-dontwarn com.googlecode.tesseract.**
-dontwarn com.googlecode.leptonica.**
-dontwarn com.google.ai.edge.litertlm.**
-dontwarn com.google.mediapipe.**
-dontwarn com.google.common.flogger.**
-dontwarn ai.onnxruntime.**
