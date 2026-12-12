# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class com.workbuddy.chat.data.** {
    *** Companion;
}
-keepclasseswithmembers class com.workbuddy.chat.data.** {
    kotlinx.serialization.KSerializer serializer(...);
}
# MMKV 依赖 JNI
-keep class com.tencent.mmkv.** { *; }
