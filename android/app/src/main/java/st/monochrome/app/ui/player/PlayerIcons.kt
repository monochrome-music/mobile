package st.monochrome.app.ui.player

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

val LyricsBubble: ImageVector by lazy {
    ImageVector.Builder("LyricsBubble", 24.dp, 24.dp, 24f, 24f).apply {
        path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.7f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(6f, 3.8f)
            lineTo(18f, 3.8f)
            curveTo(19.8f, 3.8f, 21.2f, 5.2f, 21.2f, 7f)
            lineTo(21.2f, 14f)
            curveTo(21.2f, 15.8f, 19.8f, 17.2f, 18f, 17.2f)
            lineTo(11.6f, 17.2f)
            lineTo(7.6f, 20.8f)
            lineTo(7.6f, 17.2f)
            lineTo(6f, 17.2f)
            curveTo(4.2f, 17.2f, 2.8f, 15.8f, 2.8f, 14f)
            lineTo(2.8f, 7f)
            curveTo(2.8f, 5.2f, 4.2f, 3.8f, 6f, 3.8f)
            close()
        }
        for (x in listOf(7.4f, 12.8f)) path(fill = SolidColor(Color.Black), pathFillType = PathFillType.NonZero) {
            moveTo(x, 9.2f)
            curveTo(x, 8.1f, x + 0.8f, 7.4f, x + 1.8f, 7.4f)
            curveTo(x + 3f, 7.4f, x + 3.8f, 8.3f, x + 3.8f, 9.6f)
            curveTo(x + 3.8f, 11.5f, x + 2.7f, 13f, x + 1.2f, 13.6f)
            curveTo(x + 0.7f, 13.8f, x + 0.3f, 13.1f, x + 0.8f, 12.8f)
            curveTo(x + 1.5f, 12.3f, x + 1.9f, 11.7f, x + 2f, 11f)
            curveTo(x + 0.8f, 11.1f, x, 10.3f, x, 9.2f)
            close()
        }
    }.build()
}
