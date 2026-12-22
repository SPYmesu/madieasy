package su.spyme.madieasy.data.repository

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondOk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import su.spyme.madieasy.data.model.DayEvent
import su.spyme.madieasy.data.model.LessonNote
import su.spyme.madieasy.data.model.LessonPin
import su.spyme.madieasy.data.model.ScheduleSubject
import su.spyme.madieasy.data.network.MadiApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Форматы, в которых данные уже лежат на устройствах пользователей. Строки написаны
 * руками по моделям и по прошлым версиям (git log моделей и репозиториев): если тест
 * краснеет, обновление приложения перестанет читать чужие сохранения.
 */
class StoredFormatTest {

    private val prefix = "su.spyme.madieasy.data.model.ScheduleSubject"

    // ----- Заметки -----

    @Test
    fun noteCurrentFormat() = runBlocking {
        TestStore().use { store ->
            store.put(
                "lesson_notes",
                """[{"subject":"Электроника","dayOfWeek":3,"text":"сдать отчёт","updatedAt":1760000000000,"owner":"g:90487","date":"2026-10-07"}]""",
            )
            assertEquals(
                listOf(LessonNote("Электроника", 3, "сдать отчёт", 1760000000000, owner = "g:90487", date = "2026-10-07")),
                NoteRepository(store.dataStore).notesFlow.first(),
            )
        }
    }

    @Test
    fun noteFromBeforeOwnerAndDateIsClaimedByGroup() = runBlocking {
        TestStore().use { store ->
            // Версия 0.7.2: четыре поля, без владельца и даты.
            store.put("lesson_notes", """[{"subject":"Физика","dayOfWeek":2,"text":"x","updatedAt":5}]""")
            val repo = NoteRepository(store.dataStore)
            assertEquals(LessonNote("Физика", 2, "x", 5, owner = "", date = ""), repo.notesFlow.first().single())

            repo.claimLegacyNotes("g:9")

            assertEquals(LessonNote("Физика", 2, "x", 5, owner = "g:9", date = ""), repo.notesFlow.first().single())
        }
    }

    // ----- Пины -----

    @Test
    fun pinCurrentFormat() = runBlocking {
        TestStore().use { store ->
            store.put(
                "lesson_pins",
                """[{"weekStartEpochDays":100000,"dayOfWeekIso":4,"timeSlot":"10:45","pinnedSubject":"Физика","owner":"t:7"}]""",
            )
            assertEquals(
                listOf(LessonPin(100000, 4, "10:45", "Физика", "t:7")),
                PinRepository(store.dataStore).pinsFlow.first(),
            )
        }
    }

    @Test
    fun pinFromBeforeOwnerIsClaimedByGroup() = runBlocking {
        TestStore().use { store ->
            store.put(
                "lesson_pins",
                """[{"weekStartEpochDays":100000,"dayOfWeekIso":1,"timeSlot":"09:00","pinnedSubject":"Химия"}]""",
            )
            val repo = PinRepository(store.dataStore)
            assertEquals(LessonPin(100000, 1, "09:00", "Химия", owner = ""), repo.pinsFlow.first().single())

            repo.claimLegacyPins("g:9")

            assertEquals(LessonPin(100000, 1, "09:00", "Химия", owner = "g:9"), repo.pinsFlow.first().single())
        }
    }

    @Test
    fun pinSurvivesSemesterForRotation() = runBlocking {
        TestStore().use { store ->
            // Понедельник 5 апреля 2027: весенний семестр идёт с недели 1 февраля.
            val week = LocalDate(2027, 4, 5).toEpochDays()
            val repo = PinRepository(store.dataStore) { LocalDate(2027, 4, 7) }
            repo.pinLesson(LessonPin(week - 21, 1, "10:00", "Три недели назад", "g:1"))
            repo.pinLesson(LessonPin(week - 70, 1, "08:15", "Прошлый семестр", "g:1"))
            repo.pinLesson(LessonPin(week, 1, "12:00", "Сейчас", "g:1"))

            assertEquals(listOf("10:00", "12:00"), repo.pinsFlow.first().map { it.timeSlot })
        }
    }

