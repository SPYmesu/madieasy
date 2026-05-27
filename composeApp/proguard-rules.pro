# Правила ProGuard / R8 для проекта.
#
# isMinifyEnabled пока выключен — эти правила лежат «про запас».
# Когда решим включать R8 в release: достаточно поставить isMinifyEnabled = true в build.gradle.kts,
# и эти правила вступят в силу. До этого момента они ни на что не влияют.

# --- Kotlin / Compose ---
-keepclassmembers class kotlin.Metadata { *; }
-dontwarn kotlin.**
-dontwarn kotlinx.**

# Сохраняем рантайм Compose / интринсики компилятора
-keep class androidx.compose.** { *; }
-keep class kotlin.coroutines.Continuation
-keep class kotlinx.coroutines.** { *; }
-dontwarn kotlinx.coroutines.**

# --- kotlinx.serialization ---
# Преамбула из официального README serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.SerializationKt
-keep,includedescriptorclasses class su.spyme.madieasy.**$$serializer { *; }
-keepclassmembers class su.spyme.madieasy.** {
    *** Companion;
}
-keepclasseswithmembers class su.spyme.madieasy.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# --- kotlinx-datetime ---
-keep class kotlinx.datetime.** { *; }
-dontwarn kotlinx.datetime.**

# --- Ktor (клиент + согласование контента) ---
-keep class io.ktor.** { *; }
-keepclassmembers class io.ktor.** { *; }
-dontwarn io.ktor.**
-dontwarn org.slf4j.**

# OkHttp engine (используется на Android)
-dontwarn okhttp3.**
-dontwarn okio.**
-keep class okhttp3.** { *; }
-keep class okio.** { *; }

# --- ksoup (HTML-парсер) ---
-keep class com.fleeksoft.ksoup.** { *; }
-dontwarn com.fleeksoft.ksoup.**

# --- Coil 3 ---
-keep class coil3.** { *; }
-dontwarn coil3.**

# --- DataStore ---
-keep class androidx.datastore.** { *; }
-dontwarn androidx.datastore.**

# --- App models, сериализуемые в DataStore (JSON) ---
# На случай если включим R8 — не дать ему обфусцировать поля @Serializable моделей.
-keep @kotlinx.serialization.Serializable class su.spyme.madieasy.** { *; }
-keepclassmembers class su.spyme.madieasy.** {
    @kotlinx.serialization.SerialName <fields>;
}

# --- BuildInfo (читается через рефлексию из настроек?) — на всякий случай ---
-keep class su.spyme.madieasy.BuildInfo { *; }

# --- AppWidget / Receivers — Android создаёт их по имени класса ---
-keep class su.spyme.madieasy.widget.** { *; }
-keep class su.spyme.madieasy.NotificationReceiver { *; }
