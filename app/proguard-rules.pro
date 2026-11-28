# kotlinx.serialization：保留 @Serializable 类的序列化器
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class com.gitmanager.** {
    *** Companion;
}
-keepclasseswithmembers class com.gitmanager.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.gitmanager.**$$serializer { *; }
-keep class com.gitmanager.github.** { *; }

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# androidx.security:security-crypto 依赖 Google Tink，Tink 引用了 errorprone 注解（编译期注解，运行时不需要）
-dontwarn com.google.errorprone.annotations.**
-dontwarn com.google.crypto.tink.**
-dontwarn javax.annotation.**

# ===== JGit 在 Android 上缺的可选依赖 =====
# JGit 是为 JVM 写的，它引用了三类 Android 上不存在的 API：
#   java.lang.management / javax.management —— JMX 监控（WindowCache、GC 的 PID 锁）
#   org.ietf.jgss                          —— GSSAPI/Kerberos 认证
#   org.slf4j.impl.StaticLoggerBinder      —— slf4j 的具体绑定
# 这些代码路径在 Android 上根本不会执行（我们只走 HTTP(S) 基本认证），
# 但 R8 会因为找不到类而中止。只 dontwarn 不 keep，让 R8 正常裁剪掉。
-dontwarn java.lang.management.**
-dontwarn javax.management.**
-dontwarn org.ietf.jgss.**
-dontwarn org.slf4j.impl.StaticLoggerBinder
