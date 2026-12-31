package io.github.mcello23.onda.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import androidx.test.core.app.ApplicationProvider
import io.github.mcello23.onda.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LauncherIconTest {

    @Test
    fun manifestDeclaresAdaptiveIconAndRoundIconWithMonochromeLayer() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val appInfo = context.packageManager.getApplicationInfo(context.packageName, 0)
        assertEquals(R.mipmap.ic_launcher, appInfo.icon)

        var foundRoundIconRes = 0
        context.assets.openXmlResourceParser("AndroidManifest.xml").use { parser ->
            var event = parser.eventType
            while (event != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (event == org.xmlpull.v1.XmlPullParser.START_TAG && parser.name == "application") {
                    for (i in 0 until parser.attributeCount) {
                        if (parser.getAttributeName(i) == "roundIcon") {
                            foundRoundIconRes = parser.getAttributeResourceValue(i, 0)
                        }
                    }
                }
                event = parser.next()
            }
        }
        assertEquals(R.mipmap.ic_launcher_round, foundRoundIconRes)

        listOf(R.mipmap.ic_launcher, R.mipmap.ic_launcher_round).forEach { resId ->
            val drawable = context.getDrawable(resId)
            assertTrue("Expected AdaptiveIconDrawable for $resId", drawable is AdaptiveIconDrawable)
            val adaptive = drawable as AdaptiveIconDrawable
            assertNotNull(adaptive.background)
            assertNotNull(adaptive.foreground)
            assertNotNull(adaptive.monochrome)
        }
    }

    @Test
    fun adaptiveForegroundAndMonochromeStayCenteredInsideMaterialOpticalKeyline() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        listOf(
            R.drawable.ic_launcher_foreground,
            R.drawable.ic_launcher_monochrome,
        ).forEach { resId ->
            val bounds = measureOpaqueBounds(context, resId, size = 108)
            // Visible adaptive mask is [18..90] (72dp), safe zone is [21..87] (66dp),
            // and standard Android app glyph optical bounds sit inside [27..81] (~44-50dp).
            assertTrue("minX=${bounds.minX} too wide for $resId", bounds.minX >= 27)
            assertTrue("maxX=${bounds.maxX} too wide for $resId", bounds.maxX <= 81)
            assertTrue("minY=${bounds.minY} clipped/tall for $resId", bounds.minY >= 27)
            assertTrue("maxY=${bounds.maxY} clipped/tall for $resId", bounds.maxY <= 81)

            val width = bounds.maxX - bounds.minX + 1
            val height = bounds.maxY - bounds.minY + 1
            assertTrue("Glyph width=$width outside 42..52dp target", width in 42..52)
            assertTrue("Glyph height=$height outside 42..52dp target", height in 42..52)

            val centerX = (bounds.minX + bounds.maxX) / 2.0
            val centerY = (bounds.minY + bounds.maxY) / 2.0
            assertTrue("Glyph horizontally off-center: $centerX", abs(centerX - 53.5) <= 2.5)
            assertTrue("Glyph vertically off-center: $centerY", abs(centerY - 53.5) <= 2.5)
        }
    }

    @Test
    fun smallNotificationAndWidgetIconsDoNotClipEdges() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        listOf(
            R.drawable.media3_notification_small_icon,
            R.drawable.ic_radio,
        ).forEach { resId ->
            val bounds = measureOpaqueBounds(context, resId, size = 24)
            assertTrue("Small icon $resId clips left: ${bounds.minX}", bounds.minX >= 1)
            assertTrue("Small icon $resId clips top: ${bounds.minY}", bounds.minY >= 1)
            assertTrue("Small icon $resId clips right: ${bounds.maxX}", bounds.maxX <= 22)
            assertTrue("Small icon $resId clips bottom: ${bounds.maxY}", bounds.maxY <= 22)
        }
    }

    private data class PixelBounds(val minX: Int, val minY: Int, val maxX: Int, val maxY: Int)

    private fun measureOpaqueBounds(context: Application, resId: Int, size: Int): PixelBounds {
        val drawable = requireNotNull(context.getDrawable(resId))
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(canvas)

        var minX = size
        var minY = size
        var maxX = -1
        var maxY = -1
        for (y in 0 until size) {
            for (x in 0 until size) {
                if (Color.alpha(bitmap.getPixel(x, y)) > 12) {
                    if (x < minX) minX = x
                    if (y < minY) minY = y
                    if (x > maxX) maxX = x
                    if (y > maxY) maxY = y
                }
            }
        }
        assertTrue("Drawable $resId rendered no visible pixels", maxX >= minX && maxY >= minY)
        return PixelBounds(minX, minY, maxX, maxY)
    }
}
