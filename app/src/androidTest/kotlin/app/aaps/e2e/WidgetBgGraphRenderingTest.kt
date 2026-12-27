package app.aaps.e2e

import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.aaps.core.interfaces.overview.graph.BgDataPoint
import app.aaps.core.interfaces.overview.graph.BgRange
import app.aaps.core.interfaces.overview.graph.BgType
import app.aaps.ui.widget.glance.BgGraphBitmapRenderer
import app.aaps.ui.widget.glance.BgGraphColors
import app.aaps.ui.widget.glance.BgGraphInput
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WidgetBgGraphRenderingTest {

    @Test
    fun gapValueHasATransparentCenterAndKeepsItsRangeColor() {
        val reading = BgDataPoint(timestamp = 25L, value = 110.0, range = BgRange.IN_RANGE, type = BgType.BUCKETED)
        val input = BgGraphInput(listOf(reading, reading.copy(timestamp = 75L, filledGap = true)), 0, 100, 40.0, 180.0)
        val colors = BgGraphColors.WIDGET
        val bitmap = BgGraphBitmapRenderer().render(100, 100, input, colors)

        assertThat(bitmap.getPixel(27, 50)).isEqualTo(colors.inRange)
        assertThat(bitmap.getPixel(73, 50)).isEqualTo(Color.TRANSPARENT)
        assertThat(bitmap.getPixel(77, 50)).isEqualTo(colors.inRange)
    }
}
