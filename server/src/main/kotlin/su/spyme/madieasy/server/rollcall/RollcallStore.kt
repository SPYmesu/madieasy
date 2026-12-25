package su.spyme.madieasy.server.rollcall

import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toJavaInstant
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toKotlinInstant
import kotlinx.datetime.toKotlinLocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Properties

/** Ответ на перекличке. Не ответивший – `null`. */
@Serializable
enum class Answer(val button: String, val pastButton: String) {
    HERE("✅ Я на паре", "✅ Я был(а) на паре"),
    REASON("🤒 Я болею (ув. причина)", "🤒 Я болел(а) (ув. причина)"),
    ABSENT("❌ Я не на паре", "❌ Меня не было"),
}

/** Группа из списка МАДИ; [id] `null` – заочная, у неё есть только имя. */
@Serializable
data class GroupRef(val name: String, val id: Int? = null)

@Serializable
data class ChatSettings(
    val group: GroupRef? = null,
    /** Тема, куда приходит перекличка, запущенная из приложения; 0 – общая, `null` – ещё не выбрана. */
    val threadId: Long? = null,
    /** Темы, где боту писали команды: списка тем у Telegram нет. */
    val topics: Map<Long, String> = emptyMap(),
    /** Минут до автозавершения, 0 – выключено. */
    val timer: Int = 60,
    val message: String = DEFAULT_MESSAGE,
    val buttons: Map<Answer, String> = emptyMap(),
    val birthdays: Boolean = true,
    val morning: Boolean = false,
    val morningThreadId: Long = 0,
) {
    companion object {
        const val DEFAULT_MESSAGE = "🙋 Перекличка на наличие на паре"
        val TIMER_RANGE = 30..90
    }
}

data class Chat(val id: Long, val title: String, val admins: List<Long>, val settings: ChatSettings)

@Serializable
data class Student(val userId: Long, val name: String, val birthdate: LocalDate? = null)

/** Пара, к которой относится перекличка: день, время «12:20 - 13:50» и предмет, как в расписании. */
@Serializable
data class LessonRef(val date: LocalDate, val time: String, val subject: String)

data class Rollcall(
    val id: Long,
    val chatId: Long,
    val threadId: Long,
    val text: String,
    val lesson: LessonRef?,
    val startedAt: Instant,
    val endsAt: Instant?,
    val finishedAt: Instant?,
    val messageId: String?,
    val tagMessageId: String?,
    val resultChatId: Long,
    val resultMessageId: String?,
)

data class Entry(val userId: Long, val name: String, val answer: Answer?, val clicks: Int)

/** Строка истории: сколько было и сколько всего. */
data class RollcallSummary(val rollcall: Rollcall, val here: Int, val total: Int)

sealed interface AnswerResult {
    data object Inactive : AnswerResult
    data object NotStudent : AnswerResult
    data object Same : AnswerResult
    data class Wait(val seconds: Long) : AnswerResult
    data class Saved(val changed: Boolean) : AnswerResult
}

/**
 * Беседы, студенты и переклички в Postgres. У каждой соцсети свои id бесед и людей, поэтому
 * ключ везде начинается с [platform]: боту VK или MAX нужен свой экземпляр хранилища.
 * Обновления Telegram обрабатываются параллельно, и всё, что зависит от прежнего
 * состояния (ответ, завершение, настройки), решается внутри одной транзакции.
 */
// Соединение на каждый вызов, как в NotificationStore; пул – если перекличек станет сотни сразу.
class RollcallStore(private val url: String, private val user: String, private val password: String, private val platform: String = "telegram") {

    /** Та же база для другой соцсети: беседы, люди и история у каждой свои. */
    fun on(platform: String) = RollcallStore(url, user, password, platform)

    private val json = Json { ignoreUnknownKeys = true }
    private val ids = ListSerializer(Long.serializer())

