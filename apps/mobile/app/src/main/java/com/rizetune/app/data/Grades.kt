package com.rizetune.app.data

import org.json.JSONObject

/** One grade level as shown to the user: badge text, full name, one-word hint. */
data class GradeInfo(val short: String, val name: String, val hint: String)

/** Per-song grades (1..6, one per track and user). Same scale, two vocabularies, like the web (grades.js):
 *  Ghoul / Humano use the CCG threat ratings (C .. SSS); the CCG theme uses investigator ranks. */
object Grades {
    const val MAX = 6
    /** Picker and Notas tab order: highest first. */
    val ORDER = (MAX downTo 1).toList()
    private val GHOUL = listOf(
        GradeInfo("C", "Nota C", "Passável"), GradeInfo("B", "Nota B", "Boa"), GradeInfo("A", "Nota A", "Ótima"),
        GradeInfo("S", "Nota S", "Excelente"), GradeInfo("SS", "Nota SS", "Obra-prima"), GradeInfo("SSS", "Nota SSS", "Lendária"))
    private val CCG = listOf(
        GradeInfo("R3", "Rank 3", "Passável"), GradeInfo("R2", "Rank 2", "Boa"), GradeInfo("R1", "Rank 1", "Ótima"),
        GradeInfo("1ª", "Primeira Classe", "Excelente"), GradeInfo("EA", "Especial Associado", "Obra-prima"), GradeInfo("ESP", "Classe Especial", "Lendária"))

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
