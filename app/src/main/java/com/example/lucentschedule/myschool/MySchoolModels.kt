package com.example.lucentschedule.myschool

import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.util.Locale

data class LessonMarkBadge(
    val value: String,
    val weight: Int = 1
)

data class SyncedLesson(
    val date: String,
    val start: String,
    val end: String,
    val subject: String,
    val room: String,
    val teacher: String,
    val isLesson: Boolean = true,
    val cancelled: Boolean = false,
    val replaced: Boolean = false,
    val homework: String = "",
    val marks: List<LessonMarkBadge> = emptyList()
)

data class MarkEntry(
    val subject: String,
    val value: String,
    val weight: Int,
    val date: String,
    val form: String,
    val comment: String,
    val isExam: Boolean,
    val period: String
)

data class SubjectMarks(
    val subject: String,
    val average: String,
    val period: String,
    val periodMark: String,
    val yearMark: String,
    val dynamic: String,
    val marks: List<MarkEntry>,
    val allMarks: List<MarkEntry>
)

data class MaterialLink(
    val title: String,
    val url: String
)

data class HomeworkItem(
    val id: Long,
    val subject: String,
    val text: String,
    val due: String,
    val assigned: String,
    val done: Boolean,
    val lessonId: String = "",
    val links: List<MaterialLink> = emptyList()
)

data class StudentProfile(
    val name: String,
    val className: String,
    val school: String,
    val isEpgu: Boolean,
    val epguStudentId: String = "",
    val studentId: Long = 0L,
    val profileId: Long = 0L,
    val personGuid: String = "",
    val year: Int = 0
)

data class SyncResult(
    val error: String? = null,
    val offline: Boolean = false,
    val sessionExpired: Boolean = false,
    val newMarksCount: Int = 0
) {
    val isOk: Boolean get() = error == null && !offline && !sessionExpired
}

object MySchoolFormatters {

    private val monthsGen = arrayOf(
        "января", "февраля", "марта", "апреля", "мая", "июня",
        "июля", "августа", "сентября", "октября", "ноября", "декабря"
    )
    private val dowShort = arrayOf("", "пн", "вт", "ср", "чт", "пт", "сб", "вс")
    private val dowFull = arrayOf(
        "", "понедельник", "вторник", "среда", "четверг", "пятница", "суббота", "воскресенье"
    )

    fun mondayOf(date: LocalDate): LocalDate =
        date.minusDays((date.dayOfWeek.value - DayOfWeek.MONDAY.value).toLong())

    fun parseDate(raw: String?): LocalDate? {
        if (raw.isNullOrBlank() || raw.length < 10) return null
        return runCatching { LocalDate.parse(raw.substring(0, 10)) }.getOrNull()
    }

    fun hhmm(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val tIdx = raw.indexOf('T')
        val timePart = if (tIdx >= 0 && tIdx + 1 < raw.length) raw.substring(tIdx + 1) else raw
        val spaceIdx = timePart.indexOf(' ')
        val clean = if (spaceIdx >= 0 && spaceIdx + 1 < timePart.length) {
            timePart.substring(spaceIdx + 1)
        } else {
            timePart
        }
        return if (clean.length >= 5) clean.substring(0, 5) else clean
    }

    fun numericMark(value: String?): Int {
        val trimmed = value?.trim().orEmpty()
        if (trimmed.isEmpty()) return 0
        val c = trimmed[0]
        return if (c in '1'..'5') c - '0' else 0
    }

    fun parseAvg(raw: String?): Double {
        if (raw.isNullOrBlank()) return 0.0
        return raw.trim().replace(',', '.').toDoubleOrNull() ?: 0.0
    }

    fun formatAvg(avg: Double): String {
        if (avg <= 0.0) return "—"
        return String.format(Locale.US, "%.2f", avg).replace('.', ',')
    }

