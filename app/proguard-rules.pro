# Keep data models and serialization for Gson
-keep class com.frank.cleantvplayer.data.** { *; }
-keepclassmembers class com.frank.cleantvplayer.data.** { *; }
-keepclassmembers class * {
    @com.google.gson.annotations.SerializedName <fields>;
}

# Keep Leanback UI and card presenters
-keep class com.frank.cleantvplayer.ui.** { *; }
-keep class androidx.leanback.** { *; }

# Keep Media3 / ExoPlayer core components
-keep class androidx.media3.exoplayer.** { *; }
-keep class androidx.media3.ui.** { *; }
-keep class androidx.media3.common.** { *; }

# WorkManager
-keep class androidx.work.** { *; }
-keep class com.frank.cleantvplayer.dvr.** { *; }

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

# Android TV Provider
-keep class androidx.tvprovider.** { *; }
-keep class com.frank.cleantvplayer.tv.** { *; }

# Google Cast Framework
-keep class com.frank.cleantvplayer.cast.** { *; }
-keep class * extends com.google.android.gms.cast.framework.OptionsProvider
-dontwarn com.google.android.gms.cast.**
