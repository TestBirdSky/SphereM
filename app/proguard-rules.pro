# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
-keepattributes SourceFile,LineNumberTable
-keepattributes *Annotation*
-keepattributes Signature
-keepattributes Exceptions
-keepattributes InnerClasses
-keepattributes EnclosingMethod

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile
-dontshrink
-keep class kotlin.jvm.internal.** { *; }
-keep public class com.android.installreferrer.** { *; }
-keep class com.bytedance.sdk.shortplay.** {*;}

-keep class cn.shuzilm.core.** {*;}

# ============ Gson 混淆规则 ============
# Gson 使用泛型反序列化对象时，会用到反射，需要保留相关类
-dontwarn sun.misc.**
-keep class com.google.gson.** { *; }
-keep class com.google.gson.examples.android.model.** { <fields>; }
-keep class * implements com.google.gson.TypeAdapter
-keep class * implements com.google.gson.TypeAdapterFactory
-keep class * implements com.google.gson.JsonSerializer
-keep class * implements com.google.gson.JsonDeserializer

# 保留使用 Gson 反序列化的类（使用 @SerializedName 注解的类）
-keepclassmembers,allowobfuscation class * {
  @com.google.gson.annotations.SerializedName <fields>;
}


# 保留 Kotlin data class 的构造函数和属性（Gson 需要）
-keepclassmembers class * {
    <init>(...);
}

# 保留使用 TypeToken 的泛型类
-keep class com.google.gson.reflect.TypeToken { *; }
-keep class * extends com.google.gson.reflect.TypeToken


# 保留 Parcelable 实现类（如果使用）
-keep class * implements android.os.Parcelable {
    public static final android.os.Parcelable$Creator *;
}

-keep class com.alex.** { *;}
-keepclassmembers public class com.alex.** {
   public *;
}
-keep class com.bytedance.sdk.** { *; }

# Moloco 4.10+ 会在初始化回调里直接调用
# RequestConfiguration.getAgeRestrictedTreatment()（GMA 25.3.0 才有）。
# 线上包 minify 后若该方法被改名/裁掉，会在首启直接 NoSuchMethodError。
-keep class com.google.android.gms.ads.RequestConfiguration { *; }
-keep class com.google.android.gms.ads.RequestConfiguration$* { *; }
-keep class com.google.android.gms.ads.AgeRestrictedTreatment { *; }
-keep class com.google.android.gms.ads.MobileAds { *; }
-keep class com.google.ads.mediation.moloco.** { *; }
-keep class com.google.ads.mediation.common.** { *; }

# Media notification classes loaded by decrypted names and reflection.
-keep class android.support.v4.media.session.MediaSessionCompat { *; }
-keep class android.support.v4.media.session.MediaSessionCompat$Token { *; }
-keepclassmembers class android.support.v4.media.session.MediaSessionCompat {
    public static final int FLAG_HANDLES_MEDIA_BUTTONS;
    public static final int FLAG_HANDLES_TRANSPORT_CONTROLS;
    public <init>(android.content.Context, java.lang.String);
    public void setFlags(int);
    public void setSessionActivity(android.app.PendingIntent);
    public void setActive(boolean);
    public android.support.v4.media.session.MediaSessionCompat$Token getSessionToken();
    public void setPlaybackState(android.support.v4.media.session.PlaybackStateCompat);
    public void release();
}

-keep class androidx.media.app.NotificationCompat$MediaStyle { *; }
-keepclassmembers class androidx.media.app.NotificationCompat$MediaStyle {
    public <init>();
    public androidx.media.app.NotificationCompat$MediaStyle setMediaSession(
        android.support.v4.media.session.MediaSessionCompat$Token
    );
    android.support.v4.media.session.MediaSessionCompat$Token mToken;
}

-keep class android.support.v4.media.session.PlaybackStateCompat {
    public static final int STATE_PLAYING;
}
-keep class android.support.v4.media.session.PlaybackStateCompat$Builder {
    public <init>();
    public android.support.v4.media.session.PlaybackStateCompat$Builder setState(int, long, float);
    public android.support.v4.media.session.PlaybackStateCompat build();
}

-dontwarn android.os.SystemProperties

# For the VOD module
-keep class com.ss.ttm.** {*;}
-keep class com.ss.ttvideoengine.** {*;}
-keep class com.ss.mediakit.** {*;}
-keep class com.ss.texturerender.** {*;}
-keep class com.ss.vcbkit.** {*;}
-keep class com.bytedance.**{*;}
-keep class com.pandora.ttlicense2.**{*;}
-keep class com.pandora.common.applog.**{*;}
-keep class com.pandora.vod.VodSDK {*;}
-keep class com.bytertc.volcbaselog.VolcBaseLogConfig{*;}
-keep class com.bytertc.volcbaselog.VolcBaseLogNative{*;}
