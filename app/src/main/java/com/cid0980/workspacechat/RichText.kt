package com.cid0980.workspacechat

/**
 * The small set of formatting an agent reply may use: **bold**, `code`, numbered or dashed lists,
 * "# headings" and fenced code blocks. Anything else is shown exactly as written. Plain Kotlin, so it
 * can be unit tested without Android.
 */
object RichText {
    data class Span(val text: String, val bold: Boolean = false, val code: Boolean = false)

    sealed interface Block
    data class Paragraph(val spans: List<Span>) : Block
    data class Item(val marker: String, val spans: List<Span>) : Block
    data class Code(val language: String, val code: String) : Block

    private val numbered = Regex("^ {0,3}(\\d{1,3})[.)] +(.+)$")
    private val dashed = Regex("^ {0,3}[-*•] +(.+)$")
    private val heading = Regex("^#{1,3} +(.+)$")
    private val inline = Regex("`([^`\\n]+)`|\\*\\*([^*\\n](?:[^\\n]*?[^*\\n])?)\\*\\*")

    fun parse(text: String): List<Block> {
        val blocks = ArrayList<Block>()
        val paragraph = ArrayList<String>()
        var fence: StringBuilder? = null
        var language = ""
        fun endParagraph() {
            if (paragraph.isNotEmpty()) blocks += Paragraph(spans(paragraph.joinToString("\n")))
            paragraph.clear()
        }
        for (line in text.replace("\r\n", "\n").split('\n')) {
            val code = fence
            if (code != null) {
                if (line.trim() == "```") { blocks += Code(language, code.toString().trimEnd('\n')); fence = null }
                else code.append(line).append('\n')
                continue
            }
            val trimmed = line.trim()
            val number = numbered.matchEntire(line)
            val dash = dashed.matchEntire(line)
            val title = heading.matchEntire(trimmed)
            when {
                trimmed.startsWith("```") -> {
                    endParagraph()
                    language = trimmed.removePrefix("```").trim().take(20)
                    fence = StringBuilder()
                }
                trimmed.isEmpty() -> endParagraph()
                number != null -> { endParagraph(); blocks += Item("${number.groupValues[1]}.", spans(number.groupValues[2])) }
                dash != null -> { endParagraph(); blocks += Item("•", spans(dash.groupValues[1])) }
                title != null -> {
                    endParagraph()
                    blocks += Paragraph(spans(title.groupValues[1]).map { it.copy(bold = true) })
                }
                else -> paragraph += line.trimEnd()
            }
        }
        // A fence that never closes still shows its lines as code rather than losing them.
        fence?.let { blocks += Code(language, it.toString().trimEnd('\n')) }
        endParagraph()
        return blocks
    }

    /** Splits one paragraph into plain, bold and inline-code runs. Unmatched markers stay as typed. */
    fun spans(text: String): List<Span> {
        val out = ArrayList<Span>()
        var index = 0
        for (match in inline.findAll(text)) {
            if (match.range.first > index) out += Span(text.substring(index, match.range.first))
            val code = match.groups[1]?.value
            out += if (code != null) Span(code, code = true) else Span(match.groupValues[2], bold = true)
            index = match.range.last + 1
        }
        if (index < text.length) out += Span(text.substring(index))
        return out
    }

    /** The reply without formatting marks, for copying, notifications and search. */
    fun plain(text: String): String = parse(text).joinToString("\n") { block ->
        when (block) {
            is Paragraph -> block.spans.joinToString("") { it.text }
            is Item -> "${block.marker} ${block.spans.joinToString("") { it.text }}"
            is Code -> block.code
        }
    }
}
