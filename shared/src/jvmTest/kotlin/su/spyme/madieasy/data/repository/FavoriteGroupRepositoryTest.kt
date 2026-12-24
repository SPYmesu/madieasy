package su.spyme.madieasy.data.repository

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class FavoriteGroupRepositoryTest {

    @Test
    fun toggleAddsAndRemovesOnlyThatGroup() = runBlocking {
        TestStore().use { store ->
            val repo = FavoriteGroupRepository(store.dataStore)
            assertEquals(emptySet(), repo.favoritesFlow.first())
            repo.toggle("1бИС1")
            repo.toggle("2бИС1")
            repo.toggle("1бИС1")
            // Новый экземпляр: выбор лежит в хранилище, а не в памяти.
            assertEquals(setOf("2бИС1"), FavoriteGroupRepository(store.dataStore).favoritesFlow.first())
        }
    }
}