    @Test
    fun recordsFollowGroupToNewId() = runBlocking {
        TestStore().use { store ->
            val notes = NoteRepository(store.dataStore)
            val pins = PinRepository(store.dataStore) { LocalDate(2026, 10, 19) }
            val repo = subjectRepo(store)
            val event = DayEvent(id = 5, owner = "g:1", date = "2026-10-20", time = "12:00", text = "Было")
            repo.saveSelectedSubject(ScheduleSubject.FullTimeGroup(1, "1бИТС1"))
            notes.saveEvent(event)
            notes.saveNote(LessonNote("Химия", 1, "сдать", 0L, "g:1"), null)
            pins.pinLesson(LessonPin(LocalDate(2026, 10, 19).toEpochDays(), 1, "10:00", "Химия", "g:1"))

            repo.saveSelectedSubject(ScheduleSubject.FullTimeGroup(9, "1бИТС1"))
            // Правка из диалога, открытого до смены id.
            notes.saveEvent(event.copy(text = "Стало"))

            assertEquals(listOf("g:9" to "Стало"), notes.eventsFlow.first().map { it.owner to it.text })
            assertEquals(listOf("g:9"), notes.notesFlow.first().map { it.owner })
            assertEquals(listOf("g:9"), pins.pinsFlow.first().map { it.owner })

            // Экран ещё показывает прежний id, а записи уже у нового: правка заменяет их, а не ложится рядом.
            val screen = ScheduleSubject.FullTimeGroup(1, "1бИТС1")
            val note = LessonNote("Химия", 1, "сдано", 0L, "g:1")
            notes.saveNote(note, note, screen)
            notes.saveEvent(event.copy(id = 6), screen)
            assertEquals(listOf("g:9" to "сдано"), notes.notesFlow.first().map { it.owner to it.text })
            assertEquals(listOf("g:9", "g:9"), notes.eventsFlow.first().map { it.owner })
            pins.unpinLesson(LocalDate(2026, 10, 19).toEpochDays(), 1, "10:00", "g:1", screen)
            assertEquals(emptyList(), pins.pinsFlow.first())

            // Другая группа своих записей не получает.
            repo.saveSelectedSubject(ScheduleSubject.FullTimeGroup(2, "2бИТС1"))
            assertEquals(listOf("g:9"), notes.notesFlow.first().map { it.owner })
        }
    }

    @Test
    fun pinCutoffFollowsSemesters() {
        fun cutoff(y: Int, m: Int, d: Int) = LocalDate.fromEpochDays(PinRepository.pinCutoff(LocalDate(y, m, d)))
        assertEquals(LocalDate(2026, 8, 31), cutoff(2026, 12, 23))
        assertEquals(LocalDate(2026, 8, 31), cutoff(2027, 1, 20))
        assertEquals(LocalDate(2027, 2, 1), cutoff(2027, 6, 1))
        // Первая неделя семестра: прошлая неделя ещё нужна.
        assertEquals(LocalDate(2026, 8, 24), cutoff(2026, 9, 1))
    }

    @Test
    fun unpinRemovesOlderPinsOfSameWeekType() = runBlocking {
        TestStore().use { store ->
            val week = LocalDate(2026, 10, 19).toEpochDays()
            val repo = PinRepository(store.dataStore) { LocalDate(2026, 10, 19) }
            for (w in listOf(week - 14, week - 7, week)) repo.pinLesson(LessonPin(w, 1, "10:00", "Химия", "g:1"))

            repo.unpinLesson(week, 1, "10:00", "g:1")

            assertEquals(listOf(week - 7), repo.pinsFlow.first().map { it.weekStartEpochDays })
        }
    }

    // ----- Избранные преподаватели -----

    @Test
    fun favouritesCurrentFormatKeepsAllSubjectFields() = runBlocking {
        TestStore().use { store ->
            store.put(
                "favorite_teachers",
                """[{"displayName":"Аббасов Эльшан Магеррам оглы","fullTimeId":3,"fullTimeName":"Аббасов Э.М.",""" +
                    """"extramuralKey":"Аббасов Эльшан Магеррам оглы (Кафедра)"},""" +
                    """{"displayName":"Только заочный","extramuralKey":"Только заочный (Кафедра)"}]""",
            )
            assertEquals(
                listOf(
                    ScheduleSubject.Teacher(
                        "Аббасов Эльшан Магеррам оглы", 3, "Аббасов Э.М.", "Аббасов Эльшан Магеррам оглы (Кафедра)",
                    ),
                    ScheduleSubject.Teacher("Только заочный", extramuralKey = "Только заочный (Кафедра)"),
                ),
                FavoriteTeacherRepository(store.dataStore).favoritesFlow.first(),
            )
        }
    }

    @Test
    fun favouritesOldIdNameFormatIsMigratedAndRewrittenInNewFormat() = runBlocking {
        TestStore().use { store ->
            // Версия 0.7.2: просто список очных преподавателей.
            store.put("favorite_teachers", """[{"id":3,"name":"Аббасов Э.М."}]""")
            val repo = FavoriteTeacherRepository(store.dataStore)
            val migrated = ScheduleSubject.Teacher("Аббасов Э.М.", fullTimeId = 3, fullTimeName = "Аббасов Э.М.")
            assertEquals(listOf(migrated), repo.favoritesFlow.first())

            repo.addFavorite(ScheduleSubject.Teacher("Фурсов С.Б.", fullTimeId = 7, fullTimeName = "Фурсов С.Б."))

            assertEquals(
                Json.parseToJsonElement(
                    """[{"displayName":"Аббасов Э.М.","fullTimeId":3,"fullTimeName":"Аббасов Э.М."},""" +
                        """{"displayName":"Фурсов С.Б.","fullTimeId":7,"fullTimeName":"Фурсов С.Б."}]""",
                ),
                Json.parseToJsonElement(store.raw("favorite_teachers")!!),
            )
        }
    }

