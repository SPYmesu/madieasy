package su.spyme.madieasy.data.export

/**
 * Генератор QR-кодов (ISO/IEC 18004) без внешних зависимостей.
 *
 * Сознательные ограничения, чтобы не тащить всю спецификацию:
 *  - **уровень коррекции только H** (30%). Его требует фирменное оформление: логотип в центре
 *    перекрывает часть модулей, и без максимальной коррекции код перестаёт читаться. Фиксация
 *    уровня убирает 3/4 таблиц блоков — самой объёмной и ошибкоопасной части спецификации;
 *  - **только байтовый режим**. Мы кодируем URL, а alphanumeric-режим не покрывает ни нижний
 *    регистр, ни `?`, `&`, `=` — то есть для наших ссылок он неприменим в принципе.
 *
 * Версии поддерживаются все (1..40): при фиксированном H это всего два массива по 40 чисел,
 * остальное считается формулами.
 *
 * Корректность проверяется в `QrEncoderTest` побитовым сравнением с эталонными матрицами.
 */
object QrEncoder {

    /** Предел байтового режима при ECC=H и версии 40. */
    const val MAX_BYTES: Int = 1273

    /** Кодирует [text] (UTF-8) в матрицу QR минимально достаточной версии. */
    fun encode(text: String): QrMatrix = encode(text, forcedMask = null)

    /**
     * Тот же [encode], но с явно заданной маской 0..7 вместо выбора по штрафам.
     * Нужен тестам: он позволяет сверять маскирование отдельно от штрафной эвристики.
     */
    internal fun encode(text: String, forcedMask: Int?): QrMatrix {
        require(forcedMask == null || forcedMask in 0..7) { "маска вне диапазона 0..7: $forcedMask" }

        val data = text.encodeToByteArray()
        require(data.size <= MAX_BYTES) {
            "слишком длинные данные: ${data.size} байт, максимум $MAX_BYTES при ECC=H"
        }

        val version = chooseVersion(data.size)
        val codewords = buildCodewords(data, version)
        val builder = Builder(version)
        builder.drawFunctionPatterns()
        builder.drawCodewords(addEccAndInterleave(codewords, version))
        val mask = forcedMask ?: builder.chooseBestMask()
        builder.applyMask(mask)
        builder.drawFormatBits(mask)
        return builder.toMatrix()
    }

    // --- Выбор версии и подготовка данных ---------------------------------------------------

    /** Число бит в счётчике символов байтового режима: до 9-й версии — 8 бит, дальше 16. */
    private fun charCountBits(version: Int): Int = if (version <= 9) 8 else 16

    private fun chooseVersion(dataLen: Int): Int {
        for (version in 1..40) {
            val capacityBits = numDataCodewords(version) * 8
            val neededBits = 4 + charCountBits(version) + dataLen * 8
            if (neededBits <= capacityBits) return version
        }
        throw IllegalArgumentException("данные не помещаются даже в версию 40: $dataLen байт")
    }

    /**
     * Битовый поток по спецификации: индикатор режима `0100`, счётчик символов, сами байты,
     * терминатор, выравнивание до целого числа кодовых слов и добивка `0xEC`/`0x11` по кругу.
     */
    private fun buildCodewords(data: ByteArray, version: Int): ByteArray {
        val capacityBits = numDataCodewords(version) * 8
        val bits = BitBuffer()
        bits.append(0b0100, 4)
        bits.append(data.size, charCountBits(version))
        for (byte in data) bits.append(byte.toInt() and 0xFF, 8)

        bits.append(0, minOf(4, capacityBits - bits.size))
        bits.append(0, (8 - bits.size % 8) % 8)

        var pad = 0xEC
        while (bits.size < capacityBits) {
            bits.append(pad, 8)
            pad = pad xor (0xEC xor 0x11)
        }
        return bits.toByteArray()
    }

    // --- Коды Рида — Соломона над GF(256) ---------------------------------------------------

