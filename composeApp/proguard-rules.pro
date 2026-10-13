# Правила R8 для release-сборки.
#
# Compose, Ktor, OkHttp, корутины, DataStore и kotlinx.serialization приносят
# свои consumer-правила; здесь только то, что касается кода приложения.

# --- kotlinx.serialization: модели приложения и shared ---
# Кэши в DataStore и маршруты навигации разбираются по сгенерированным
# сериализаторам; имена полей задают JSON, поэтому их не переименовываем.
-keepattributes *Annotation*, InnerClasses
-keep,includedescriptorclasses class su.spyme.madieasy.**$$serializer { *; }
-keepclassmembers class su.spyme.madieasy.** {
    *** Companion;
}
-keepclasseswithmembers class su.spyme.madieasy.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep @kotlinx.serialization.Serializable class su.spyme.madieasy.** { *; }

# --- Проверка сертификатов МАДИ ---
# OkHttp и X509TrustManagerExtensions ищут методы trust manager'а по имени.
-keep class su.spyme.madieasy.AiaTrustManager { *; }

# --- SLF4J → logcat ---
# Провайдер находится через ServiceLoader.
-keep class uk.uuid.slf4j.android.** { *; }
-dontwarn org.slf4j.**

# Мостик webapp → приложение (WebView навигатора): методы зовёт JS по имени.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
