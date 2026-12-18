package su.spyme.madieasy.server.navigation.model

import kotlinx.serialization.Serializable

/** Ответ `/api/navigation/room` — карточка кабинета: сам кабинет и кафедры в нём. */
@Serializable
data class RoomInfo(
    val room: NavRoom,
    /** Как кабинет пишут в расписании («акт.з.» у актового зала) — по ним клиент ищет занятость. */
    val names: List<String> = emptyList(),
    val departments: List<Department> = emptyList(),
)

/**
 * Кафедра из `nav-data/rooms-info.json` (собран с madi.ru). К кабинетам
 * привязывается по [rooms] — номерам, как их пишет расписание («361», «205л»).
 */
@Serializable
data class Department(
    val title: String,
    val institute: String = "",
    val about: String = "",
    val url: String = "",
    val rooms: List<String> = emptyList(),
    val phones: List<String> = emptyList(),
    val emails: List<String> = emptyList(),
    val people: List<Person> = emptyList(),
)

@Serializable
data class Person(
    val name: String,
    val role: String = "",
    /** Личный кабинет, как его пишут в расписании («254», «389а»). */
    val room: String = "",
)

/** Полезная точка для значка на плане; координаты — в `viewBox` плана этажа. */
@Serializable
data class PoiPoint(
    val id: String,
    val category: String,
    val displayName: String,
    val building: String,
    val floor: Int,
    val x: Double,
    val y: Double,
)