    private val props = Properties().apply {
        setProperty("user", user)
        setProperty("password", password)
        setProperty("connectTimeout", "5")
        setProperty("socketTimeout", "30")
    }

    private fun <T> tx(block: (Connection) -> T): T = DriverManager.getConnection(url, props).use { c ->
        c.autoCommit = false
        try {
            block(c).also { c.commit() }
        } catch (e: Throwable) {
            runCatching { c.rollback() }
            throw e
        }
    }

    private fun Connection.prepare(sql: String, args: Array<out Any?>): PreparedStatement = prepareStatement(sql).also { st ->
        args.forEachIndexed { i, a ->
            st.setObject(i + 1, when (a) {
                is Instant -> OffsetDateTime.ofInstant(a.toJavaInstant(), ZoneOffset.UTC)
                is LocalDate -> a.toJavaLocalDate()
                is Answer -> a.name
                else -> a
            })
        }
    }

    private fun <T> Connection.query(sql: String, vararg args: Any?, map: (ResultSet) -> T): List<T> =
        prepare(sql, args).use { st -> st.executeQuery().use { rs -> buildList { while (rs.next()) add(map(rs)) } } }

    private fun Connection.exec(sql: String, vararg args: Any?): Int = prepare(sql, args).use { it.executeUpdate() }

    private fun ResultSet.longOrNull(column: String): Long? = getLong(column).takeIf { !wasNull() }
    private fun ResultSet.instant(column: String): Instant? =
        getObject(column, OffsetDateTime::class.java)?.toInstant()?.toKotlinInstant()
    private fun ResultSet.date(column: String): LocalDate? =
        getObject(column, java.time.LocalDate::class.java)?.toKotlinLocalDate()

    fun migrate() = tx { c ->
        c.createStatement().use {
            it.execute(
                """
                CREATE TABLE IF NOT EXISTS bot_users (
                    platform   TEXT NOT NULL,
                    user_id    BIGINT NOT NULL,
                    group_name TEXT,
                    group_id   INT,
                    PRIMARY KEY (platform, user_id)
                );
                CREATE TABLE IF NOT EXISTS bot_chats (
                    platform TEXT NOT NULL,
                    chat_id  BIGINT NOT NULL,
                    title    TEXT NOT NULL,
                    admins   JSONB NOT NULL DEFAULT '[]',
                    settings JSONB NOT NULL DEFAULT '{}',
                    left_at  TIMESTAMPTZ,
                    PRIMARY KEY (platform, chat_id)
                );
                CREATE TABLE IF NOT EXISTS bot_students (
                    platform  TEXT NOT NULL,
                    chat_id   BIGINT NOT NULL,
                    user_id   BIGINT NOT NULL,
                    name      TEXT NOT NULL,
                    birthdate DATE,
                    position  INT NOT NULL,
                    PRIMARY KEY (platform, chat_id, user_id),
                    FOREIGN KEY (platform, chat_id) REFERENCES bot_chats ON UPDATE CASCADE ON DELETE CASCADE
                );
                CREATE TABLE IF NOT EXISTS rollcalls (
                    id                BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                    platform          TEXT NOT NULL,
                    chat_id           BIGINT NOT NULL,
                    thread_id         BIGINT NOT NULL,
                    text              TEXT NOT NULL,
                    lesson_date       DATE,
                    lesson_time       TEXT,
                    lesson_subject    TEXT,
                    started_at        TIMESTAMPTZ NOT NULL,
                    ends_at           TIMESTAMPTZ,
                    finished_at       TIMESTAMPTZ,
                    message_id        TEXT,
                    tag_message_id    TEXT,
                    result_chat_id    BIGINT NOT NULL,
                    result_message_id TEXT,
                    reminded          INT NOT NULL DEFAULT 1000,
                    closed            BOOLEAN NOT NULL DEFAULT false,
                    FOREIGN KEY (platform, chat_id) REFERENCES bot_chats ON UPDATE CASCADE ON DELETE CASCADE
                );
                CREATE UNIQUE INDEX IF NOT EXISTS rollcalls_active
                    ON rollcalls (platform, chat_id, thread_id) WHERE finished_at IS NULL;
                CREATE INDEX IF NOT EXISTS rollcalls_chat ON rollcalls (platform, chat_id, started_at);
                CREATE TABLE IF NOT EXISTS rollcall_answers (
                    rollcall_id BIGINT NOT NULL REFERENCES rollcalls (id) ON DELETE CASCADE,
                    user_id     BIGINT NOT NULL,
                    name        TEXT NOT NULL,
                    position    INT NOT NULL,
                    answer      TEXT,
                    answered_at TIMESTAMPTZ,
                    clicks      INT NOT NULL DEFAULT 0,
                    PRIMARY KEY (rollcall_id, user_id)
                );
                CREATE TABLE IF NOT EXISTS bot_deletions (
                    platform   TEXT NOT NULL,
                    chat_id    BIGINT NOT NULL,
                    message_id TEXT NOT NULL,
                    delete_at  TIMESTAMPTZ NOT NULL,
                    PRIMARY KEY (platform, chat_id, message_id)
                );
                CREATE TABLE IF NOT EXISTS bot_sent (
                    platform TEXT NOT NULL,
                    chat_id  BIGINT NOT NULL,
                    kind     TEXT NOT NULL,
                    day      DATE NOT NULL,
                    PRIMARY KEY (platform, chat_id, kind, day)
                );
                """.trimIndent()
            )
        }
    }

