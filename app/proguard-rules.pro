# The app is open source: names are kept so that crash reports can be read. Unused code is still removed.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable,Signature,*Annotation*,InnerClasses,EnclosingMethod

# yt-dlp and ffmpeg wrapper; yt-dlp's answers are read into its classes by Jackson, through reflection
-keep class com.yausername.** { *; }
-keep class com.fasterxml.jackson.** { *; }
-dontwarn com.fasterxml.jackson.databind.ext.**
-dontwarn java.beans.**

# unpacks Python and ffmpeg on first start; the formats it names but does not ship are not used
-keep class org.apache.commons.compress.archivers.zip.** { *; }
-dontwarn org.apache.commons.compress.**
-dontwarn org.tukaani.xz.**
-dontwarn com.github.luben.zstd.**
-dontwarn org.brotli.dec.**
-dontwarn org.objectweb.asm.**

# called from native code
-keepclasseswithmembernames,includedescriptorclasses class * { native <methods>; }
-keep class io.antmedia.rtmp_client.** { *; }

# created by name: background checks for followed channels, and Chromecast's options (full flavor)
-keep class * extends androidx.work.ListenableWorker { <init>(...); }
-keep class * implements com.google.android.gms.cast.framework.OptionsProvider { *; }
