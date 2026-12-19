package cam.optic

import androidx.compose.material.icons.Icons
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

private fun symbol(path: String) =
    ImageVector.Builder("Optic", 24.dp, 24.dp, 24f, 24f)
        .addPath(
            pathData = addPathNodes(path),
            stroke = SolidColor(Color.White),
            strokeLineWidth = 1.8f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
        .build()

private val grid = symbol("M3,3H21V21H3ZM9,3V21M15,3V21M3,9H21M3,15H21")
private val frame = symbol("M3,9V3H9M15,3H21V9M21,15V21H15M9,21H3V15")
private val focus =
    symbol("M3,9V3H9M15,3H21V9M21,15V21H15M9,21H3V15M8,12A4,4 0 1,0 16,12A4,4 0 1,0 8,12")
private val exposure = symbol("M3,3H21V21H3ZM3,21L21,3M6,8H10M8,6V10M14,16H18")
private val signal = symbol("M2,8Q12,-1 22,8M5,12Q12,5 19,12M8,16Q12,12 16,16M11.5,19H12.5")
private val flip =
    symbol(
        "M3,10Q6,0 17,5L21,9M16,9H21V4M21,14Q18,24 7,19L3,15M8,15H3V20M10,12A2,2 0 1,1 14,12A2,2 0 1,1 10,12"
    )
private val reset = symbol("M4,4V10H10M4,10A8,8 0 1,1 5,17")
private val video =
    symbol("M4,5H14Q16,5 16,7V17Q16,19 14,19H4Q2,19 2,17V7Q2,5 4,5ZM16,10L22,6V18L16,14")
private val controls =
    symbol(
        "M3,5H7M11,5H21M7,3H11V7H7ZM3,12H14M18,12H21M14,10H18V14H14ZM3,19H8M12,19H21M8,17H12V21H8Z"
    )
val Icons.Outlined.GridOn
    get() = grid
val Icons.Outlined.CropFree
    get() = frame
val Icons.Outlined.Fullscreen
    get() = frame
val Icons.Outlined.FilterCenterFocus
    get() = focus
val Icons.Outlined.CenterFocusStrong
    get() = focus
val Icons.Outlined.Exposure
    get() = exposure
val Icons.Outlined.Wifi
    get() = signal
val Icons.Outlined.Cameraswitch
    get() = flip
val Icons.Outlined.RestartAlt
    get() = reset
val Icons.Outlined.Videocam
    get() = video
val Icons.Outlined.Tune
    get() = controls