    // ---- Люди, писавшие боту в личку ----

    fun rememberUser(userId: Long) = tx { c ->
        c.exec("INSERT INTO bot_users (platform, user_id) VALUES (?, ?) ON CONFLICT DO NOTHING", platform, userId)
    }

    fun forgetUser(userId: Long) = tx { c -> c.exec("DELETE FROM bot_users WHERE platform = ? AND user_id = ?", platform, userId) }

    fun knowsUser(userId: Long): Boolean = tx { c ->
        c.query("SELECT 1 FROM bot_users WHERE platform = ? AND user_id = ?", platform, userId) { true }.isNotEmpty()
    }

    fun userGroup(userId: Long): GroupRef? = tx { c ->
        c.query("SELECT group_name, group_id FROM bot_users WHERE platform = ? AND user_id = ?", platform, userId) { rs ->
            rs.getString("group_name")?.let { GroupRef(it, rs.longOrNull("group_id")?.toInt()) }
        }.firstOrNull()
    }

    fun setUserGroup(userId: Long, group: GroupRef) = tx { c ->
        c.exec(
            "INSERT INTO bot_users (platform, user_id, group_name, group_id) VALUES (?, ?, ?, ?) " +
                "ON CONFLICT (platform, user_id) DO UPDATE SET group_name = EXCLUDED.group_name, group_id = EXCLUDED.group_id",
            platform, userId, group.name, group.id,
        )
    }

    // ---- Беседы ----

    private fun chat(rs: ResultSet) = Chat(
        rs.getLong("chat_id"), rs.getString("title"),
        json.decodeFromString(ids, rs.getString("admins")),
        json.decodeFromString(ChatSettings.serializer(), rs.getString("settings")),
    )

    /** Беседа, где бот сейчас есть. */
    fun chat(chatId: Long): Chat? = tx { c ->
        c.query("SELECT * FROM bot_chats WHERE platform = ? AND chat_id = ? AND left_at IS NULL", platform, chatId, map = ::chat).firstOrNull()
    }

    /** Заводит беседу или возвращает прежнюю, если бота убирали. */
    fun saveChat(chatId: Long, title: String, admins: List<Long>) = tx { c ->
        c.exec(
            "INSERT INTO bot_chats (platform, chat_id, title, admins) VALUES (?, ?, ?, ?::jsonb) " +
                "ON CONFLICT (platform, chat_id) DO UPDATE SET title = EXCLUDED.title, admins = EXCLUDED.admins, left_at = NULL",
            platform, chatId, title, json.encodeToString(ids, admins),
        )
    }

