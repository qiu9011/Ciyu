package io.github.qiu9011.ciyu.lyrics

import java.text.BreakIterator
import java.util.Locale

private const val CLOCK = """\d{1,6}:[0-5]?\d(?:[.:]\d{1,3})?"""
private val time = Regex("""\[($CLOCK)]""")
private val word = Regex("""<(-?$CLOCK)>""")
private val malformedLine = Regex("""^\[-?\d+[:：]""")
private val offset = Regex("""\s*\[offset:\s*([+-]?\d{1,9})\s*]\s*""", RegexOption.IGNORE_CASE)
private val metadata = Regex("""^\s*\[[a-zA-Z][\w-]*:.*]\s*$""")

internal fun displayTime(ms: Long): String {
    if (ms < 0) return "-" + displayTime(-ms)
    return (ms / 60000).toString().padStart(2, '0') + ":" +
        (ms / 1000 % 60).toString().padStart(2, '0') + "." +
        (ms % 1000).toString().padStart(3, '0')
}

/** The time dialog also accepts seconds without a minute separator. */
internal fun readTime(input: String): Long {
    val s = input.trim().replace('：', ':').replace(',', '.')
    val parts = s.split(':')
    require(parts.size <= 3) { "时间格式应为 01:23.500 或 83.5 秒" }
    val minutes = if (parts.size == 1) 0L else parts.first().toLongOrNull()
    val tail = if (parts.size == 1) s else parts.drop(1).joinToString(".")
    val sec = tail.substringBefore('.').toLongOrNull()
    val ms = tail.substringAfter('.', "")
    require(minutes != null && minutes in 0..999999 && sec != null &&
        sec in 0..(if (parts.size == 1) 59999999L else 59L) && ms.length <= 3 && ms.all { it in '0'..'9' }) {
        "时间格式应为 01:23.500 或 83.5 秒"
    }
    return minutes * 60000 + sec * 1000 + ms.padEnd(3, '0').toLong()
}

internal fun plain(text: String) = text.replace(word, "")

private fun readWord(s: String) = if (s.startsWith('-')) -readTime(s.substring(1)) else readTime(s)

private fun shifted(text: String, delta: Long): String = if ('<' !in text || delta == 0L) text else
    word.replace(text) { "<" + displayTime(readWord(it.groupValues[1]) + delta) + ">" }

internal data class Syllable(val ms: Long, val text: String)

internal fun syllables(text: String, start: Long, end: Long): List<Syllable> {
    val marks = word.findAll(text).toList()
    if (marks.isNotEmpty()) return buildList {
        val prefix = text.substringBefore(marks.first().value)
        if (prefix.isNotEmpty()) add(Syllable(start, prefix))
        marks.forEachIndexed { i, mark ->
            val until = marks.getOrNull(i + 1)?.range?.first ?: text.length
            add(Syllable(readWord(mark.groupValues[1]), text.substring(mark.range.last + 1, until)))
        }
    }
    val boundaries = BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(text) }
    val units = mutableListOf<String>()
    var index = boundaries.first()
    while (true) {
        val next = boundaries.next()
        if (next == BreakIterator.DONE) break
        units.add(text.substring(index, next))
        index = next
    }
    return units.mapIndexed { i, value ->
        Syllable(start + (end - start).coerceAtLeast(0) * i / units.size, value)
    }
}

internal data class Cue(val ms: Long?, val lines: List<String>) {
    val body get() = lines.firstOrNull().orEmpty()
    fun move(to: Long): Cue {
        val delta = to - (ms ?: to)
        return Cue(to, lines.map { shifted(it, delta) })
    }
}

internal data class Lrc(val rows: List<Cue>, val headers: Map<Int, List<String>>) {
    fun nextTime(i: Int): Long? {
        for (j in i + 1 until rows.size) rows[j].ms?.let { return it }
        return null
    }

    fun edit(i: Int, replacement: Cue) = copy(rows = rows.toMutableList().also { it[i] = replacement })

