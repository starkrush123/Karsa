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

# Shizuku user service, AIDL binders, and root shell entrypoints.
-keep class com.google.android.accessibility.talkback.shizuku.** { *; }
-keep class io.github.starkrush123.karsa.addon.** { *; }
-keep class rikka.shizuku.** { *; }

# Classes loaded by name from XML preferences, SettingsIndex, macros, and Lua scripting.
-keep class com.google.android.accessibility.talkback.preference.** { *; }
-keep class com.google.android.accessibility.material.preference.** { *; }
-keep class com.google.android.accessibility.talkback.macros.** { *; }
-keep class com.google.android.accessibility.talkback.scripting.** { *; }
-keep class com.google.android.accessibility.talkback.speechcontrol.** { *; }
-keep class com.google.android.accessibility.talkback.directtouch.** { *; }
-keep class com.google.android.accessibility.talkback.braille.** { *; }
-keep class com.google.android.accessibility.brailleime.** { *; }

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