    fun leaveChat(chatId: Long, now: Instant) = tx { c ->
        c.exec("UPDATE bot_chats SET left_at = ? WHERE platform = ? AND chat_id = ? AND left_at IS NULL", now, platform, chatId)
    }

    /** Группа стала супергруппой: Telegram выдал ей новый id. */
    fun migrateChat(from: Long, to: Long) = tx { c ->
        // Повтор переезда прежнюю запись уже не находит и ничего не делает.
        if (from == to || c.query("SELECT 1 FROM bot_chats WHERE platform = ? AND chat_id = ? FOR UPDATE", platform, from) { true }.isEmpty()) return@tx
        // Занимаем новый id и держим его запись до конца, чтобы параллельная команда не вклинилась.
        c.exec("INSERT INTO bot_chats (platform, chat_id, title) VALUES (?, ?, '') ON CONFLICT DO NOTHING", platform, to)
        c.query("SELECT 1 FROM bot_chats WHERE platform = ? AND chat_id = ? FOR UPDATE", platform, to) { true }
        c.mergeChat(source = to, target = from)
        c.exec("UPDATE bot_chats SET chat_id = ?, left_at = NULL WHERE platform = ? AND chat_id = ?", to, platform, from)
        // Иначе сегодняшнее расписание и поздравления ушли бы второй раз.
        c.exec("INSERT INTO bot_sent (platform, chat_id, kind, day) SELECT platform, ?, kind, day FROM bot_sent WHERE platform = ? AND chat_id = ? ON CONFLICT DO NOTHING", to, platform, from)
    }

    /**
     * Новую беседу бот мог уже завести и принять в ней студентов, настройки и ответы: переносим всё
     * в [target] и удаляем [source]. Что задано в [source], то свежее.
     */
    private fun Connection.mergeChat(source: Long, target: Long) {
        // В settings лежат только отличия от умолчаний, поэтому `||` не затирает прежнее пустым.
        exec(
            "UPDATE bot_chats t SET title = COALESCE(NULLIF(s.title, ''), t.title), admins = COALESCE(NULLIF(s.admins, '[]'), t.admins), " +
                "settings = t.settings || s.settings " +
                "FROM bot_chats s WHERE t.platform = ? AND t.chat_id = ? AND s.platform = t.platform AND s.chat_id = ?",
            platform, target, source,
        )
        exec(
            "INSERT INTO bot_students (platform, chat_id, user_id, name, birthdate, position) " +
                "SELECT platform, ?, user_id, name, birthdate, " +
                "position + (SELECT COALESCE(MAX(position), 0) FROM bot_students WHERE platform = ? AND chat_id = ?) " +
                "FROM bot_students WHERE platform = ? AND chat_id = ? " +
                "ON CONFLICT (platform, chat_id, user_id) DO UPDATE SET name = EXCLUDED.name, birthdate = COALESCE(EXCLUDED.birthdate, bot_students.birthdate)",
            target, platform, target, platform, source,
        )
        // Идущая в теме перекличка одна: прежнюю завершаем, её ответы остаются в истории.
        exec(
            "UPDATE rollcalls SET finished_at = now() WHERE platform = ? AND chat_id = ? AND finished_at IS NULL " +
                "AND thread_id IN (SELECT thread_id FROM rollcalls WHERE platform = ? AND chat_id = ? AND finished_at IS NULL)",
            platform, target, platform, source,
        )
        exec("UPDATE rollcalls SET chat_id = ? WHERE platform = ? AND chat_id = ?", target, platform, source)
        exec("DELETE FROM bot_chats WHERE platform = ? AND chat_id = ?", platform, source)
    }

