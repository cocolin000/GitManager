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

# ===== JGit 的 NLS 文本包（反射，必须 keep 类名/构造/字段）=====
# JGit 的提示文案不是硬编码常量，而是从 JGitText.properties 反射灌进
# org.eclipse.jgit.internal.JGitText 的 public String 字段：
#   GlobalBundleCache: bundleClass.getDeclaredConstructor().newInstance()
#   TranslationBundle.load:
#       ResourceBundle.getBundle(clazz.getName(), locale, cl)
#       clazz.getFields() → 逐个 Field.set(按字段名取 properties 里的值)
# 三处依赖的东西正好都是 R8 会改的：类名、无参构造、public 字段名。
# 全混淆（release 包）下会抛：
#   NoSuchMethodException: r7.a.<init> []      ← 类被改名成 r7.a 且构造被删
# 症状：push/pull 时才失败，报的还是这种混淆名，看不出源头。
# 注意不能在 `class` 前面只写一个 `*`：那样匹配不到带包的类。
-keep class ** extends org.eclipse.jgit.nls.TranslationBundle { *; }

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