    /**
     * Умножение в GF(256) по примитивному полиному 0x11D. Считаем «в лоб», без таблиц
     * логарифмов: вызовов немного, а кода — вчетверо меньше.
     */
    private fun gfMultiply(x: Int, y: Int): Int {
        var z = 0
        for (i in 7 downTo 0) {
            z = (z shl 1) xor ((z ushr 7) * 0x11D)
            z = z xor (((y ushr i) and 1) * x)
        }
        return z and 0xFF
    }

    /** Коэффициенты порождающего многочлена степени [degree] (старший, равный 1, опущен). */
    private fun rsDivisor(degree: Int): ByteArray {
        val result = ByteArray(degree)
        result[degree - 1] = 1
        var root = 1
        repeat(degree) {
            for (i in 0 until degree) {
                result[i] = gfMultiply(result[i].toInt() and 0xFF, root).toByte()
                if (i + 1 < degree) result[i] = (result[i].toInt() xor result[i + 1].toInt()).toByte()
            }
            root = gfMultiply(root, 0x02)
        }
        return result
    }

    /** Остаток от деления [data] на [divisor] — это и есть байты коррекции. */
    private fun rsRemainder(data: ByteArray, divisor: ByteArray): ByteArray {
        val result = ByteArray(divisor.size)
        for (byte in data) {
            val factor = (byte.toInt() xor result[0].toInt()) and 0xFF
            for (i in 0 until result.size - 1) result[i] = result[i + 1]
            result[result.size - 1] = 0
            for (i in result.indices) {
                result[i] = (result[i].toInt() xor gfMultiply(divisor[i].toInt() and 0xFF, factor)).toByte()
            }
        }
        return result
    }

    /**
     * Режет данные на блоки, дописывает каждому байты коррекции и перемежает всё «по столбцам»,
     * как требует спецификация. Коротких блоков — [numShortBlocks], у них на один байт данных
     * меньше; при перемежении эта «дырка» пропускается.
     */
    private fun addEccAndInterleave(data: ByteArray, version: Int): ByteArray {
        val numBlocks = NUM_BLOCKS_H[version]
        val blockEccLen = ECC_CODEWORDS_PER_BLOCK_H[version]
        val rawCodewords = numRawDataModules(version) / 8
        val numShortBlocks = numBlocks - rawCodewords % numBlocks
        val shortBlockLen = rawCodewords / numBlocks

        val divisor = rsDivisor(blockEccLen)
        val blocks = ArrayList<ByteArray>(numBlocks)
        var offset = 0
        for (i in 0 until numBlocks) {
            val datLen = shortBlockLen - blockEccLen + (if (i < numShortBlocks) 0 else 1)
            val dat = data.copyOfRange(offset, offset + datLen)
            offset += datLen
            // Все блоки держим одной длины; у коротких последний байт данных остаётся дыркой.
            val block = ByteArray(shortBlockLen + 1)
            dat.copyInto(block)
            rsRemainder(dat, divisor).copyInto(block, block.size - blockEccLen)
            blocks.add(block)
        }

        val result = ByteArray(rawCodewords)
        var idx = 0
        for (i in 0 until blocks[0].size) {
            for (j in blocks.indices) {
                if (i == shortBlockLen - blockEccLen && j < numShortBlocks) continue // дырка
                result[idx++] = blocks[j][i]
            }
        }
        return result
    }

    // --- Ёмкости ----------------------------------------------------------------------------

    /** Число модулей под данные (без функциональных узоров), по формуле из спецификации. */
    private fun numRawDataModules(version: Int): Int {
        var result = (16 * version + 128) * version + 64
        if (version >= 2) {
            val numAlign = version / 7 + 2
            result -= (25 * numAlign - 10) * numAlign - 55
            if (version >= 7) result -= 36
        }
        return result
    }

    private fun numDataCodewords(version: Int): Int =
        numRawDataModules(version) / 8 - ECC_CODEWORDS_PER_BLOCK_H[version] * NUM_BLOCKS_H[version]