    /** Беседы, где [userId] в сохранённом списке админов. */
    fun chatsOfAdmin(userId: Long): List<Chat> = tx { c ->
        c.query(
            "SELECT * FROM bot_chats WHERE platform = ? AND left_at IS NULL AND admins @> ?::jsonb ORDER BY title",
            platform, "[$userId]", map = ::chat,
        )
    }

    fun chats(): List<Chat> = tx { c ->
        c.query("SELECT * FROM bot_chats WHERE platform = ? AND left_at IS NULL", platform, map = ::chat)
    }

    fun updateSettings(chatId: Long, change: (ChatSettings) -> ChatSettings): ChatSettings? = tx { c ->
        val chat = c.query("SELECT * FROM bot_chats WHERE platform = ? AND chat_id = ? FOR UPDATE", platform, chatId, map = ::chat)
            .firstOrNull() ?: return@tx null
        val next = change(chat.settings)
        if (next != chat.settings) c.exec(
            "UPDATE bot_chats SET settings = ?::jsonb WHERE platform = ? AND chat_id = ?",
            json.encodeToString(ChatSettings.serializer(), next), platform, chatId,
        )
        next
    }

    // ---- Студенты ----

    fun students(chatId: Long): List<Student> = tx { c -> c.students(chatId) }

    private fun Connection.students(chatId: Long, lock: Boolean = false) = query(
        "SELECT * FROM bot_students WHERE platform = ? AND chat_id = ? ORDER BY position, user_id" + if (lock) " FOR UPDATE" else "",
        platform, chatId, map = ::student,
    )

    /** true – добавлен, false – обновлён. Без даты рождения прежняя остаётся. */
    fun saveStudent(chatId: Long, s: Student): Boolean = tx { c ->
        // Беседу держим до конца: два добавления сразу иначе взяли бы одно место в списке.
        c.query("SELECT 1 FROM bot_chats WHERE platform = ? AND chat_id = ? FOR UPDATE", platform, chatId) { true }
        val added = c.exec(
            "UPDATE bot_students SET name = ?, birthdate = COALESCE(?::date, birthdate) WHERE platform = ? AND chat_id = ? AND user_id = ?",
            s.name, s.birthdate, platform, chatId, s.userId,
        ) == 0
        if (added) c.exec(
            "INSERT INTO bot_students (platform, chat_id, user_id, name, birthdate, position) " +
                "SELECT ?, ?, ?, ?, ?::date, COALESCE(MAX(position), 0) + 1 FROM bot_students WHERE platform = ? AND chat_id = ?",
            platform, chatId, s.userId, s.name, s.birthdate, platform, chatId,
        )
        added
    }

    /** Правит существующего поверх того, что в базе сейчас; false – его уже удалили, заново не добавляем. */
    fun updateStudent(chatId: Long, userId: Long, change: (Student) -> Student): Boolean = tx { c ->
        val student = c.query("SELECT * FROM bot_students WHERE platform = ? AND chat_id = ? AND user_id = ? FOR UPDATE", platform, chatId, userId, map = ::student)
            .firstOrNull() ?: return@tx false
        val next = change(student)
        if (next != student) c.exec(
            "UPDATE bot_students SET name = ?, birthdate = ? WHERE platform = ? AND chat_id = ? AND user_id = ?",
            next.name, next.birthdate, platform, chatId, userId,
        )
        true
    }

    private fun student(rs: ResultSet) = Student(rs.getLong("user_id"), rs.getString("name"), rs.date("birthdate"))

    /** Ставит студента на место [position] (с единицы), остальных сдвигает. */
    fun moveStudent(chatId: Long, userId: Long, position: Int) = tx { c ->
        val list = c.students(chatId, lock = true).toMutableList()
        val student = list.firstOrNull { it.userId == userId } ?: return@tx
        list.remove(student)
        list.add((position - 1).coerceIn(0, list.size), student)
        list.forEachIndexed { i, s ->
            c.exec("UPDATE bot_students SET position = ? WHERE platform = ? AND chat_id = ? AND user_id = ?", i + 1, platform, chatId, s.userId)
        }
    }

