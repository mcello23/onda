package io.github.mcello23.onda.ui

import android.app.Application
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import io.github.mcello23.onda.data.AppLanguage
import io.github.mcello23.onda.data.Station
import io.github.mcello23.onda.data.StationRepo
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FavoritesReorderUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        StationRepo.resetForTest(app)
        listOf("alpha", "bravo", "charlie", "delta").forEachIndexed { i, id ->
            StationRepo.toggleFavorite(
                Station(
                    uuid = "custom-$id",
                    name = "Radio ${id.replaceFirstChar { it.uppercase() }} ${i + 1}",
                    urlResolved = "https://example.com/$id.aac",
                    country = "Brazil",
                    countrycode = "BR",
                    codec = "AAC+",
                    bitrate = 128,
                )
            )
        }
    }

    private fun mountFavoritesTab() {
        composeRule.setContent {
            val favs by StationRepo.favorites.collectAsState()
            FavoritesTab(
                lang = AppLanguage.PT,
                favorites = favs,
                now = NowPlaying(),
                onPlayStation = { _, _ -> },
                onToggleFavorite = StationRepo::toggleFavorite,
                onMoveFavorite = StationRepo::moveFavorite,
                onReorderFavorites = StationRepo::reorderFavorites,
                onOpenAddCustom = {},
                onOpenExplore = {},
            )
        }
    }

    @Test
    fun draggingGripHandleVerticallyMovesStationUpAndDownWithoutLazyColumnStealingTouch() {
        mountFavoritesTab()

        // Enter reorder mode
        composeRule.onNodeWithTag("favorites_reorder_toggle").performClick()
        composeRule.waitForIdle()

        val row0Bounds = composeRule.onNodeWithTag("fav_reorder_row_custom-alpha").fetchSemanticsNode().boundsInRoot
        val row3Bounds = composeRule.onNodeWithTag("fav_reorder_row_custom-delta").fetchSemanticsNode().boundsInRoot
        val dragDistanceUp = -(row3Bounds.center.y - row0Bounds.center.y) - 20f

        // Real multi-step vertical drag on item #4's drag handle up past item #1
        composeRule.onNodeWithTag("fav_drag_custom-delta", useUnmergedTree = true).performTouchInput {
            down(center)
            val steps = 12
            val stepY = dragDistanceUp / steps
            repeat(steps) {
                moveBy(Offset(0f, stepY), delayMillis = 16L)
            }
            up()
        }
        composeRule.waitForIdle()

        assertEquals(
            listOf("custom-delta", "custom-alpha", "custom-bravo", "custom-charlie"),
            StationRepo.favorites.value.map { it.uuid },
        )

        // Now drag item #1 (custom-delta) back down past item #3 (custom-bravo)
        val newTopBounds = composeRule.onNodeWithTag("fav_reorder_row_custom-delta").fetchSemanticsNode().boundsInRoot
        val thirdSlotBounds = composeRule.onNodeWithTag("fav_reorder_row_custom-bravo").fetchSemanticsNode().boundsInRoot
        val dragDistanceDown = (thirdSlotBounds.center.y - newTopBounds.center.y) + 20f

        composeRule.onNodeWithTag("fav_drag_custom-delta", useUnmergedTree = true).performTouchInput {
            down(center)
            val steps = 10
            val stepY = dragDistanceDown / steps
            repeat(steps) {
                moveBy(Offset(0f, stepY), delayMillis = 16L)
            }
            up()
        }
        composeRule.waitForIdle()

        assertEquals(
            listOf("custom-alpha", "custom-bravo", "custom-delta", "custom-charlie"),
            StationRepo.favorites.value.map { it.uuid },
        )
    }

    @Test
    fun holdingAnywhereOnStationCardBodyAndDraggingReordersStation() {
        mountFavoritesTab()
        composeRule.onNodeWithTag("favorites_reorder_toggle").performClick()
        composeRule.waitForIdle()

        val row0Bounds = composeRule.onNodeWithTag("fav_reorder_row_custom-alpha").fetchSemanticsNode().boundsInRoot
        val row2Bounds = composeRule.onNodeWithTag("fav_reorder_row_custom-charlie").fetchSemanticsNode().boundsInRoot
        val dragDistanceUp = -(row2Bounds.center.y - row0Bounds.center.y) - 20f

        // Hold for 250ms right on the middle of the row (NOT the left handle!) and drag up to #1
        composeRule.onNodeWithTag("fav_reorder_row_custom-charlie").performTouchInput {
            down(center)
            advanceEventTime(260L)
            val steps = 10
            val stepY = dragDistanceUp / steps
            repeat(steps) {
                moveBy(Offset(0f, stepY), delayMillis = 16L)
            }
            up()
        }
        composeRule.waitForIdle()

        assertEquals(
            listOf("custom-charlie", "custom-alpha", "custom-bravo", "custom-delta"),
            StationRepo.favorites.value.map { it.uuid },
        )
    }

    @Test
    fun tapToSelectAndTapDestinationPlusOneTapMoveToTopReorderCleanly() {
        mountFavoritesTab()
        composeRule.onNodeWithTag("favorites_reorder_toggle").performClick()
        composeRule.waitForIdle()

        // 1. Tap station #4 ("custom-delta") to select it, then tap station #2 ("custom-bravo") to drop it at #2
        composeRule.onNodeWithTag("fav_reorder_row_custom-delta").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("fav_reorder_row_custom-bravo").performClick()
        composeRule.waitForIdle()

        assertEquals(
            listOf("custom-alpha", "custom-delta", "custom-bravo", "custom-charlie"),
            StationRepo.favorites.value.map { it.uuid },
        )

        // 2. 1-tap Move-to-Top button on #4 ("custom-charlie") jumps straight to #1
        composeRule.onNodeWithTag("fav_top_custom-charlie").performClick()
        composeRule.waitForIdle()

        assertEquals(
            listOf("custom-charlie", "custom-alpha", "custom-delta", "custom-bravo"),
            StationRepo.favorites.value.map { it.uuid },
        )
    }
}
