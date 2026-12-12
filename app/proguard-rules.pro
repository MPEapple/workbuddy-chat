# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class com.workbuddy.gateway.data.** {
    *** Companion;
}
-keepclasseswithmembers class com.workbuddy.gateway.data.** {
    kotlinx.serialization.KSerializer serializer(...);
}
