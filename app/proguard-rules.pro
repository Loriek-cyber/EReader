# Media3 resolves extractors, renderers, metadata entries and session classes via reflection/Bundle
# round-trips; keep it intact in release builds (debug builds are not minified, hence "works in Android Studio").
-keep class androidx.media3.** { *; }
-keep interface androidx.media3.** { *; }
-dontwarn androidx.media3.**

# Gson / OkHttp / Glide / epub4j / jsoup are loaded reflectively or via service files.
-keep class com.google.gson.** { *; }
-dontwarn com.google.gson.**
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-keep class io.documentnode.epub4j.** { *; }
-dontwarn io.documentnode.epub4j.**
-dontwarn org.xmlpull.**
-dontwarn net.sf.kxml.**
-keep class org.jsoup.** { *; }
-dontwarn org.jsoup.**

# App code (Media3 session binds to the service by class name).
-keep class com.logininc.ereader.service.** { *; }
-keep class com.logininc.ereader.model.** { *; }

# Readable stack traces for crash reports.
-keepattributes SourceFile,LineNumberTable,Signature,*Annotation*,InnerClasses,EnclosingMethod
