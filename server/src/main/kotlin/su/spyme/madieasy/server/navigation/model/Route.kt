package su.spyme.madieasy.server.navigation.model

import kotlinx.serialization.Serializable

/**
 * Ответ `/api/navigation/route`.
 *
 * `polylineByFloor` — словарь ключей `"<building>:<floor>"` (или
 * `"campus"` для участков через двор) в массив точек `[x, y]` в
 * условных координатах SVG-плана. Фронт по нему рисует ломаную поверх
 * соответствующего этажа.
 *
 * `vertical` — чем маршрут меняет этаж: `elevator`, если хоть раз едет
 * на лифте, `stairs` — если только лестницами, `null` — этаж не меняется.
 * `alternative` — тот же маршрут другим способом (без лифта или без
 * лестниц), если такой есть; у него самого `alternative` всегда `null`.
 * При повторном посещении слоя `polylineSegmentsByFloor` содержит
 * все его части, которые фронт рисует отдельными ломаными.
 */
@Serializable
data class RouteResponse(
    val from: NavRoom,
    val to: NavRoom,
    val totalMeters: Int,
    val etaMinutes: Int,
    val steps: List<Step>,
    val polylineByFloor: Map<String, List<List<Double>>>,
    /** Отдельные посещения одного слоя; каждый массив рисуется самостоятельной линией. */
    val polylineSegmentsByFloor: Map<String, List<List<List<Double>>>> = emptyMap(),
    val etaSeconds: Int,
    val vertical: String? = null,
    val alternative: RouteResponse? = null,
)

/**
 * Один шаг маршрута. Поля сильно разные для разных `kind`, поэтому
 * почти все опциональные — клиент смотрит на `kind` и читает только
 * нужное.
 *
 * Возможные значения `kind`:
 * - `start`    — точка старта (поля: `node`, `building`, `floor`)
 * - `walk`     — отрезок по коридору или улице (поля: `to`, `building`,
 *                `floor`, `lengthM`, `outdoor`)
 * - `stairs`   — переход по лестнице между этажами (поля: `node`,
 *                `building`, `fromFloor`, `toFloor`, `direction`)
 * - `elevator` — то же на лифте
 * - `arrive`   — точка прибытия (поля: `node`)
 */
@Serializable
data class Step(
    val kind: String,
    val node: String? = null,
    val to: String? = null,
    val building: String? = null,
    val floor: Int? = null,
    val fromFloor: Int? = null,
    val toFloor: Int? = null,
    val direction: String? = null,
    val lengthM: Double? = null,
    val outdoor: Boolean? = null,
)

/**
 * Тело ошибки для `/api/navigation/route`. Возвращается с
 * HTTP-кодом 400 (`invalid_room`) или 404 (`no_path`).
 */
@Serializable
data class RouteError(
    val code: String,
    val unresolved: String? = null,
    val input: String? = null,
)