    // Индекс — версия (1..40), нулевой элемент — заглушка. Только для ECC=H.
    private val ECC_CODEWORDS_PER_BLOCK_H = intArrayOf(
        -1, 17, 28, 22, 16, 22, 28, 26, 26, 24, 28, 24, 28, 22, 24, 24, 30, 28, 28, 26, 28,
        30, 24, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30, 30,
    )

    private val NUM_BLOCKS_H = intArrayOf(
        -1, 1, 1, 2, 4, 4, 4, 5, 6, 8, 8, 11, 11, 16, 16, 18, 16, 19, 21, 25, 25,
        25, 34, 30, 32, 35, 37, 40, 42, 45, 48, 51, 54, 57, 60, 63, 66, 70, 74, 77, 81,
    )

    // --- Рисование --------------------------------------------------------------------------

    /**
     * Изменяемое полотно на время сборки. Держит два слоя: сами модули и отметку «это
     * функциональный модуль» — маскирование и раскладка данных обходят такие клетки стороной.
     */
    private class Builder(val version: Int) {
        val size = version * 4 + 17
        val modules = BooleanArray(size * size)
        val functions = BooleanArray(size * size)

        fun setFunction(x: Int, y: Int, dark: Boolean) {
            if (x !in 0 until size || y !in 0 until size) return
            modules[y * size + x] = dark
            functions[y * size + x] = true
        }

        fun drawFunctionPatterns() {
            for (i in 0 until size) {
                setFunction(6, i, i % 2 == 0)
                setFunction(i, 6, i % 2 == 0)
            }
            // «Глаза» вместе с белыми сепараторами вокруг них.
            drawFinder(3, 3)
            drawFinder(size - 4, 3)
            drawFinder(3, size - 4)

            val align = alignmentPositions()
            for (i in align.indices) {
                for (j in align.indices) {
                    // Три угла заняты «глазами».
                    val corner = (i == 0 && j == 0) ||
                        (i == 0 && j == align.size - 1) ||
                        (i == align.size - 1 && j == 0)
                    if (!corner) drawAlignment(align[i], align[j])
                }
            }

            // Резервируем места под формат и версию: маска ещё не выбрана, значения перепишем позже.
            drawFormatBits(0)
            drawVersionBits()
        }

        private fun drawFinder(cx: Int, cy: Int) {
            for (dy in -4..4) {
                for (dx in -4..4) {
                    val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                    setFunction(cx + dx, cy + dy, dist != 2 && dist != 4)
                }
            }
        }

        private fun drawAlignment(cx: Int, cy: Int) {
            for (dy in -2..2) {
                for (dx in -2..2) {
                    setFunction(cx + dx, cy + dy, maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) != 1)
                }
            }
        }

        /** Центры выравнивающих узоров: первый на 6, последний на size-7, остальные — равным шагом. */
        private fun alignmentPositions(): IntArray {
            if (version == 1) return IntArray(0)
            val count = version / 7 + 2
            val step = if (version == 32) 26 else (version * 4 + count * 2 + 1) / (count * 2 - 2) * 2
            val result = IntArray(count)
            result[0] = 6
            var pos = size - 7
            for (i in count - 1 downTo 1) {
                result[i] = pos
                pos -= step
            }
            return result
        }

        /** 15 бит формата: уровень коррекции + маска, защищённые кодом БЧХ(15,5). Пишутся дважды. */
        fun drawFormatBits(mask: Int) {
            val data = (ECC_FORMAT_BITS_H shl 3) or mask
            var rem = data
            repeat(10) { rem = (rem shl 1) xor ((rem ushr 9) * 0x537) }
            val bits = ((data shl 10) or rem) xor 0x5412

            for (i in 0..5) setFunction(8, i, bitAt(bits, i))
            setFunction(8, 7, bitAt(bits, 6))
            setFunction(8, 8, bitAt(bits, 7))
            setFunction(7, 8, bitAt(bits, 8))
            for (i in 9..14) setFunction(14 - i, 8, bitAt(bits, i))

            for (i in 0..7) setFunction(size - 1 - i, 8, bitAt(bits, i))
            for (i in 8..14) setFunction(8, size - 15 + i, bitAt(bits, i))
            setFunction(8, size - 8, true) // всегда тёмный модуль
        }