    // ----- Выбранный субъект расписания -----

    private fun subjectRepo(store: TestStore) =
        ScheduleRepository(MadiApi(HttpClient(MockEngine { respondOk("") })), store.dataStore)

    @Test
    fun everySubjectSubtypeDecodesFromItsStoredForm() = runBlocking {
        val cases = mapOf(
            """{"type":"$prefix.FullTimeGroup","id":90487,"name":"2бИВТ2"}"""
                to ScheduleSubject.FullTimeGroup(90487, "2бИВТ2"),
            """{"type":"$prefix.ExtramuralGroup","name":"1зБАК"}"""
                to ScheduleSubject.ExtramuralGroup("1зБАК"),
            """{"type":"$prefix.Teacher","displayName":"Аббасов Эльшан Магеррам оглы","fullTimeId":3,""" +
                """"fullTimeName":"Аббасов Э.М.","extramuralKey":"Аббасов Эльшан Магеррам оглы (Кафедра)"}"""
                to ScheduleSubject.Teacher(
                    "Аббасов Эльшан Магеррам оглы", 3, "Аббасов Э.М.", "Аббасов Эльшан Магеррам оглы (Кафедра)",
                ),
            // Необязательные поля преподавателя в записи могут отсутствовать.
            """{"type":"$prefix.Teacher","displayName":"Только заочный"}"""
                to ScheduleSubject.Teacher("Только заочный"),
        )
        for ((stored, expected) in cases) {
            TestStore().use { store ->
                store.put("selected_subject", stored)
                assertEquals(expected, subjectRepo(store).getSelectedSubject(), stored)
            }
        }
    }

    @Test
    fun everySubjectSubtypeIsWrittenInStoredForm() = runBlocking {
        val cases = mapOf(
            ScheduleSubject.FullTimeGroup(90487, "2бИВТ2")
                to """{"type":"$prefix.FullTimeGroup","id":90487,"name":"2бИВТ2"}""",
            ScheduleSubject.ExtramuralGroup("1зБАК")
                to """{"type":"$prefix.ExtramuralGroup","name":"1зБАК"}""",
            ScheduleSubject.Teacher("Аббасов Э.М.", 3, "Аббасов Э.М.")
                to """{"type":"$prefix.Teacher","displayName":"Аббасов Э.М.","fullTimeId":3,"fullTimeName":"Аббасов Э.М."}""",
        )
        for ((subject, expected) in cases) {
            TestStore().use { store ->
                subjectRepo(store).saveSelectedSubject(subject)
                assertEquals(Json.parseToJsonElement(expected), Json.parseToJsonElement(store.raw("selected_subject")!!))
            }
        }
    }

    @Test
    fun legacyFullTimeGroupKeysMigrateToSubject() = runBlocking {
        TestStore().use { store ->
            store.dataStore.edit {
                it[intPreferencesKey("selected_group_id")] = 90487
                it[stringPreferencesKey("selected_group_name")] = "2бИВТ2"
            }
            assertEquals(ScheduleSubject.FullTimeGroup(90487, "2бИВТ2"), subjectRepo(store).getSelectedSubject())
        }
    }

    @Test
    fun legacyExtramuralKeysMigrateToSubject() = runBlocking {
        TestStore().use { store ->
            store.dataStore.edit {
                it[stringPreferencesKey("education_form")] = "extramural"
                it[stringPreferencesKey("zaoch_group")] = "1зБАК"
                // Очная группа от прошлого выбора заочный режим не отменяет.
                it[intPreferencesKey("selected_group_id")] = 90487
                it[stringPreferencesKey("selected_group_name")] = "2бИВТ2"
            }
            assertEquals(ScheduleSubject.ExtramuralGroup("1зБАК"), subjectRepo(store).getSelectedSubject())
        }
    }

    @Test
    fun legacyFullTimeFormWithStaleExtramuralGroupStaysFullTime() = runBlocking {
        TestStore().use { store ->
            store.dataStore.edit {
                it[stringPreferencesKey("education_form")] = "fulltime"
                it[stringPreferencesKey("zaoch_group")] = "1зБАК"
                it[intPreferencesKey("selected_group_id")] = 90487
                it[stringPreferencesKey("selected_group_name")] = "2бИВТ2"
            }
            assertEquals(ScheduleSubject.FullTimeGroup(90487, "2бИВТ2"), subjectRepo(store).getSelectedSubject())
        }
    }

    @Test
    fun noSubjectWhenNothingIsStored() = runBlocking {
        TestStore().use { store ->
            assertNull(subjectRepo(store).getSelectedSubject())
        }
    }
}
