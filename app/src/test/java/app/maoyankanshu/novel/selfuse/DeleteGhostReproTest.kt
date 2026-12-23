package app.maoyankanshu.novel.selfuse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * Reproduction attempts for the reported "delete leaves a ghost shelf entry" bug:
 * streaming import (addFile) -> listing -> remove -> listing, including the
 * seed-migration entry points used by the real app (get/getForListing).
 */
class DeleteGhostReproTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val prefs = LibraryStoreTest.TestSharedPreferences()
    private val dir by lazy { tempFolder.newFolder() }

    private fun createStore(): LibraryStore {
        return LibraryStore(prefs, dir, "App", "Welcome Title", "Welcome Body")
    }

    @Test
    fun addFile_thenRemove_disappearsFromListing() {
        val store = createStore()
        val body = "第一章 正文\n".repeat(2000)
        val source = tempFolder.newFile("big.txt")
        source.writeText(body, StandardCharsets.UTF_8)
        store.addFile("大书", "作者", source, null)

        val before = store.booksForListing()
        assertTrue(before.any { it.title == "大书" })

        val id = before.first { it.title == "大书" }.id
        store.remove(id)

        val after = store.booksForListing()
        assertFalse("ghost entry after remove", after.any { it.id == id })
        assertFalse(File(dir, "books/$id.txt").exists())
    }

    @Test
    fun removeLastBook_doesNotReseed() {
        val store = createStore()
        val seed = store.booksForListing().first()
        store.remove(seed.id)
        // Reopen runs seed migrations; must not re-add the deleted seed.
        val reopened = LibraryStore(prefs, dir, "App", "Welcome Title", "Welcome Body")
        assertEquals(0, reopened.booksForListing().size)
    }

    @Test
    fun concurrentSavePosition_afterRemove_dropsRevivedRow() {
        val store = createStore()
        val source = tempFolder.newFile("b.txt")
        source.writeText("正文", StandardCharsets.UTF_8)
        store.addFile("书", "作者", source, null)
        val id = store.booksForListing().first { it.title == "书" }.id

        // Simulate the reader's debounced progress write landing AFTER remove:
        store.remove(id)
        store.savePosition(id, 500)

        // Self-heal: the late write must drop the row, not resurrect it.
        assertEquals(null, store.recordById(id))
        assertFalse(store.booksForListing().any { it.id == id })
    }
}