    fun deleteStudent(chatId: Long, userId: Long): Boolean = tx { c ->
        c.exec("DELETE FROM bot_students WHERE platform = ? AND chat_id = ? AND user_id = ?", platform, chatId, userId) > 0
    }

    // ---- Переклички ----

    private fun rollcall(rs: ResultSet) = Rollcall(
        id = rs.getLong("id"),
        chatId = rs.getLong("chat_id"),
        threadId = rs.getLong("thread_id"),
        text = rs.getString("text"),
        lesson = rs.date("lesson_date")?.let { LessonRef(it, rs.getString("lesson_time"), rs.getString("lesson_subject")) },
        startedAt = rs.instant("started_at")!!,
        endsAt = rs.instant("ends_at"),
        finishedAt = rs.instant("finished_at"),
        messageId = rs.getString("message_id"),
        tagMessageId = rs.getString("tag_message_id"),
        resultChatId = rs.getLong("result_chat_id"),
        resultMessageId = rs.getString("result_message_id"),
    )

    /** Новая перекличка со студентами беседы; `null` – в этой теме уже идёт другая. */
    fun createRollcall(
        chatId: Long, threadId: Long, userId: Long, text: String, lesson: LessonRef?, now: Instant, endsAt: Instant?,
    ): Rollcall? = tx { c ->
        val created = c.query(
            "INSERT INTO rollcalls (platform, chat_id, thread_id, text, lesson_date, lesson_time, lesson_subject, started_at, ends_at, result_chat_id) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING RETURNING *",
            platform, chatId, threadId, text, lesson?.date, lesson?.time, lesson?.subject, now, endsAt, userId, map = ::rollcall,
        ).firstOrNull() ?: return@tx null
        c.exec(
            "INSERT INTO rollcall_answers (rollcall_id, user_id, name, position) " +
                "SELECT ?, user_id, name, position FROM bot_students WHERE platform = ? AND chat_id = ?",
            created.id, platform, chatId,
        )
        created
    }

    /** Пишем по мере отправки; [tagMessageId] – id всех сообщений с упоминаниями через пробел. */
    fun setMessages(id: Long, messageId: String?, tagMessageId: String?, resultMessageId: String?) = tx { c ->
        c.exec(
            "UPDATE rollcalls SET message_id = ?, tag_message_id = ?, result_message_id = ? WHERE id = ?",
            messageId, tagMessageId, resultMessageId, id,
        )
    }

    /**
     * Удаляет перекличку и той же транзакцией ставит её [messages] (беседа и сообщение) в очередь на удаление:
     * после остановки процесса их id взять уже неоткуда. false – кто-то уже ответил, перекличка остаётся.
     */
    fun deleteUnanswered(id: Long, messages: List<Pair<Long, String>>, now: Instant): Boolean = tx { c ->
        // Сначала блокировка: ответ, который сейчас пишется, следующий запрос уже увидит.
        c.query("SELECT 1 FROM rollcalls WHERE platform = ? AND id = ? FOR UPDATE", platform, id) { true }
        c.exec(
            "DELETE FROM rollcalls WHERE platform = ? AND id = ? " +
                "AND NOT EXISTS (SELECT 1 FROM rollcall_answers WHERE rollcall_id = ? AND answer IS NOT NULL)",
            platform, id, id,
        ) > 0 && messages.forEach { (chat, message) -> c.deleteLater(chat, message, now) }.let { true }
    }

    fun rollcall(id: Long): Rollcall? = tx { c ->
        c.query("SELECT * FROM rollcalls WHERE platform = ? AND id = ?", platform, id, map = ::rollcall).firstOrNull()
    }

    fun activeRollcall(chatId: Long, threadId: Long): Rollcall? = tx { c ->
        c.query(
            "SELECT * FROM rollcalls WHERE platform = ? AND chat_id = ? AND thread_id = ? AND finished_at IS NULL",
            platform, chatId, threadId, map = ::rollcall,
        ).firstOrNull()
    }

