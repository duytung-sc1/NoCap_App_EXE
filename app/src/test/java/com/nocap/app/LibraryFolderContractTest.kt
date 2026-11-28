package com.nocap.app

import com.nocap.app.data.folders.LibraryFolderRepository
import com.nocap.app.data.folders.LibraryFolderProjection
import org.junit.Assert.*
import org.junit.Test

class LibraryFolderContractTest {
    private val id = "Tài liệu ngoại tuyến 📚"
    private fun snapshot(location: LibraryFolderRepository.Location? = null, tombstones: Map<String, Long> = emptyMap()) =
        LibraryFolderRepository.Snapshot(emptyMap(), location?.let { mapOf(id to it) } ?: emptyMap(), tombstones)

    @Test fun `a public catalog row alone does not appear on personal shelf`() {
        assertFalse(LibraryFolderProjection.isShelfMember(false, false, false, false, false))
        assertTrue(LibraryFolderProjection.isShelfMember(true, false, false, false, false))
        assertTrue(LibraryFolderProjection.isShelfMember(false, true, false, false, false))
        assertTrue(LibraryFolderProjection.isShelfMember(false, false, true, false, false))
        assertTrue(LibraryFolderProjection.isShelfMember(false, false, false, true, false))
        assertTrue(LibraryFolderProjection.isShelfMember(false, false, false, false, true))
    }
    @Test fun `a queued action cannot start under a different account`() {
        LibraryFolderRepository.requireExpectedProfile("ACCOUNT:a", "ACCOUNT:a")
        assertThrows(IllegalStateException::class.java) {
            LibraryFolderRepository.requireExpectedProfile("ACCOUNT:a", "ACCOUNT:b")
        }
        assertThrows(IllegalStateException::class.java) {
            LibraryFolderRepository.requireExpectedProfile("ACCOUNT:a", "DEVICE_LOCAL")
        }
    }

    @Test fun `location id matches Web UTF-8 deterministic identity`() {
        assertEquals("57b768f2-c326-3ae3-a29a-8cd2f9e4cc1e", LibraryFolderRepository.locationId(id))
    }
    @Test fun `new and previously moved locations use current server versions`() {
        assertEquals(LibraryFolderRepository.Companion.MovePlan(0, false), LibraryFolderRepository.planMove(snapshot(), id))
        val location = LibraryFolderRepository.Location(id, "folder", 7, false)
        assertEquals(LibraryFolderRepository.Companion.MovePlan(7, false), LibraryFolderRepository.planMove(snapshot(location), id))
    }
    @Test fun `deleted locations are explicitly recreated at the observed version`() {
        val location = LibraryFolderRepository.Location(id, null, 9, true)
        assertEquals(LibraryFolderRepository.Companion.MovePlan(9, true), LibraryFolderRepository.planMove(snapshot(location), id))
        val deletedId = LibraryFolderRepository.locationId(id)
        assertEquals(LibraryFolderRepository.Companion.MovePlan(12, true), LibraryFolderRepository.planMove(snapshot(tombstones = mapOf(deletedId to 12)), id))
    }
    @Test fun `missing parent cuts only the missing edge`() {
        val folder = LibraryFolderRepository.Folder("child", "Child", "gone")
        val grandchild = LibraryFolderRepository.Folder("grandchild", "Grandchild", "child")
        val projected = LibraryFolderProjection.normalize(mapOf(folder.id to folder, grandchild.id to grandchild))
        assertNull(projected.getValue("child").parentId)
        assertEquals("child", projected.getValue("grandchild").parentId)
        assertEquals(listOf("Child", "Grandchild"), LibraryFolderProjection.path(projected, "grandchild").map { it.name })
    }
    @Test fun `cycle cuts smallest id just like Web while preserving other links`() {
        val a = LibraryFolderRepository.Folder("a", "A", "b")
        val b = LibraryFolderRepository.Folder("b", "B", "c")
        val c = LibraryFolderRepository.Folder("c", "C", "a")
        val child = LibraryFolderRepository.Folder("d", "D", "b")
        val projected = LibraryFolderProjection.normalize(listOf(child, c, b, a).associateBy { it.id })
        assertNull(projected.getValue("a").parentId)
        assertEquals("c", projected.getValue("b").parentId)
        assertEquals("a", projected.getValue("c").parentId)
        assertEquals(listOf("A", "C", "B", "D"), LibraryFolderProjection.path(projected, "d").map { it.name })
    }
}