    fun shift(i: Int, delta: Long, whole: Boolean): Lrc {
        require(if (whole) rows.any { it.ms != null } else rows.getOrNull(i)?.ms != null) { "请先为歌词打点" }
        return copy(rows = rows.mapIndexed { index, row ->
            if (row.ms != null && (whole || index == i)) row.move(row.ms + delta) else row
        })
    }

    /** Validate the entire document before replacing the editor draft. */
    fun encode(durationMs: Long = 0): String {
        var last = -1L
        val all = ArrayList<String>()
        rows.forEachIndexed { index, row ->
            all.addAll(headers[index].orEmpty())
            val ms = row.ms
            if (ms == null) {
                require(row.lines.size == 1) { "请先添加时间，再关联翻译或音译" }
                require(!malformedLine.containsMatchIn(row.body)) { "第 " + (index + 1) + " 句时间无效，请检查原文" }
                all.add(row.body)
            } else {
                val label = "第 " + (index + 1) + " 句"
                require(ms >= 0) { label + "早于开头" }
                require(ms > last) { label + "与前一句重叠或倒序" }
                require(durationMs <= 0 || ms <= durationMs) { label + "超过歌曲时长" }
                last = ms
                val prefix = "[" + displayTime(ms) + "]"
                row.lines.forEach { text ->
                    if ('<' in text) {
                        var prev: Long = ms
                        val end = nextTime(index) ?: durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE
                        require(!text.contains("<-")) { label + "有负数时间码" }
                        word.findAll(text).forEach {
                            val t = readTime(it.groupValues[1])
                            require(t in prev..end) { label + "的逐字时间倒序或超出该句" }
                            prev = t
                        }
                    }
                    all.add(prefix + text)
                }
            }
        }
        all.addAll(headers[rows.size].orEmpty())
        return all.joinToString("\n")
    }

    companion object {
        fun parse(input: String): Lrc {
            val raw = input.removePrefix("\uFEFF").lines()
            // Positive LRC offset advances playback. Normalize only on semantic edits.
            val advance = raw.asReversed().firstNotNullOfOrNull { offset.matchEntire(it)?.groupValues?.get(1)?.toLongOrNull() } ?: 0L
            val notes = mutableMapOf<Int, MutableList<String>>()
            val rows = mutableListOf<Cue>()
            val lookup = mutableMapOf<Long, MutableList<String>>()
            var expanded = false
            var expandedCharacters = 0L
            for (line in raw) {
                if (offset.matches(line)) continue
                if (line.isBlank() || metadata.matches(line)) {
                    notes.getOrPut(rows.size) { mutableListOf() }.add(line)
                    continue
                }
                var at = 0
                val tags = mutableListOf<Long>()
                while (at < line.length && line[at] == '[') {
                    val tag = time.matchAt(line, at) ?: break
                    tags += readTime(tag.groupValues[1])
                    at = tag.range.last + 1
                }
                if (tags.isEmpty()) {
                    rows.add(Cue(null, listOf(line)))
                    continue
                }
                val text = line.substring(at)
                // Avoid allocating an unbounded number of expanded word-timed copies.
                expandedCharacters += tags.size.toLong() * (text.length + 16)
                if (expandedCharacters > 2_000_000 || tags.size > 1024) {
                    rows.add(Cue(null, listOf(line)))
                    continue
                }
                if (tags.size > 1) expanded = true
                tags.forEach { stamp ->
                    val t = stamp - advance
                    val body = shifted(text, stamp - tags.first() - advance)
                    val lines = lookup.getOrPut(t) {
                        mutableListOf<String>().also { rows.add(Cue(t, it)) }
                    }
                    lines.add(body)
                }
            }
            if (expanded) {
                val sorted = rows.filter { it.ms != null }.sortedBy { it.ms }.iterator()
                for (i in rows.indices) if (rows[i].ms != null) rows[i] = sorted.next()
            }
            return Lrc(rows, notes)
        }
    }
}