    fun computeWeightedAverage(marks: JSONArray): String {
        var sum = 0.0
        var weightSum = 0
        for (i in 0 until marks.length()) {
            val obj = marks.optJSONObject(i) ?: continue
            val n = numericMark(obj.optString("value"))
            if (n > 0) {
                val w = obj.optInt("weight", 1).coerceAtLeast(1)
                sum += n * w
                weightSum += w
            }
        }
        return if (weightSum == 0) "" else formatAvg(sum / weightSum)
    }

    fun computeWeightedAverage(marks: List<MarkEntry>): String {
        var sum = 0.0
        var weightSum = 0
        for (m in marks) {
            val n = numericMark(m.value)
            if (n > 0) {
                val w = m.weight.coerceAtLeast(1)
                sum += n * w
                weightSum += w
            }
        }
        return if (weightSum == 0) "" else formatAvg(sum / weightSum)
    }

    private val GRADE_BAND_SUFFIX = Regex(
        """(?:\s*\(?\s*\d{1,2}\s*-\s*\d{1,2}\s*(?:кл\.?|класс(?:ы|ов)?)?\s*\)?)+$"""
    )
    private val SINGLE_GRADE_SUFFIX = Regex("""\s+\d{1,2}\s*(?:кл\.?|класс)$""")
    private val GROUP_TAG_SUFFIX = Regex(
        """\s*(?:\(?\s*(?:\d+\s*(?:гр\.?|группа|подгр\.?|подгруппа)|(?:гр\.?|группа|подгр\.?|подгруппа)\s*\d+|мальчики|девочки|юноши|девушки)\s*\)?)+$"""
    )
    private val ANY_GRADE_BAND = Regex("""\d{1,2}\s*[-–—]\s*\d{1,2}""")
    private val ANY_GROUP_TAG = Regex("""(?:^|\s)(?:\d+\s*гр\.?|гр\.?\s*\d+|группа|подгруппа|мальчики|девочки)(?:\s|$)""")

    fun normalizeSubjectName(raw: String): String =
        raw.trim()
            .lowercase(Locale.ROOT)
            .replace('ё', 'е')
            .replace('—', '-')
            .replace('–', '-')
            .replace(Regex("\\s+"), " ")

    fun canonicalSubjectKey(norm: String): String? = when {
        norm.contains("разговор") && norm.contains("важн") -> "rov"
        norm.contains("горизонт") || norm.contains("профмин") -> "profmin"
        norm.startsWith("алгебр") -> "algebra"
        norm.startsWith("геометр") -> "geometry"
        norm.contains("вероятност") -> "prob"
        norm.contains("вопросы матем") -> "math_extra"
        norm.startsWith("родн") && norm.contains("литератур") -> "native_lit"
        norm.startsWith("родн") && norm.contains("язык") -> "native_lang"
        norm.startsWith("русск") -> "rus"
        norm.startsWith("литератур") -> "lit"
        norm.startsWith("биолог") -> "bio"
        norm.startsWith("физик") && !norm.startsWith("физическ") -> "phys"
        norm.contains("история россии") -> "hist_ru"
        norm.contains("всеобщая история") -> "hist_world"
        norm.startsWith("истор") -> "hist"
        norm.contains("обществозн") -> "soc"
        norm.contains("проектн") || norm == "опиид" -> "proj"
        norm.startsWith("информатик") -> "inf"
        norm.startsWith("географ") -> "geo"
        norm.contains("английск") || norm.startsWith("англ.") || norm.startsWith("англ ") -> "eng"
        norm.contains("немецк") || norm.startsWith("нем.") -> "ger"
        norm.contains("французск") || norm.startsWith("франц.") -> "fra"
        norm.contains("испанск") -> "esp"
        norm.contains("китайск") -> "chn"
        norm.startsWith("иностранный язык") && !norm.startsWith("второй") -> "eng"
        norm.startsWith("физкульт") || norm.startsWith("физическ") -> "pe"
        norm.startsWith("хими") -> "chem"
        norm.startsWith("труд") || norm.startsWith("технолог") -> "tech"
        norm == "обзр" || norm == "обж" || norm.startsWith("основы безопасности") -> "obzr"
        norm.startsWith("музык") -> "music"
        norm.startsWith("изобразит") || norm == "изо" || norm.startsWith("изо ") -> "izo"
        else -> null
    }

