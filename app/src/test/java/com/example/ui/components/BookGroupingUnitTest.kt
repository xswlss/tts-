package com.example.ui.components

import android.content.Context
import androidx.compose.ui.geometry.Rect
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.BookEntity
import com.example.data.local.BookGroupEntity
import com.example.data.local.BookSourceType
import com.example.ui.viewmodel.BookshelfShelfItem
import com.example.ui.viewmodel.BookshelfSortLockState
import com.example.ui.viewmodel.buildBookshelfShelfItems
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BookGroupingUnitTest {

    @Test
    fun stackedBookPoses_matchRotatedFanLayoutSpec() {
        val poses3 = computeStackedBookPoses(3)
        assertEquals(3, poses3.size)

        val top = poses3[0]
        val mid = poses3[1]
        val bottom = poses3[2]

        // 1st (topmost): tilted left
        assertTrue("Top book must tilt left", top.rotationDeg < 0f)
        // 2nd (middle): slightly higher than 1st and tilted slightly right
        assertTrue("Second book must sit slightly higher than first", mid.offsetYFraction < top.offsetYFraction)
        assertTrue("Second book must tilt slightly right", mid.rotationDeg > 0f)
        // 3rd (bottommost): tilted even further right than 2nd and shifted right
        assertTrue("Third book must tilt further right than second", bottom.rotationDeg > mid.rotationDeg)
        assertTrue("Third book must offset further right than second", bottom.offsetXFraction > mid.offsetXFraction)
        // Elevation hierarchy back-to-front
        assertTrue(top.elevationDp > mid.elevationDp && mid.elevationDp > bottom.elevationDp)

        assertEquals(2, computeStackedBookPoses(2).size)
        assertEquals(1, computeStackedBookPoses(1).size)
        assertEquals(0, computeStackedBookPoses(0).size)
    }

    @Test
    fun buildBookshelfShelfItems_ordersGroupCoversByMostRecentlyReadAndHandlesOrphans() {
        val gFantasy = BookGroupEntity(id = "grp_1", name = "奇幻书单", createdAt = 100L, updatedAt = 200L)
        val books = listOf(
            BookEntity(id = "b1", title = "最旧的书", lastReadTime = 1_000L, groupId = "grp_1"),
            BookEntity(id = "b2", title = "最近第一", lastReadTime = 5_000L, groupId = "grp_1"),
            BookEntity(id = "b3", title = "最近第三", lastReadTime = 3_000L, groupId = "grp_1"),
            BookEntity(id = "b4", title = "最近第二", lastReadTime = 4_000L, groupId = "grp_1"),
            BookEntity(id = "b5", title = "独立未分组", lastReadTime = 6_000L, groupId = null),
            BookEntity(id = "b6", title = "孤儿分组回退", lastReadTime = 2_000L, groupId = "grp_deleted")
        )

        val items = buildBookshelfShelfItems(books, listOf(gFantasy))
        assertEquals(3, items.size)

        // Most recent single book first (6000), then group (max member 5000), then orphan fallback (2000)
        assertEquals("book_b5", items[0].stableKey)
        assertEquals("group_grp_1", items[1].stableKey)
        assertEquals("book_b6", items[2].stableKey)

        val groupItem = items[1] as BookshelfShelfItem.GroupItem
        assertEquals(4, groupItem.books.size)
        assertEquals(listOf("b2", "b4", "b3"), groupItem.recentCovers.map { it.id })

        // Respect sortLock order when active
        val locked = buildBookshelfShelfItems(
            books = books,
            groups = listOf(gFantasy),
            sortLock = BookshelfSortLockState(
                isLocked = true,
                remainingSeconds = 60,
                lockedOrderIds = listOf("b6", "b1", "b5")
            )
        )
        assertEquals(listOf("book_b6", "group_grp_1", "book_b5"), locked.map { it.stableKey })
    }

    @Test
    fun roomBookGroups_crudMoveAndDissolveKeepBooksIntact() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val b1 = BookEntity(id = "book_1", title = "书一", sourceType = BookSourceType.LOCAL_TXT.name, lastReadTime = 1000L)
            val b2 = BookEntity(id = "book_2", title = "书二", sourceType = BookSourceType.LOCAL_TXT.name, lastReadTime = 2000L)
            val b3 = BookEntity(id = "book_3", title = "书三", sourceType = BookSourceType.LOCAL_TXT.name, lastReadTime = 3000L)
            db.bookDao().upsertBooks(listOf(b1, b2, b3))

            val grp = BookGroupEntity(id = "grp_alpha", name = "追更中")
            db.bookGroupDao().upsertGroup(grp)
            db.bookDao().updateBooksGroup(listOf("book_1", "book_3"), grp.id)

            assertEquals("grp_alpha", db.bookDao().getBookById("book_1")!!.groupId)
            assertNull(db.bookDao().getBookById("book_2")!!.groupId)
            assertEquals("grp_alpha", db.bookDao().getBookById("book_3")!!.groupId)

            db.bookGroupDao().renameGroup(grp.id, "睡前听书", 9999L)
            assertEquals("睡前听书", db.bookGroupDao().getGroupById(grp.id)!!.name)

            // Dissolve group: clear groupId on books, delete group, books remain intact
            db.bookDao().clearGroupForBooks(grp.id)
            db.bookGroupDao().deleteGroupById(grp.id)

            assertNull(db.bookGroupDao().getGroupById(grp.id))
            assertNull(db.bookDao().getBookById("book_1")!!.groupId)
            assertNull(db.bookDao().getBookById("book_3")!!.groupId)
            assertEquals(3, db.bookDao().getAllBooksOnce().size)
        } finally {
            db.close()
        }
    }

    @Test
    fun groupTransition_openOvershoot_andCloseBlurSwapIllusion_followTunedSpec() {
        val originCard = Rect(40f, 180f, 160f, 340f)
        val panelOpen = Rect(24f, 140f, 366f, 620f)
        val targetSlot0 = Rect(42f, 220f, 138f, 348f)
        val targetSlot2 = Rect(254f, 220f, 350f, 348f)

        // 1. Open overshoot: 1.0 at start & end, > 1.02 during momentum peak
        assertEquals(1f, computeAcrylicOvershootScale(0f), 0.0001f)
        assertEquals(1f, computeAcrylicOvershootScale(1f), 0.0001f)
        val peakOvershoot = computeAcrylicOvershootScale(0.64f)
        assertTrue("Expected momentum overshoot expansion > 1.02, got $peakOvershoot", peakOvershoot > 1.02f)

        // 2. Open glass stays strictly underneath books (zIndex = 14f) throughout opening
        for (u in listOf(0f, 0.2f, 0.64f, 1f)) {
            val f = evaluateGroupGlassFrame(GroupTransitionPhase.OPENING, u, originCard, panelOpen)
            assertEquals("Open glass must remain under books", 14f, f.zIndex, 0.001f)
            assertTrue(!f.swappedToFront)
        }

        // 3. Close Blur-Swap Illusion:
        // Before 18%: still behind books (z=14), blur ramping up toward 9dp
        val preSwap = evaluateGroupGlassFrame(GroupTransitionPhase.CLOSING, 0.14f, originCard, panelOpen)
        assertEquals(14f, preSwap.zIndex, 0.001f)
        assertTrue("Pre-swap books blur should rise significantly", preSwap.booksBlurDp > 6f)
        assertTrue("Pre-swap backdrop blur should fuse with veil", preSwap.backdropBlurDp >= preSwap.booksBlurDp * 0.9f)

        // At 18%: stealth swap to front (z=26) at peak blur (~9dp)
        val atSwap = evaluateGroupGlassFrame(GroupTransitionPhase.CLOSING, 0.18f, originCard, panelOpen)
        assertEquals(26f, atSwap.zIndex, 0.001f)
        assertTrue(atSwap.swappedToFront)
        assertEquals(9f, atSwap.booksBlurDp, 0.2f)

        // At 80% (> blurFadeEnd 78%): blur fully cleared while glass stays in front (z=26) as resting pocket
        val postClear = evaluateGroupGlassFrame(GroupTransitionPhase.CLOSING, 0.80f, originCard, panelOpen)
        assertEquals(26f, postClear.zIndex, 0.001f)
        assertEquals(0f, postClear.booksBlurDp, 0.001f)
        assertEquals(0f, postClear.glassBlurDp, 0.001f)

        // 4. Independent stagger order: on CLOSE, 3rd book (index 2) moves before 1st book (index 0)
        val poses = computeStackedBookPoses(3)
        val closeEarlyBook0 = evaluateHeroBookFrame(
            GroupTransitionPhase.CLOSING, 0.10f, 0, 3, poses[0], originCard, targetSlot0, 2f
        )
        val closeEarlyBook2 = evaluateHeroBookFrame(
            GroupTransitionPhase.CLOSING, 0.10f, 2, 3, poses[2], originCard, targetSlot2, 2f
        )
        // Book 0 hasn't started moving yet (rank=2 -> start ~14%), while Book 2 (rank=0 -> start=0%) already moved
        assertEquals(targetSlot0.center.x, closeEarlyBook0.centerX, 0.5f)
        assertTrue("Book 2 should begin tucking before Book 0 on close", closeEarlyBook2.centerX < targetSlot2.center.x - 1f)
    }
}
