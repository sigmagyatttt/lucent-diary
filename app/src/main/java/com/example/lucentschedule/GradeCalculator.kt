package com.example.lucentschedule

import com.example.lucentschedule.myschool.MarkEntry
import com.example.lucentschedule.myschool.MySchoolFormatters
import kotlin.math.abs
import kotlin.math.ceil

/**
 * Чистая математика калькулятора оценок («Что нужно для 5 / 4»).
 * Учитывает веса существующих оценок и гипотетические оценки из симуляции.
 */
object GradeCalculator {

    private const val EPS = 1e-9

    data class SimulatedMark(
        val value: Int,
        val weight: Int = 1
    )

    data class Summary(
        val baseAverage: Double,
        val projectedAverage: Double,
        val baseCount: Int,
        val simulatedCount: Int,
        val totalWeightedSum: Double,
        val totalWeight: Int
    ) {
        val delta: Double
            get() = if (baseCount > 0 && simulatedCount > 0) projectedAverage - baseAverage else 0.0
    }

    fun evaluate(
        existing: List<MarkEntry>,
        simulated: List<SimulatedMark>
    ): Summary {
        var baseSum = 0.0
        var baseWeight = 0
        var baseCount = 0
        for (m in existing) {
            val n = MySchoolFormatters.numericMark(m.value)
            if (n > 0) {
                val w = m.weight.coerceAtLeast(1)
                baseSum += n * w
                baseWeight += w
                baseCount++
            }
        }

        var simSum = 0.0
        var simWeight = 0
        var simCount = 0
        for (s in simulated) {
            if (s.value in 1..5) {
                val w = s.weight.coerceAtLeast(1)
                simSum += s.value * w
                simWeight += w
                simCount++
            }
        }

        val totalSum = baseSum + simSum
        val totalWeight = baseWeight + simWeight
        val baseAvg = if (baseWeight > 0) baseSum / baseWeight else 0.0
        val projAvg = if (totalWeight > 0) totalSum / totalWeight else 0.0

        return Summary(
            baseAverage = baseAvg,
            projectedAverage = projAvg,
            baseCount = baseCount,
            simulatedCount = simCount,
            totalWeightedSum = totalSum,
            totalWeight = totalWeight
        )
    }

    /**
     * Сколько оценок [gradeValue] с весом [markWeight] нужно получить,
     * чтобы средний балл стал >= [targetAvg].
     * Возвращает 0, если порог уже достигнут, или null, если достичь невозможно.
     */
    fun marksNeededToReach(
        currentWeightedSum: Double,
        currentTotalWeight: Int,
        targetAvg: Double,
        gradeValue: Int,
        markWeight: Int = 1
    ): Int? {
        val w = markWeight.coerceAtLeast(1)
        if (currentTotalWeight > 0 && (currentWeightedSum / currentTotalWeight) + EPS >= targetAvg) {
            return 0
        }
        if (gradeValue.toDouble() + EPS < targetAvg) return null
        if (abs(gradeValue.toDouble() - targetAvg) < EPS) {
            return if (currentTotalWeight == 0) 1 else null
        }

        val numerator = targetAvg * currentTotalWeight - currentWeightedSum
        val denom = (gradeValue - targetAvg) * w
        if (denom <= EPS) return null

        var n = ceil((numerator / denom) - EPS).toInt().coerceAtLeast(1)
        while (n > 1) {
            val prevAvg = (currentWeightedSum + gradeValue * w * (n - 1)) /
                (currentTotalWeight + w * (n - 1))
            if (prevAvg + EPS >= targetAvg) n-- else break
        }
        while ((currentWeightedSum + gradeValue * w * n) / (currentTotalWeight + w * n) + EPS < targetAvg) {
            n++
            if (n > 999) return null
        }
        return if (n > 999) null else n
    }