    internal fun subjectMergeKey(raw: String): String {
        val norm = normalizeSubjectName(raw)
        if (norm.isEmpty()) return ""
        canonicalSubjectKey(norm)?.let { return "canon:$it" }
        var stripped = norm
        repeat(3) {
            val next = stripped
                .replace(GRADE_BAND_SUFFIX, "")
                .replace(SINGLE_GRADE_SUFFIX, "")
                .replace(GROUP_TAG_SUFFIX, "")
                .trim(' ', '-', ',', '.', ';')
            if (next == stripped) return@repeat
            stripped = next
        }
        return "raw:${stripped.ifEmpty { norm }}"
    }

    internal fun pickPreferredSubjectTitle(names: List<String>): String {
        val cleaned = names.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleaned.size <= 1) return cleaned.firstOrNull().orEmpty()
        return cleaned.minWith(
            compareBy<String> { candidate ->
                val norm = normalizeSubjectName(candidate)
                var penalty = 0
                if (ANY_GRADE_BAND.containsMatchIn(norm)) penalty += 20
                if (ANY_GROUP_TAG.containsMatchIn(norm)) penalty += 15
                if (norm.contains('.')) penalty += 10
                penalty
            }.thenBy { it.length }
        )
    }

    internal fun consolidateSubjectMarks(items: List<SubjectMarks>): List<SubjectMarks> {
        if (items.size <= 1) {
            return items.sortedBy { it.subject.lowercase(Locale.getDefault()) }
        }
        val grouped = LinkedHashMap<String, MutableList<SubjectMarks>>()
        for (item in items) {
            val key = subjectMergeKey(item.subject).ifEmpty { item.subject }
            grouped.getOrPut(key) { mutableListOf() }.add(item)
        }

        val merged = ArrayList<SubjectMarks>(grouped.size)
        for (group in grouped.values) {
            if (group.size == 1) {
                merged.add(group[0])
                continue
            }
            val title = pickPreferredSubjectTitle(group.map { it.subject })
            val byRichness = group.sortedWith(
                compareByDescending<SubjectMarks> { it.marks.size }
                    .thenByDescending { it.allMarks.size }
                    .thenByDescending { subjectMetadataRichness(it.allMarks.ifEmpty { it.marks }) }
            )
            val mergedMarks = mergeMarksAcrossAliases(
                lists = byRichness.map { it.marks },
                preferredSubject = title
            )
            val mergedAllMarks = mergeMarksAcrossAliases(
                lists = byRichness.map { it.allMarks.ifEmpty { it.marks } },
                preferredSubject = title
            )
            val targetForAvg = mergedMarks.ifEmpty { mergedAllMarks }
            val average = computeWeightedAverage(targetForAvg).ifEmpty {
                byRichness.firstNotNullOfOrNull { it.average.takeIf { a -> a.isNotEmpty() } }.orEmpty()
            }
            merged.add(
                SubjectMarks(
                    subject = title,
                    average = average,
                    period = byRichness.firstNotNullOfOrNull { it.period.takeIf { p -> p.isNotEmpty() } }.orEmpty(),
                    periodMark = byRichness.firstNotNullOfOrNull { it.periodMark.takeIf { p -> p.isNotEmpty() } }.orEmpty(),
                    yearMark = byRichness.firstNotNullOfOrNull { it.yearMark.takeIf { y -> y.isNotEmpty() } }.orEmpty(),
                    dynamic = byRichness.firstNotNullOfOrNull { it.dynamic.takeIf { d -> d.isNotEmpty() } }.orEmpty(),
                    marks = mergedMarks,
                    allMarks = mergedAllMarks
                )
            )
        }
        return merged.sortedBy { it.subject.lowercase(Locale.getDefault()) }
    }

    private fun subjectMetadataRichness(marks: List<MarkEntry>): Int =
        marks.sumOf { m ->
            var score = 0
            if (m.form.isNotBlank()) score += 2
            if (m.comment.isNotBlank()) score += 2
            if (m.period.isNotBlank()) score += 1
            score
        }

    /**
     * Мультимножественное объединение оценок из дублирующихся ФГОС-алиасов одного предмета
     * (например, «Алгебра» + «Алгебра и начала математического анализа»):
     * - одинаковые оценки, продублированные в обоих алиасах, схлопываются в одну (с сохранением
     *   наиболее полных метаданных form/comment/period);
     * - две настоящие одинаковые оценки в один день внутри ОДНОГО алиаса сохраняются обе.
     */
    internal fun mergeMarksAcrossAliases(
        lists: List<List<MarkEntry>>,
        preferredSubject: String
    ): List<MarkEntry> {
        val nonEmpty = lists.filter { it.isNotEmpty() }
        if (nonEmpty.isEmpty()) return emptyList()

        val accumulated = ArrayList<MarkEntry>()
        nonEmpty[0].forEach { m ->
            accumulated.add(if (m.subject == preferredSubject) m else m.copy(subject = preferredSubject))
        }

        for (listIdx in 1 until nonEmpty.size) {
            val incoming = nonEmpty[listIdx]
            val poolSize = accumulated.size
            val used = BooleanArray(poolSize)
            val unmatched = ArrayList<MarkEntry>()

            // Проход 1: точное совпадение (дата, оценка, вес, форма, комментарий, период, экзамен)
            for (raw in incoming) {
                val cand = if (raw.subject == preferredSubject) raw else raw.copy(subject = preferredSubject)
                var matchedIdx = -1
                for (j in 0 until poolSize) {
                    if (!used[j] && isExactMarkMatch(accumulated[j], cand)) {
                        matchedIdx = j
                        break
                    }
                }
                if (matchedIdx >= 0) {
                    used[matchedIdx] = true
                } else {
                    unmatched.add(cand)
                }
            }

            // Проход 2: совместимые метаданные (у одного алиаса пустые form/comment/period, у другого заполнены)
            for (cand in unmatched) {
                var matchedIdx = -1
                for (j in 0 until poolSize) {
                    if (!used[j] && isCompatibleMarkMirror(accumulated[j], cand)) {
                        matchedIdx = j
                        break
                    }
                }
                if (matchedIdx >= 0) {
                    used[matchedIdx] = true
                    accumulated[matchedIdx] = mergeMarkMetadata(accumulated[matchedIdx], cand)
                } else {
                    accumulated.add(cand)
                }
            }
        }

        return accumulated.sortedBy { it.date }
    }

    private fun normField(raw: String): String =
        raw.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")

    private fun isExactMarkMatch(a: MarkEntry, b: MarkEntry): Boolean =
        a.date.take(10) == b.date.take(10) &&
            a.value.trim() == b.value.trim() &&
            a.weight == b.weight &&
            a.isExam == b.isExam &&
            normField(a.form) == normField(b.form) &&
            normField(a.comment) == normField(b.comment) &&
            normField(a.period) == normField(b.period)

    private fun isCompatibleMarkMirror(a: MarkEntry, b: MarkEntry): Boolean {
        if (a.date.take(10) != b.date.take(10)) return false
        if (a.value.trim() != b.value.trim()) return false
        if (a.weight != b.weight) return false
        if (a.isExam != b.isExam) return false
        val fa = normField(a.form)
        val fb = normField(b.form)
        if (fa.isNotEmpty() && fb.isNotEmpty() && fa != fb) return false
        val ca = normField(a.comment)
        val cb = normField(b.comment)
        if (ca.isNotEmpty() && cb.isNotEmpty() && ca != cb) return false
        val pa = normField(a.period)
        val pb = normField(b.period)
        if (pa.isNotEmpty() && pb.isNotEmpty() && pa != pb) return false
        return true
    }

    private fun mergeMarkMetadata(existing: MarkEntry, incoming: MarkEntry): MarkEntry =
        existing.copy(
            form = existing.form.ifBlank { incoming.form },
            comment = existing.comment.ifBlank { incoming.comment },
            period = existing.period.ifBlank { incoming.period },
            date = if (incoming.date.length > existing.date.length) incoming.date else existing.date
        )

    fun shortDate(date: LocalDate?): String {
        if (date == null) return ""
        val month = monthsGen[(date.monthValue - 1).coerceIn(0, 11)]
        val abbr = if (month.length > 3) month.substring(0, 3) else month
        return "${date.dayOfMonth} $abbr"
    }

    fun dayTitle(date: LocalDate, today: LocalDate = LocalDate.now()): String {
        val month = monthsGen[(date.monthValue - 1).coerceIn(0, 11)]
        val dayMonth = "${date.dayOfMonth} $month"
        val shortDow = dowShort[date.dayOfWeek.value]
        return when (date) {
            today -> "Сегодня · $shortDow, $dayMonth"
            today.plusDays(1) -> "Завтра · $shortDow, $dayMonth"
            today.minusDays(1) -> "Вчера · $shortDow, $dayMonth"
            else -> {
                val full = dowFull[date.dayOfWeek.value]
                "${full.replaceFirstChar { it.uppercaseChar() }}, $dayMonth"
            }
        }
    }

    fun weekRangeLabel(monday: LocalDate): String {
        val sunday = monday.plusDays(6)
        return if (monday.monthValue == sunday.monthValue) {
            "${monday.dayOfMonth}–${shortDate(sunday)}"
        } else {
            "${shortDate(monday)} – ${shortDate(sunday)}"
        }
    }

    fun isHomeworkEffectivelyDone(dueRaw: String?, serverDone: Boolean, today: LocalDate = LocalDate.now()): Boolean {
        if (serverDone) return true
        val due = parseDate(dueRaw) ?: return false
        return due.isBefore(today)
    }

    fun str(obj: JSONObject?, key: String): String {
        if (obj == null || obj.isNull(key)) return ""
        val v = obj.opt(key) ?: return ""
        return v.toString()
    }

    fun parseProfile(obj: JSONObject?): StudentProfile? {
        if (obj == null) return null
        val name = str(obj, "name")
        val className = str(obj, "className")
        val school = str(obj, "school")
        val epgu = obj.optBoolean("epgu", false)
        val epguId = str(obj, "epguStudentId")
        val studentId = obj.optLong("studentId", 0L)
        val profileId = obj.optLong("profileId", 0L)
        val personGuid = str(obj, "personGuid")
        val year = obj.optInt("year", 0)
        if (name.isEmpty() && epguId.isEmpty() && studentId == 0L) return null
        return StudentProfile(
            name = name,
            className = className,
            school = school,
            isEpgu = epgu,
            epguStudentId = epguId,
            studentId = studentId,
            profileId = profileId,
            personGuid = personGuid,
            year = year
        )
    }

    fun parseLessonsArray(arr: JSONArray?): List<SyncedLesson> {
        if (arr == null) return emptyList()
        val out = ArrayList<SyncedLesson>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val marksArr = o.optJSONArray("marks")
            val badges = mutableListOf<LessonMarkBadge>()
            if (marksArr != null) {
                for (j in 0 until marksArr.length()) {
                    val m = marksArr.optJSONObject(j) ?: continue
                    val value = str(m, "value")
                    if (value.isNotEmpty()) {
                        badges.add(LessonMarkBadge(value, m.optInt("weight", 1).coerceAtLeast(1)))
                    }
                }
            }
            out.add(
                SyncedLesson(
                    date = str(o, "date"),
                    start = str(o, "start"),
                    end = str(o, "end"),
                    subject = str(o, "subject").ifEmpty { "Урок" },
                    room = str(o, "room"),
                    teacher = str(o, "teacher"),
                    isLesson = o.optBoolean("lesson", true),
                    cancelled = o.optBoolean("cancelled", false),
                    replaced = o.optBoolean("replaced", false),
                    homework = str(o, "hw"),
                    marks = badges
                )
            )
        }
        return out
    }

    fun parseSubjectMarksArray(arr: JSONArray?): List<SubjectMarks> {
        if (arr == null) return emptyList()
        val out = ArrayList<SubjectMarks>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val subject = str(o, "subject").ifEmpty { "Предмет" }
            val periodMarks = parseMarkEntries(subject, o.optJSONArray("marks"))
            val allMarks = parseMarkEntries(subject, o.optJSONArray("allMarks"))
                .ifEmpty { periodMarks }
            out.add(
                SubjectMarks(
                    subject = subject,
                    average = str(o, "average"),
                    period = str(o, "period"),
                    periodMark = str(o, "periodMark"),
                    yearMark = str(o, "yearMark"),
                    dynamic = str(o, "dynamic"),
                    marks = periodMarks,
                    allMarks = allMarks
                )
            )
        }
        return consolidateSubjectMarks(out)
    }

    private fun parseMarkEntries(subject: String, arr: JSONArray?): List<MarkEntry> {
        if (arr == null) return emptyList()
        val out = ArrayList<MarkEntry>(arr.length())
        for (i in 0 until arr.length()) {
            val m = arr.optJSONObject(i) ?: continue
            val value = str(m, "value")
            if (value.isEmpty()) continue
            out.add(
                MarkEntry(
                    subject = subject,
                    value = value,
                    weight = m.optInt("weight", 1).coerceAtLeast(1),
                    date = str(m, "date"),
                    form = str(m, "form"),
                    comment = str(m, "comment"),
                    isExam = m.optBoolean("exam", false),
                    period = str(m, "period")
                )
            )
        }
        return out
    }

    fun parseHomeworkArray(
        arr: JSONArray?,
        localDoneOverrides: Map<String, Boolean>,
        today: LocalDate = LocalDate.now()
    ): List<HomeworkItem> {
        if (arr == null) return emptyList()
        val out = ArrayList<HomeworkItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optLong("id", 0L)
            val subject = str(o, "subject").ifEmpty { "Предмет" }
            val text = str(o, "text")
            val due = str(o, "due")
            val assigned = str(o, "assigned")
            val serverDone = o.optBoolean("done", false)
            val key = homeworkKey(id, subject, due, text)
            val done = localDoneOverrides[key]
                ?: isHomeworkEffectivelyDone(due, serverDone, today)
            val linksArr = o.optJSONArray("links")
            val links = mutableListOf<MaterialLink>()
            if (linksArr != null) {
                for (j in 0 until linksArr.length()) {
                    val l = linksArr.optJSONObject(j) ?: continue
                    val url = str(l, "url")
                    if (url.isNotEmpty()) {
                        links.add(MaterialLink(str(l, "title").ifEmpty { "Материал" }, url))
                    }
                }
            }
            out.add(
                HomeworkItem(
                    id = id,
                    subject = subject,
                    text = text,
                    due = due,
                    assigned = assigned,
                    done = done,
                    lessonId = str(o, "lessonId"),
                    links = links
                )
            )
        }
        return out.sortedWith(compareBy<HomeworkItem> { it.due }.thenBy { it.subject })
    }

    fun homeworkKey(id: Long, subject: String, due: String, text: String): String =
        if (id != 0L) "hw_$id" else "hw_${due}_${subject}_${text.hashCode()}"

    fun pluralMarks(count: Int): String {
        val absCount = kotlin.math.abs(count)
        val mod100 = absCount % 100
        val mod10 = absCount % 10
        val word = when {
            mod100 in 11..14 -> "оценок"
            mod10 == 1 -> "оценка"
            mod10 in 2..4 -> "оценки"
            else -> "оценок"
        }
        return "$count $word"
    }
}
