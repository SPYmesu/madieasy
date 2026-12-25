package su.spyme.madieasy.server

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.AppenderBase
import ch.qos.logback.core.OutputStreamAppender
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.slf4j.LoggerFactory
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Строки лога логгера [loggerName] в том виде, в каком их пишет боевой
 * энкодер logback (берётся у appender'а STDOUT из logback.xml): поля события
 * лежат на верхнем уровне JSON, по ним Loki разбирает `| json`.
 *
 * Свой appender и свой уровень логгера на время [block]: результат не
 * зависит ни от `LOG_LEVEL`, ни от того, куда настроен вывод.
 */
inline fun captureLog(loggerName: String, block: () -> Unit): List<JsonObject> {
    val logger = LoggerFactory.getLogger(loggerName) as Logger
    val root = LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as Logger
    @Suppress("UNCHECKED_CAST")
    val encoder = (root.getAppender("STDOUT") as OutputStreamAppender<ILoggingEvent>).encoder
    val lines = CopyOnWriteArrayList<String>()
    val appender = object : AppenderBase<ILoggingEvent>() {
        override fun append(event: ILoggingEvent) {
            lines += encoder.encode(event).decodeToString()
        }
    }
    appender.context = logger.loggerContext
    appender.start()
    val previousLevel = logger.level
    logger.level = Level.INFO
    logger.addAppender(appender)
    try {
        block()
    } finally {
        logger.detachAppender(appender)
        logger.level = previousLevel
    }
    return lines.map { Json.parseToJsonElement(it).jsonObject }
}

/** Ключи, которые энкодер добавляет к любой строке сам, без полей события. */
fun standardLogKeys(): Set<String> =
    captureLog("LogCapture") { LoggerFactory.getLogger("LogCapture").info("bare") }.single().keys
