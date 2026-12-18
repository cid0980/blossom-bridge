package com.cid0980.workspacechat

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class SavedPromptsTest {
    private val context get() = RuntimeEnvironment.getApplication()
    @Before fun clear() { context.getSharedPreferences("saved_prompts", Context.MODE_PRIVATE).edit().clear().commit() }

    @Test fun savesEditsAndDeletesAcrossStoreInstances() {
        val first = SavedPrompts(context)
        assertTrue(first.all().isEmpty())
        assertTrue(first.save(listOf(SavedPrompts.Prompt("Status", "How is it going?"))))
        val second = SavedPrompts(context)
        assertEquals(listOf(SavedPrompts.Prompt("Status", "How is it going?")), second.all())
        assertTrue(second.save(listOf(SavedPrompts.Prompt("Status", "What is next?"))))
        assertEquals("What is next?", first.all().single().text)
        assertTrue(first.save(emptyList()))
        assertTrue(second.all().isEmpty())
    }

    @Test fun safelyHandlesInvalidStoredData() {
        context.getSharedPreferences("saved_prompts", Context.MODE_PRIVATE).edit().putString("prompts", "not json").commit()
        assertTrue(SavedPrompts(context).all().isEmpty())
    }
}
