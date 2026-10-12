package su.spyme.madieasy.data.parser

import su.spyme.madieasy.data.model.SpecialtyOption
import kotlin.test.Test
import kotlin.test.assertEquals

class GroupNameInfoTest {

    @Test
    fun `под одним кодом отдаются все программы`() {
        val specialties = listOf(
            SpecialtyOption(394, "Ст. 3++ - бУТП - Управление цифровыми транспортно-логи... (2303016)"),
            SpecialtyOption(496, "Ст. 3++ - бУТП - Организация перевозок, цифровизация и... (2303015)"),
            SpecialtyOption(498, "Ст. 3++ - бУТПс - Организация перевозок, цифровизация и... (2303014)"),
        )
        val info = GroupNameParser.parse("3бУТП 1")!!
        assertEquals(listOf(394, 496), info.pickSpecialties(specialties).map { it.id })
    }
}
