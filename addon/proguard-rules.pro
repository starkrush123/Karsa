# Keep readable stack traces and AIDL/Shizuku entrypoints for the add-on.
-dontobfuscate
-keepattributes Signature,InnerClasses,EnclosingMethod,SourceFile,LineNumberTable

-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
-keep class com.google.android.accessibility.talkback.shizuku.** { *; }
-keep class io.github.starkrush123.karsa.addon.** { *; }
-keep class rikka.shizuku.** { *; }
-keep class rikka.sui.** { *; }
-keep class moe.shizuku.server.** { *; }
-dontwarn rikka.shizuku.**
