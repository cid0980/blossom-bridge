package com.cid0980.workspacechat

import org.junit.Assert.assertEquals
import org.junit.Test

class RichTextTest {
    private fun plain(text: String) = RichText.Span(text)
    private fun bold(text: String) = RichText.Span(text, bold = true)
    private fun code(text: String) = RichText.Span(text, code = true)

    @Test
    fun boldAndInlineCodeAreMarkedAndStrayMarksStayAsTyped() {
        assertEquals(
            listOf(plain("Run "), code("./gradlew test"), plain(" and check the "), bold("release"), plain(" page")),
            RichText.spans("Run `./gradlew test` and check the **release** page"),
        )
        assertEquals(listOf(plain("2 * 3 ** 4 costs `nothing")), RichText.spans("2 * 3 ** 4 costs `nothing"))
        assertEquals(listOf(bold("x")), RichText.spans("**x**"))
    }

    @Test
    fun listsHeadingsAndParagraphsBecomeBlocks() {
        val blocks = RichText.parse("# Plan\nFirst line\nsecond line\n\n1. Build\n2) Test\n- ship **it**\n* done")
        assertEquals(
            listOf(
                RichText.Paragraph(listOf(bold("Plan"))),
                RichText.Paragraph(listOf(plain("First line\nsecond line"))),
                RichText.Item("1.", listOf(plain("Build"))),
                RichText.Item("2.", listOf(plain("Test"))),
                RichText.Item("•", listOf(plain("ship "), bold("it"))),
                RichText.Item("•", listOf(plain("done"))),
            ),
            blocks,
        )
    }

    @Test
    fun fencedCodeKeepsItsLinesAndAnUnclosedFenceIsNotLost() {
        val blocks = RichText.parse("Log:\n```kotlin\nval a = **1**\n  indented\n```\nafter")
        assertEquals(
            listOf(
                RichText.Paragraph(listOf(plain("Log:"))),
                RichText.Code("kotlin", "val a = **1**\n  indented"),
                RichText.Paragraph(listOf(plain("after"))),
            ),
            blocks,
        )
        assertEquals(listOf(RichText.Code("", "still here")), RichText.parse("```\nstill here"))
    }

    @Test
    fun plainTextDropsTheMarksButKeepsTheWords() {
        assertEquals("Plan\n1. Build it\nx = 1", RichText.plain("## Plan\n1. **Build** `it`\n```\nx = 1\n```"))
        assertEquals("No formatting here", RichText.plain("No formatting here"))
    }
}
