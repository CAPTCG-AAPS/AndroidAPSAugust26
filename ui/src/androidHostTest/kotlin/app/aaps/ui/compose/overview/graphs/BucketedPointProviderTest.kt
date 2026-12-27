package app.aaps.ui.compose.overview.graphs

import androidx.compose.ui.graphics.Color
import app.aaps.core.interfaces.overview.graph.BgDataPoint
import app.aaps.core.interfaces.overview.graph.BgRange
import app.aaps.core.interfaces.overview.graph.BgType
import com.google.common.truth.Truth.assertThat
import com.patrykandpatrick.vico.compose.cartesian.data.LineCartesianLayerModel
import com.patrykandpatrick.vico.compose.cartesian.layer.LineCartesianLayer
import com.patrykandpatrick.vico.compose.common.component.ShapeComponent
import com.patrykandpatrick.vico.compose.common.data.MutableExtraStore
import org.junit.jupiter.api.Test

class BucketedPointProviderTest {

    @Test
    fun `gap points are hollow and keep the color and size of readings`() {
        val colors = mapOf(BgRange.LOW to Color.Red, BgRange.IN_RANGE to Color.Green, BgRange.HIGH to Color.Yellow)
        val extras = MutableExtraStore()
        val component = LineCartesianLayer.Point::class.java.getDeclaredField("component").apply { isAccessible = true }
        for ((range, color) in colors) {
            val reading = BgDataPoint(timestamp = 0L, value = 100.0, range = range, type = BgType.BUCKETED)
            val provider = BucketedPointProvider(mapOf(0.0 to reading, 1.0 to reading.copy(filledGap = true)), Color.Red, Color.Green, Color.Yellow)
            val dot = requireNotNull(provider.getPoint(LineCartesianLayerModel.Entry(0, 100), extras))
            val ring = requireNotNull(provider.getPoint(LineCartesianLayerModel.Entry(1, 100), extras))

            assertThat((component.get(dot) as ShapeComponent).fill.color).isEqualTo(color)
            val ringShape = component.get(ring) as ShapeComponent
            assertThat(ringShape.fill.color).isEqualTo(Color.Transparent)
            assertThat(ringShape.strokeFill.color).isEqualTo(color)
            assertThat(ring.size).isEqualTo(dot.size)
        }
    }
}
