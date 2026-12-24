package su.spyme.madieasy.server.notifications

import kotlinx.datetime.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import su.spyme.madieasy.data.model.CalendarSelection
import su.spyme.madieasy.data.model.Group
import su.spyme.madieasy.data.model.NotificationSettings
import java.sql.Connection
import java.sql.DriverManager
import java.util.Properties

/**
 * Что пользователь Telegram включил: те же настройки, что у уведомлений
 * мобилки, его очная группа и учебный график (праздники и каникулы).
 */
@Serializable
data class NotificationState(
    val settings: NotificationSettings,
    val group: Group,
    val calendar: CalendarSelection? = null,
)

/** Чьи пары и по какому графику: это приложение переносит само, без участия пользователя. */
@Serializable
data class NotificationTarget(val group: Group, val calendar: CalendarSelection?)

/**
 * Настройки уведомлений в Postgres у единственного экземпляра с ботом.
 * Состояние пользователя — одна jsonb-строка; повторы отсекает первичный
 * ключ в `notifications_sent`. Схему сервер создаёт сам при старте.
 */
// Соединение на каждый вызов – запросов единицы в минуту; пул, если их станет сотни в секунду
// open — чтобы рассылку можно было проверить на хранилище в памяти, без Postgres
open class NotificationStore(private val url: String, user: String, password: String) {

    private val json = Json { ignoreUnknownKeys = true }

    // Таймауты драйвера по умолчанию бесконечные: зависший Postgres молча остановил
    // бы цикл рассылки, runCatching вокруг тика такое не ловит.
    private val props = Properties().apply {
        setProperty("user", user)
        setProperty("password", password)
        setProperty("connectTimeout", "5")
        setProperty("socketTimeout", "30")
    }

    private fun <T> db(block: (Connection) -> T): T = DriverManager.getConnection(url, props).use(block)

    fun migrate() = db { c ->
        c.createStatement().use {
            it.execute(
                """
                CREATE TABLE IF NOT EXISTS notification_users (
                    tg_user_id BIGINT PRIMARY KEY,
                    state      JSONB NOT NULL,
                    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
                );
                CREATE TABLE IF NOT EXISTS notifications_sent (
                    tg_user_id    BIGINT NOT NULL REFERENCES notification_users(tg_user_id) ON DELETE CASCADE,
                    occurrence_id TEXT NOT NULL,
                    sent_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
                    PRIMARY KEY (tg_user_id, occurrence_id)
                );
                CREATE INDEX IF NOT EXISTS notifications_sent_at ON notifications_sent (sent_at);
                """.trimIndent()
            )
        }
    }

    open fun get(userId: Long): NotificationState? = db { c ->
        c.prepareStatement("SELECT state FROM notification_users WHERE tg_user_id = ?").use { st ->
            st.setLong(1, userId)
            st.executeQuery().use { rs -> if (rs.next()) json.decodeFromString<NotificationState>(rs.getString(1)) else null }
        }
    }

    open fun put(userId: Long, state: NotificationState) = db { c ->
        c.prepareStatement(
            """
            INSERT INTO notification_users (tg_user_id, state) VALUES (?, ?::jsonb)
            ON CONFLICT (tg_user_id) DO UPDATE SET state = EXCLUDED.state, updated_at = now()
            """.trimIndent()
        ).use { st ->
            st.setLong(1, userId)
            st.setString(2, json.encodeToString(NotificationState.serializer(), state))
            st.executeUpdate()
        }
    }

    /**
     * Меняет только группу и только если она всё ещё [old]: не затирает настройки
     * и группу, которые пользователь поменял за время тика. Имя сверяется вместе с id:
     * пользователь мог выбрать как раз ту группу, которой этот id отдали.
     */
    // updated_at не трогаем: по нему [deleteUnchanged] узнаёт правку самого пользователя.
    open fun updateGroup(userId: Long, old: Group, group: Group) = db { c ->
        c.prepareStatement(
            "UPDATE notification_users SET state = jsonb_set(state, '{group}', ?::jsonb) " +
                "WHERE tg_user_id = ? AND (state->'group'->>'id')::int = ? AND state->'group'->>'name' = ?"
        ).use { st ->
            st.setString(1, json.encodeToString(Group.serializer(), group))
            st.setLong(2, userId)
            st.setInt(3, old.id)
            st.setString(4, old.name)
            st.executeUpdate()
        }
    }

    /** Меняет группу и график включённой подписки. Выключенную не создаёт и сами настройки не трогает. */
    open fun updateTarget(userId: Long, target: NotificationTarget) = db { c ->
        c.prepareStatement("UPDATE notification_users SET state = state || ?::jsonb, updated_at = now() WHERE tg_user_id = ?").use { st ->
            st.setString(1, json.encodeToString(NotificationTarget.serializer(), target))
            st.setLong(2, userId)
            st.executeUpdate()
        }
    }

    open fun delete(userId: Long) = db { c ->
        c.prepareStatement("DELETE FROM notification_users WHERE tg_user_id = ?").use { st ->
            st.setLong(1, userId)
            st.executeUpdate()
        }
    }

    /** Удаляет, только если запись не меняли с [since]: подписку могли включить заново. */
    open fun deleteUnchanged(userId: Long, since: Instant) = db { c ->
        c.prepareStatement("DELETE FROM notification_users WHERE tg_user_id = ? AND updated_at < ?").use { st ->
            st.setLong(1, userId)
            st.setTimestamp(2, java.sql.Timestamp(since.toEpochMilliseconds()))
            st.executeUpdate()
        }
    }

    open fun all(): List<Pair<Long, NotificationState>> = db { c ->
        c.createStatement().use { st ->
            st.executeQuery("SELECT tg_user_id, state FROM notification_users").use { rs ->
                buildList {
                    while (rs.next()) {
                        runCatching { json.decodeFromString<NotificationState>(rs.getString(2)) }
                            .onSuccess { add(rs.getLong(1) to it) }
                    }
                }
            }
        }
    }

    /** true — записали впервые и уведомление можно слать; false — уже отправлено. */
    open fun markSent(userId: Long, occurrenceId: String): Boolean = db { c ->
        c.prepareStatement(
            "INSERT INTO notifications_sent (tg_user_id, occurrence_id) VALUES (?, ?) ON CONFLICT DO NOTHING"
        ).use { st ->
            st.setLong(1, userId)
            st.setString(2, occurrenceId)
            st.executeUpdate() == 1
        }
    }

    /** Снимает отметку [markSent]: Telegram уведомление не принял, следующий тик в окне повторит отправку. */
    open fun unmarkSent(userId: Long, occurrenceId: String) = db { c ->
        c.prepareStatement("DELETE FROM notifications_sent WHERE tg_user_id = ? AND occurrence_id = ?").use { st ->
            st.setLong(1, userId)
            st.setString(2, occurrenceId)
            st.executeUpdate()
        }
        Unit
    }

    /** Отметки старше недели: окно рассылки — минута, дольше их хранить незачем. */
    open fun cleanupSent() = db { c ->
        c.createStatement().use { it.executeUpdate("DELETE FROM notifications_sent WHERE sent_at < now() - interval '7 days'") }
    }
}
