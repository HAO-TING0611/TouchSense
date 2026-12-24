package edu.saihs.touchsense.ui.glove

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.RenderEffect
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import edu.saihs.touchsense.R
import edu.saihs.touchsense.link.Distance
import edu.saihs.touchsense.link.DistanceFilter
import edu.saihs.touchsense.ui.components.Signs
import edu.saihs.touchsense.ui.components.isWide
import edu.saihs.touchsense.ui.theme.Round
import edu.saihs.touchsense.ui.theme.Sight
import kotlinx.coroutines.flow.StateFlow

/**
 * The place for the glove's picture at the top of a card. It keeps its size, so that nothing below it moves when the
 * camera starts or stops. Without a picture it shows what the glove feels its way with: the 64 distances. What is some
 * seconds old is grey, and a tag says how old.
 *
 * [resting]: the glove switched its camera off to save the battery. [ratio]: width by height of the picture.
 */
@Composable
fun <P> SightPicture(video: GloveVideo<P>, ratio: Float?, resting: Boolean, distance: StateFlow<Distance?>, modifier: Modifier = Modifier, picture: @Composable BoxScope.(P) -> Unit) {
    val highest = (LocalConfiguration.current.screenHeightDp * if (isWide()) 0.52f else 0.6f).dp
    val live = (video as? GloveVideo.Live)?.takeIf { !resting }
    Box(modifier.fillMaxWidth().background(if (live == null) Sight.ground else Sight.deep), contentAlignment = Alignment.Center) {
        Box(Modifier.heightIn(max = highest).aspectRatio(ratio ?: (4 / 3f)), contentAlignment = Alignment.Center) {
            if (live != null) Box(Modifier.fillMaxSize().then(if (live.ageS > 0) OLD else Modifier)) { picture(live.picture) }
            else Feelers(distance, Modifier.fillMaxSize())
        }
        if (live == null || live.ageS > 0) EyeTag(video, resting, Modifier.align(Alignment.TopEnd).padding(12.dp))
    }
}

/** What was seen a while ago must not look like what is there now. This does not reach a picture with a surface of its own: that one is made grey by [FusionRenderer.old]. */
private val OLD = Modifier
    .graphicsLayer { renderEffect = RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })).asComposeRenderEffect() }
    .drawWithContent { drawContent(); drawRect(Sight.ground.copy(alpha = 0.45f)) }

/** The room that the tag needs in the corner of the picture, in dp. */
val TAG_ROOM = Size(170f, 48f)

/** Why there is no picture of now: the eye is half open while one is on its way, and closed when none will come. */
@Composable
private fun EyeTag(video: GloveVideo<*>, resting: Boolean, modifier: Modifier = Modifier) {
    val (sign, text) = when {
        resting -> Signs.eyeClosed to stringResource(R.string.eye_resting)
        video is GloveVideo.Live -> Signs.eyeHalf to stringResource(R.string.eye_old, video.ageS)
        video == GloveVideo.Lost -> Signs.eyeClosed to stringResource(R.string.eye_none)
        else -> Signs.eyeHalf to stringResource(R.string.eye_starting)
    }
    Row(
        modifier.background(Sight.ground, Round.label).heightIn(min = 30.dp).padding(start = 8.dp, end = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(sign, null, Modifier.size(19.dp), tint = Sight.on)
        Text(text, style = MaterialTheme.typography.labelMedium, color = Sight.on, maxLines = 1)
    }
}

/** The distance sensor's 8x8 zones as the wearer sees them: the brighter, the closer. */
@Composable
private fun Feelers(distance: StateFlow<Distance?>, modifier: Modifier = Modifier) {
    val now by distance.collectAsStateWithLifecycle()
    Canvas(modifier.padding(top = 52.dp, bottom = 22.dp)) {
        val n = DistanceFilter.WIDTH
        val cell = size.height / n
        val left = (size.width - cell * n) / 2
        for (i in 0 until n * n) {
            val mm = now?.zones?.getOrNull(i) ?: 0
            val near = if (mm == 0) 0f else (1f - mm / 1000f).coerceIn(0.06f, 1f)
            drawRoundRect(
                lerp(Sight.raised, Sight.teal, near), Offset(left + (i % n + 0.05f) * cell, (i / n + 0.05f) * cell), Size(cell * 0.9f, cell * 0.9f), CornerRadius(cell * 0.22f),
            )
        }
    }
}