    fun activeRollcalls(): List<Rollcall> = tx { c ->
        c.query("SELECT * FROM rollcalls WHERE platform = ? AND finished_at IS NULL", platform, map = ::rollcall)
    }

    fun history(chatId: Long): List<RollcallSummary> = tx { c ->
        c.query(
            "SELECT r.*, count(*) FILTER (WHERE a.answer = 'HERE') AS here, count(a.user_id) AS total " +
                "FROM rollcalls r LEFT JOIN rollcall_answers a ON a.rollcall_id = r.id " +
                "WHERE r.platform = ? AND r.chat_id = ? GROUP BY r.id ORDER BY r.started_at DESC, r.id DESC",
            platform, chatId,
        ) { RollcallSummary(rollcall(it), it.getInt("here"), it.getInt("total")) }
    }

    fun entries(rollcallId: Long): List<Entry> = tx { c ->
        c.query("SELECT * FROM rollcall_answers WHERE rollcall_id = ? ORDER BY position, user_id", rollcallId) {
            Entry(it.getLong("user_id"), it.getString("name"), it.getString("answer")?.let(Answer::valueOf), it.getInt("clicks"))
        }
    }

    fun answer(rollcallId: Long, chatId: Long, userId: Long, answer: Answer, now: Instant, changeDelaySeconds: Long): AnswerResult = tx { c ->
        // FOR SHARE: пока ответ пишется, перекличку не завершат, и в итог он попадёт.
        val active = c.query(
            "SELECT 1 FROM rollcalls WHERE platform = ? AND id = ? AND chat_id = ? AND finished_at IS NULL FOR SHARE",
            platform, rollcallId, chatId,
        ) { true }.isNotEmpty()
        if (!active) return@tx AnswerResult.Inactive
        val (previous, answeredAt) = c.query(
            "SELECT answer, answered_at FROM rollcall_answers WHERE rollcall_id = ? AND user_id = ? FOR UPDATE", rollcallId, userId,
        ) { it.getString("answer")?.let(Answer::valueOf) to it.instant("answered_at") }.firstOrNull() ?: return@tx AnswerResult.NotStudent

        c.exec("UPDATE rollcall_answers SET clicks = clicks + 1 WHERE rollcall_id = ? AND user_id = ?", rollcallId, userId)
        if (previous == answer) return@tx AnswerResult.Same
        if (previous != null && answeredAt != null) {
            val passed = now.epochSeconds - answeredAt.epochSeconds
            if (passed < changeDelaySeconds) return@tx AnswerResult.Wait(changeDelaySeconds - passed)
        }
        c.exec(
            "UPDATE rollcall_answers SET answer = ?, answered_at = ? WHERE rollcall_id = ? AND user_id = ?",
            answer, now, rollcallId, userId,
        )
        AnswerResult.Saved(changed = previous != null)
    }

    /** true – завершил именно этот вызов: таймер, `.пв` и кнопка могут сработать одновременно. */
    fun finish(id: Long, now: Instant): Boolean = tx { c ->
        c.exec("UPDATE rollcalls SET finished_at = ? WHERE platform = ? AND id = ? AND finished_at IS NULL", now, platform, id) > 0
    }

    /** Завершённые, чьи сообщения ещё не убраны: Telegram не ответил или процесс перезапустился. */
    fun unclosedRollcalls(since: Instant): List<Long> = tx { c ->
        c.query("SELECT id FROM rollcalls WHERE platform = ? AND NOT closed AND finished_at >= ?", platform, since) { it.getLong("id") }
    }

    /** true – первым отметил именно этот вызов. */
    fun markClosed(id: Long): Boolean = tx { c ->
        c.exec("UPDATE rollcalls SET closed = true WHERE platform = ? AND id = ? AND NOT closed", platform, id) > 0
    }

