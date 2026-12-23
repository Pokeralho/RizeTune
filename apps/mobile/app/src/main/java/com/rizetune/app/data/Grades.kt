package com.rizetune.app.data

import com.rizetune.app.Phrase
import com.rizetune.app.both
import org.json.JSONObject

/** One grade level as shown to the user: badge text, full name, one-word hint. */
class GradeInfo(private val badge: Phrase, val title: Phrase, private val says: Phrase) {
    val short get() = badge.text
    val name get() = title.text
    val hint get() = says.text
}

/** Per-song grades (1..6, one per track and user). Same scale, two vocabularies, like the web (grades.js):
 *  Ghoul / Humano use the CCG threat ratings (C .. SSS); the CCG theme uses investigator ranks. */
object Grades {
    const val MAX = 6
    /** Picker and Notas tab order: highest first. */
    val ORDER = (MAX downTo 1).toList()
    private val GHOUL = listOf(
        GradeInfo(both("C"), both("Nota C", "Rank C"), both("Passável", "Decent")),
        GradeInfo(both("B"), both("Nota B", "Rank B"), both("Boa", "Good")),
        GradeInfo(both("A"), both("Nota A", "Rank A"), both("Ótima", "Great")),
        GradeInfo(both("S"), both("Nota S", "Rank S"), both("Excelente", "Excellent")),
        GradeInfo(both("SS"), both("Nota SS", "Rank SS"), both("Obra-prima", "Masterpiece")),
        GradeInfo(both("SSS"), both("Nota SSS", "Rank SSS"), both("Lendária", "Legendary")))
    private val CCG = listOf(
        GradeInfo(both("R3"), both("Rank 3"), both("Passável", "Decent")),
        GradeInfo(both("R2"), both("Rank 2"), both("Boa", "Good")),
        GradeInfo(both("R1"), both("Rank 1"), both("Ótima", "Great")),
        GradeInfo(both("1ª", "FC"), both("Primeira Classe", "First Class"), both("Excelente", "Excellent")),
        GradeInfo(both("EA", "ASC"), both("Especial Associado", "Associate Special Class"), both("Obra-prima", "Masterpiece")),
        GradeInfo(both("ESP", "SC"), both("Classe Especial", "Special Class"), both("Lendária", "Legendary")))

    fun info(grade: Int, side: String): GradeInfo? = (if (side == "ccg") CCG else GHOUL).getOrNull(grade - 1)
    fun valid(grade: Int) = grade in 1..MAX
}

/** GET /api/grades → {"<trackId>": grade}. Out-of-range values are dropped. */
fun parseGrades(body: String): Map<Int, Int> {
    val o = JSONObject(body)
    return o.keys().asSequence().mapNotNull { k -> k.toIntOrNull()?.let { id -> o.optInt(k).takeIf { Grades.valid(it) }?.let { id to it } } }.toMap()
}

/** Notas tab: one section per grade present, highest first; items keep the server's order inside a section. */
fun <T> gradeSections(items: List<T>, gradeOf: (T) -> Int): List<Pair<Int, List<T>>> =
    items.filter { Grades.valid(gradeOf(it)) }.groupBy(gradeOf).toList().sortedByDescending { it.first }
