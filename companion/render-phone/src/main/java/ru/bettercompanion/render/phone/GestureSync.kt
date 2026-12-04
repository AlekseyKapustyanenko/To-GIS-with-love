package ru.bettercompanion.render.phone

/**
 * Решает, какие жесты с часов уже видны в кадре движка (id жеста уходит на часы вместе с кадром,
 * часы снимают локальный прогноз для жестов <= id).
 *
 * Измерено (лог BC_Frames, 2026-12-03): onScroll/onScale применяются движком сразу (под mutex),
 * но кадр, отрисовка которого *началась* до вызова, жеста ещё не содержит. На медленном движке
 * (эмулятор с ARM-трансляцией, кадр рисуется 0,2–0,5 с) это кадр, поставленный в очередь через
 * сотни мс после вызова, — отсюда «приблизил → откатилось → приблизилось» на часах.
 *
 * Правило: жест g содержится в кадре k, если
 *  - предыдущий кадр (k−1) поставлен в очередь уже после вызова — значит, кадр k начал рисоваться позже; или
 *  - кадр k резко отличается от предыдущего (≥ [bigChange] из 256 точек; пульсация «я здесь» даёт ≤ ~70),
 *    это изменение не объясняется жестами из первого пункта, а вызов завершился раньше кадра —
 *    тогда только самый старый жест.
 * Если кадров нет (движок не перерисовывает, жест ничего не изменил) — [tick] подтверждает по таймауту.
 *
 * Время — CLOCK_MONOTONIC в нс (System.nanoTime и Image.timestamp).
 */
class GestureSync(
    private val bigChange: Int = 150,
    private val idleConfirmNs: Long = 1_200_000_000L,
    /** Изменение кадра, при котором считаем, что жест масштаба что-то сделал. */
    private val effectiveChange: Int = 100,
) {
    companion object { const val LIMIT_MAX = 1; const val LIMIT_MIN = 2 }

    private val gids = ArrayDeque<Int>()
    private val times = ArrayDeque<Long>()
    private val kinds = ArrayDeque<Int>()
    /**
     * Упёрлись в предел масштаба: [LIMIT_MAX] — приближать дальше некуда, [LIMIT_MIN] — отдалять.
     * Признак: жест масштаба подтверждён, а кадр почти не изменился. Часы перестают предсказывать
     * зум в эту сторону — иначе на пределе карта «прыгает» туда-обратно на каждый щелчок безеля.
     */
    @Volatile var limits = 0; private set
    @Volatile var confirmed = 0; private set
    private var lastFrameTs = Long.MIN_VALUE

    /** [kind]: 0 — сдвиг, >0 — приближение, <0 — отдаление. */
    @Synchronized fun done(gid: Int, t: Long, kind: Int = 0) {
        if (gid <= confirmed || (gids.isNotEmpty() && gid <= gids.last())) reset() // часы начали счёт заново
        gids.addLast(gid); times.addLast(t); kinds.addLast(kind)
    }

    @Synchronized fun reset() { gids.clear(); times.clear(); kinds.clear(); confirmed = 0; limits = 0 }

    // Последние кадры (время, изменение) — эффект жеста ищем по всем кадрам после вызова,
    // изменение может прийти кадром раньше подтверждения.
    private val recentTs = LongArray(32); private val recentDiff = IntArray(32); private var recentN = 0

    private fun maxDiffSince(t: Long): Int {
        var m = 0
        for (i in 0 until minOf(recentN, recentTs.size)) if (recentTs[i] > t && recentDiff[i] > m) m = recentDiff[i]
        return m
    }

    /** [effective] null — неизвестно (подтверждение по таймеру): пределы не трогаем. */
    private fun pop(effective: Boolean?) {
        confirmed = gids.removeFirst(); times.removeFirst()
        val k = kinds.removeFirst()
        if (effective == null) return
        if (k > 0) limits = if (effective) limits and LIMIT_MAX.inv() else limits or LIMIT_MAX
        if (k < 0) limits = if (effective) limits and LIMIT_MIN.inv() else limits or LIMIT_MIN
        if (effective && k > 0) limits = limits and LIMIT_MIN.inv()
        if (effective && k < 0) limits = limits and LIMIT_MAX.inv()
    }

    /**
     * Новый кадр. [prevTs] — время постановки в очередь предыдущего кадра движка (в т.ч. пропущенного нами),
     * [diff] — сколько из 256 выборочных точек изменилось (−1 — неизвестно). Возвращает id для кадра.
     */
    @Synchronized fun frame(ts: Long, prevTs: Long, diff: Int): Int {
        // 1) всё, что вызвано до постановки предыдущего кадра, точно есть в этом
        var explained = false
        recentTs[recentN % recentTs.size] = ts; recentDiff[recentN % recentTs.size] = diff; recentN++
        while (gids.isNotEmpty() && times.first() <= prevTs) {
            pop(maxDiffSince(times.first()) >= effectiveChange); explained = true
        }
        // 2) резкое изменение, которое не объясняется п.1, — значит, движок отрисовал кадр «по требованию»
        //    сразу после вызова. Приписываем его только самому старому жесту: следующий жест мог прийти,
        //    когда кадр уже рисовался (на медленном движке так и было — часы откатывали зум на щелчок).
        if (!explained && diff >= bigChange && gids.isNotEmpty() && times.first() < ts) pop(true)
        lastFrameTs = ts
        return confirmed
    }

    /**
     * Вызывать по таймеру, когда кадров нет: жест ничего не изменил (предел масштаба), движок не перерисовал.
     * Пороги с запасом: медленный движок рисует кадр до 0,7 с, раньше времени подтверждать нельзя.
     * Возвращает новый подтверждённый id или null.
     */
    @Synchronized fun tick(now: Long): Int? {
        val before = confirmed
        while (gids.isNotEmpty() && now - times.first() > idleConfirmNs && now - lastFrameTs > idleConfirmNs * 2 / 3) {
            pop(null)
        }
        return if (confirmed != before) confirmed else null
    }

    @Synchronized fun hasPending() = gids.isNotEmpty()
}
