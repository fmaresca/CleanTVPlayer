# Keep data models and serialization for Gson
-keepattributes Signature, InnerClasses, EnclosingMethod
-keep class com.frank.cleantvplayer.data.** { *; }
-keepclassmembers class com.frank.cleantvplayer.data.** { *; }
-keep class com.frank.cleantvplayer.subtitles.** { *; }
-keepclassmembers class com.frank.cleantvplayer.subtitles.** { *; }
-keep class com.frank.cleantvplayer.util.SettingsBackup { *; }
-keepclassmembers class com.frank.cleantvplayer.util.SettingsBackup { *; }
-keep class com.frank.cleantvplayer.util.DvrBackupSettings { *; }
-keepclassmembers class com.frank.cleantvplayer.util.DvrBackupSettings { *; }
-keep class com.frank.cleantvplayer.util.DvrBackupJob { *; }
-keepclassmembers class com.frank.cleantvplayer.util.DvrBackupJob { *; }
-keep class com.frank.cleantvplayer.util.DvrBackupSeriesRule { *; }
-keepclassmembers class com.frank.cleantvplayer.util.DvrBackupSeriesRule { *; }
-keepclassmembers class * {
    @com.google.gson.annotations.SerializedName <fields>;
}

# Custom WorkManager Workers instantiated via reflection
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# OkHttp & Okio rules
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Glide rules
-keep public class * implements com.bumptech.glide.module.GlideModule
-keep class * extends com.bumptech.glide.module.AppGlideModule { <init>(...); }

# Google Cast Framework OptionsProvider (manifest-referenced via reflection)
-keep class * implements com.google.android.gms.cast.framework.OptionsProvider {
    public <init>();
}
-dontwarn com.google.android.gms.cast.**

# Strip verbose and debug logs in release builds (preserve Log.i for BufferDiag telemetry)
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}