        /** 18 бит версии (БЧХ(18,6)) — только начиная с 7-й версии. */
        private fun drawVersionBits() {
            if (version < 7) return
            var rem = version
            repeat(12) { rem = (rem shl 1) xor ((rem ushr 11) * 0x1F25) }
            val bits = (version shl 12) or rem

            for (i in 0 until 18) {
                val dark = bitAt(bits, i)
                val a = size - 11 + i % 3
                val b = i / 3
                setFunction(a, b, dark)
                setFunction(b, a, dark)
            }
        }

        /**
         * Раскладывает кодовые слова зигзагом: парами столбцов справа налево, попеременно вверх и
         * вниз, пропуская функциональные модули. Столбец 6 (вертикальный тайминг) пропускается целиком.
         */
        fun drawCodewords(data: ByteArray) {
            var i = 0
            var right = size - 1
            while (right >= 1) {
                if (right == 6) right = 5
                for (vert in 0 until size) {
                    for (j in 0..1) {
                        val x = right - j
                        val upward = ((right + 1) and 2) == 0
                        val y = if (upward) size - 1 - vert else vert
                        if (!functions[y * size + x] && i < data.size * 8) {
                            modules[y * size + x] = bitAt(data[i ushr 3].toInt(), 7 - (i and 7))
                            i++
                        }
                    }
                }
                right -= 2
            }
        }

        fun applyMask(mask: Int) {
            for (y in 0 until size) {
                for (x in 0 until size) {
                    if (functions[y * size + x]) continue
                    val invert = when (mask) {
                        0 -> (x + y) % 2 == 0
                        1 -> y % 2 == 0
                        2 -> x % 3 == 0
                        3 -> (x + y) % 3 == 0
                        4 -> (x / 3 + y / 2) % 2 == 0
                        5 -> x * y % 2 + x * y % 3 == 0
                        6 -> (x * y % 2 + x * y % 3) % 2 == 0
                        else -> ((x + y) % 2 + x * y % 3) % 2 == 0
                    }
                    if (invert) modules[y * size + x] = !modules[y * size + x]
                }
            }
        }

        /** Перебирает все 8 масок и оставляет ту, что набрала наименьший штраф. */
        fun chooseBestMask(): Int {
            var best = 0
            var minPenalty = Int.MAX_VALUE
            for (mask in 0..7) {
                applyMask(mask)
                drawFormatBits(mask)
                val penalty = penaltyScore()
                if (penalty < minPenalty) {
                    minPenalty = penalty
                    best = mask
                }
                applyMask(mask) // маска — XOR, повторное наложение возвращает как было
            }
            return best
        }