    /**
     * Сколько оценок [lowerGrade] с весом [markWeight] можно получить,
     * не опустив средний балл ниже [targetAvg].
     */
    fun safeBufferCount(
        currentWeightedSum: Double,
        currentTotalWeight: Int,
        targetAvg: Double,
        lowerGrade: Int,
        markWeight: Int = 1
    ): Int {
        if (currentTotalWeight <= 0) return 0
        if ((currentWeightedSum / currentTotalWeight) + EPS < targetAvg) return 0
        if (lowerGrade.toDouble() + EPS >= targetAvg) return 0
        val w = markWeight.coerceAtLeast(1)
        var count = 0
        while (count < 50) {
            val next = count + 1
            val avg = (currentWeightedSum + lowerGrade * w * next) / (currentTotalWeight + w * next)
            if (avg + EPS >= targetAvg) count = next else break
        }
        return count
    }

    fun formatGoalRecommendation(
        summary: Summary,
        targetGrade: Int,
        thresholdOffset: Double = 0.50
    ): String {
        val clampedGrade = targetGrade.coerceIn(4, 5)
        val threshold = (clampedGrade - 1) + thresholdOffset.coerceIn(0.50, 0.75)
        val thrText = MySchoolFormatters.formatAvg(threshold)

        if (summary.totalWeight == 0) {
            return "Нажми на оценки ниже, чтобы смоделировать средний балл"
        }

        if (summary.projectedAverage + EPS >= threshold) {
            val bufferGrade = clampedGrade - 1
            val safe = safeBufferCount(
                summary.totalWeightedSum,
                summary.totalWeight,
                threshold,
                lowerGrade = bufferGrade,
                markWeight = 1
            )
            return if (safe > 0) {
                "Порог $thrText достигнут · запас: до ${pluralGrade(safe, bufferGrade)} (×1)"
            } else {
                "Порог $thrText достигнут · на грани (без запаса на $bufferGrade)"
            }
        }

        if (clampedGrade == 5) {
            val fives1 = marksNeededToReach(summary.totalWeightedSum, summary.totalWeight, threshold, 5, 1)
            val fives2 = marksNeededToReach(summary.totalWeightedSum, summary.totalWeight, threshold, 5, 2)
            return when {
                fives1 == null -> "До $thrText пятёрками не дотянуть"
                fives2 != null && fives2 < fives1 ->
                    "До $thrText нужно: ${pluralGrade(fives1, 5)} (×1) или ${pluralGrade(fives2, 5)} (×2)"
                else ->
                    "До $thrText нужно: ${pluralGrade(fives1, 5)} (×1)"
            }
        } else {
            val fives = marksNeededToReach(summary.totalWeightedSum, summary.totalWeight, threshold, 5, 1)
            val fours = marksNeededToReach(summary.totalWeightedSum, summary.totalWeight, threshold, 4, 1)
            return when {
                fives != null && fours != null && fives != fours ->
                    "До $thrText нужно: ${pluralGrade(fives, 5)} или ${pluralGrade(fours, 4)} (×1)"
                fives != null ->
                    "До $thrText нужно: ${pluralGrade(fives, 5)} (×1)"
                fours != null ->
                    "До $thrText нужно: ${pluralGrade(fours, 4)} (×1)"
                else -> "До $thrText не дотянуть"
            }
        }
    }

    internal fun pluralGrade(count: Int, grade: Int): String {
        val mod100 = count % 100
        val mod10 = count % 10
        val form = when (grade) {
            5 -> when {
                mod100 in 11..14 -> "пятёрок"
                mod10 == 1 -> "пятёрка"
                mod10 in 2..4 -> "пятёрки"
                else -> "пятёрок"
            }
            4 -> when {
                mod100 in 11..14 -> "четвёрок"
                mod10 == 1 -> "четвёрка"
                mod10 in 2..4 -> "четвёрки"
                else -> "четвёрок"
            }
            3 -> when {
                mod100 in 11..14 -> "троек"
                mod10 == 1 -> "тройка"
                mod10 in 2..4 -> "тройки"
                else -> "троек"
            }
            else -> when {
                mod100 in 11..14 -> "оценок «$grade»"
                mod10 == 1 -> "оценка «$grade»"
                mod10 in 2..4 -> "оценки «$grade»"
                else -> "оценок «$grade»"
            }
        }
        return "$count $form"
    }
}