    /** Объявление о завершении точно не ушло: следующий тик повторит. */
    fun unmarkClosed(id: Long) = tx { c ->
        c.exec("UPDATE rollcalls SET closed = false WHERE platform = ? AND id = ?", platform, id)
    }

    /** Напоминание за [minutes] минут точно не ушло: следующий тик повторит. */
    fun unmarkReminded(id: Long, minutes: Int) = tx { c ->
        c.exec("UPDATE rollcalls SET reminded = DEFAULT WHERE platform = ? AND id = ? AND reminded = ?", platform, id, minutes)
    }

    /** Привязывает перекличку к паре, если этого ещё не сделали. */
    fun setLesson(id: Long, lesson: LessonRef) = tx { c ->
        c.exec(
            "UPDATE rollcalls SET lesson_date = ?, lesson_time = ?, lesson_subject = ? WHERE platform = ? AND id = ? AND lesson_date IS NULL",
            lesson.date, lesson.time, lesson.subject, platform, id,
        )
    }

    /** true – о [minutes] минутах до конца ещё не напоминали; более ранние напоминания после этого не нужны. */
    fun markReminded(id: Long, minutes: Int): Boolean = tx { c ->
        c.exec("UPDATE rollcalls SET reminded = ? WHERE platform = ? AND id = ? AND finished_at IS NULL AND reminded > ?", minutes, platform, id, minutes) > 0
    }

    // ---- Отложенное и разовое ----

    fun deleteLater(chatId: Long, messageId: String, at: Instant) = tx { c -> c.deleteLater(chatId, messageId, at) }

    private fun Connection.deleteLater(chatId: Long, messageId: String, at: Instant) = exec(
        "INSERT INTO bot_deletions (platform, chat_id, message_id, delete_at) VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING",
        platform, chatId, messageId, at,
    )

    /** Сообщения, которые пора удалить. */
    fun dueDeletions(now: Instant): List<Pair<Long, String>> = tx { c ->
        c.query("SELECT chat_id, message_id FROM bot_deletions WHERE platform = ? AND delete_at <= ?", platform, now) {
            it.getLong("chat_id") to it.getString("message_id")
        }
    }

    fun forgetDeletion(chatId: Long, messageId: String) = tx { c ->
        c.exec("DELETE FROM bot_deletions WHERE platform = ? AND chat_id = ? AND message_id = ?", platform, chatId, messageId)
    }

    /** true – за [day] ещё не отправляли. */
    fun markSent(chatId: Long, kind: String, day: LocalDate): Boolean = tx { c ->
        c.exec("INSERT INTO bot_sent (platform, chat_id, kind, day) VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING", platform, chatId, kind, day) > 0
    }

    fun wasSent(chatId: Long, kind: String, day: LocalDate): Boolean = tx { c ->
        c.query("SELECT 1 FROM bot_sent WHERE platform = ? AND chat_id = ? AND kind = ? AND day = ?", platform, chatId, kind, day) { true }.isNotEmpty()
    }

    fun unmarkSent(chatId: Long, kind: String, day: LocalDate) = tx { c ->
        c.exec("DELETE FROM bot_sent WHERE platform = ? AND chat_id = ? AND kind = ? AND day = ?", platform, chatId, kind, day)
    }

    /**
     * Сроки хранения из политики конфиденциальности: переклички до [historyFrom] и беседы,
     * из которых бота убрали раньше [leftBefore], вместе со студентами и историей.
     */
    fun cleanup(historyFrom: Instant, leftBefore: Instant, sentBefore: LocalDate) = tx { c ->
        c.exec("DELETE FROM rollcalls WHERE platform = ? AND started_at < ?", platform, historyFrom)
        c.exec("DELETE FROM bot_chats WHERE platform = ? AND left_at < ?", platform, leftBefore)
        c.exec("DELETE FROM bot_sent WHERE platform = ? AND day < ?", platform, sentBefore)
    }
}