        // Штрафы по четырём правилам спецификации: длинные однотонные серии, блоки 2x2,
        // ложные «глаза» (1:1:3:1:1) и перекос баланса тёмного и светлого.
        private fun penaltyScore(): Int {
            var result = 0

            for (y in 0 until size) {
                var runColor = false
                var runLen = 0
                val history = IntArray(7)
                for (x in 0 until size) {
                    if (modules[y * size + x] == runColor) {
                        runLen++
                        if (runLen == 5) result += PENALTY_N1 else if (runLen > 5) result++
                    } else {
                        addRunToHistory(runLen, history)
                        if (!runColor) result += countFinderPatterns(history) * PENALTY_N3
                        runColor = modules[y * size + x]
                        runLen = 1
                    }
                }
                result += terminateAndCount(runColor, runLen, history) * PENALTY_N3
            }

            for (x in 0 until size) {
                var runColor = false
                var runLen = 0
                val history = IntArray(7)
                for (y in 0 until size) {
                    if (modules[y * size + x] == runColor) {
                        runLen++
                        if (runLen == 5) result += PENALTY_N1 else if (runLen > 5) result++
                    } else {
                        addRunToHistory(runLen, history)
                        if (!runColor) result += countFinderPatterns(history) * PENALTY_N3
                        runColor = modules[y * size + x]
                        runLen = 1
                    }
                }
                result += terminateAndCount(runColor, runLen, history) * PENALTY_N3
            }

            for (y in 0 until size - 1) {
                for (x in 0 until size - 1) {
                    val color = modules[y * size + x]
                    if (color == modules[y * size + x + 1] &&
                        color == modules[(y + 1) * size + x] &&
                        color == modules[(y + 1) * size + x + 1]
                    ) {
                        result += PENALTY_N2
                    }
                }
            }

            val dark = modules.count { it }
            val total = size * size
            val k = (kotlin.math.abs(dark * 20 - total * 10) + total - 1) / total - 1
            result += k * PENALTY_N4

            return result
        }

        /** Светлая «рамка» вокруг кода — часть узора 1:1:3:1:1, поэтому первую серию удлиняем. */
        private fun addRunToHistory(runLen: Int, history: IntArray) {
            var len = runLen
            if (history[0] == 0) len += size
            for (i in history.size - 1 downTo 1) history[i] = history[i - 1]
            history[0] = len
        }

        private fun countFinderPatterns(history: IntArray): Int {
            val n = history[1]
            val core = n > 0 && history[2] == n && history[3] == n * 3 && history[4] == n && history[5] == n
            return (if (core && history[0] >= n * 4 && history[6] >= n) 1 else 0) +
                (if (core && history[6] >= n * 4 && history[0] >= n) 1 else 0)
        }

        private fun terminateAndCount(runColor: Boolean, runLen: Int, history: IntArray): Int {
            var len = runLen
            if (runColor) {
                addRunToHistory(len, history)
                len = 0
            }
            len += size
            addRunToHistory(len, history)
            return countFinderPatterns(history)
        }

        fun toMatrix() = QrMatrix(version, modules.copyOf())
    }

    private fun bitAt(value: Int, index: Int): Boolean = ((value ushr index) and 1) != 0

    private const val ECC_FORMAT_BITS_H = 2
    private const val PENALTY_N1 = 3
    private const val PENALTY_N2 = 3
    private const val PENALTY_N3 = 40
    private const val PENALTY_N4 = 10
}

/** Накопитель бит для сборки потока кодовых слов. */
private class BitBuffer {
    private val bits = ArrayList<Boolean>()
    val size: Int get() = bits.size

    fun append(value: Int, length: Int) {
        for (i in length - 1 downTo 0) bits.add(((value ushr i) and 1) != 0)
    }

    fun toByteArray(): ByteArray {
        val result = ByteArray(bits.size / 8)
        for (i in bits.indices) {
            if (bits[i]) {
                val idx = i ushr 3
                result[idx] = (result[idx].toInt() or (1 shl (7 - (i and 7)))).toByte()
            }
        }
        return result
    }
}

/**
 * Готовая матрица QR-кода: квадрат [size] x [size] без зоны тишины.
 * Координаты — от левого верхнего угла, `true` = тёмный модуль.
 */
class QrMatrix internal constructor(
    val version: Int,
    private val modules: BooleanArray,
) {
    val size: Int = version * 4 + 17

    operator fun get(x: Int, y: Int): Boolean = modules[y * size + x]

    /**
     * Попадает ли клетка в один из трёх «глаз» 7x7. Рендерер рисует их отдельно —
     * скруглённым кольцом, а не набором квадратиков.
     */
    fun isFinder(x: Int, y: Int): Boolean =
        (x < 7 && y < 7) || (x >= size - 7 && y < 7) || (x < 7 && y >= size - 7)
}
