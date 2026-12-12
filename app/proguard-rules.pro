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

# 序列化模型整包保留，避免 R8 删掉 @Serializable 生成的 serializer
-keep,includedescriptorclasses class com.workbuddy.gateway.data.**$$serializer { *; }
-keep class com.workbuddy.gateway.data.** { *; }
# MMKV 走 JNI 反射
-keep class com.tencent.mmkv.** { *; }
# 加固校验自身
-keep class com.workbuddy.gateway.Sec { *; }
