package me.gomaaintelligence.browser.feature.identities

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.outlined.HelpOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import me.gomaaintelligence.browser.core.data.IdentityPhotoStore
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import me.gomaaintelligence.browser.core.model.RouteKind
import me.gomaaintelligence.browser.core.model.Session

/**
 * Honest exit badge: flag + Arabic text + state icon.
 *
 * Green is reserved for [ExitStatus.Verified] (a real exit check observed
 * the country/IP). Unchecked/checking/failed/blocked are never green and
 * never rely on colour alone — icon and text carry the meaning for TalkBack.
 */
@Composable
fun ExitBadge(
    routeKind: RouteKind,
    routeCountry: String?,
    status: ExitStatus,
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    val presentation = exitBadgePresentation(routeKind, routeCountry, status)
    val colors = badgeColors(presentation.tone)

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(colors.container)
            .padding(horizontal = 10.dp, vertical = 5.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = presentation.contentDescriptionAr
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (status is ExitStatus.Checking) {
            CircularProgressIndicator(
                modifier = Modifier.size(14.dp),
                color = colors.content,
                strokeWidth = 2.dp
            )
        } else {
            Icon(
                imageVector = badgeIcon(presentation.tone),
                contentDescription = null,
                tint = colors.content,
                modifier = Modifier.size(14.dp)
            )
        }
        presentation.flagEmoji?.let { flag ->
            Text(text = flag, style = MaterialTheme.typography.labelMedium)
        }
        Text(
            text = if (compact) compactBadgeText(presentation) else presentation.textAr,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = colors.content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** Convenience overload reading the route straight off a [Session]. */
@Composable
fun ExitBadge(
    session: Session,
    status: ExitStatus,
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    val route = RouteChoice.fromSession(session)
    ExitBadge(
        routeKind = route.kind,
        routeCountry = route.countryCode,
        status = status,
        modifier = modifier,
        compact = compact
    )
}

private fun compactBadgeText(presentation: ExitBadgePresentation): String =
    presentation.textAr.substringBefore(" · ")

private data class BadgeColors(val container: Color, val content: Color)

@Composable
private fun badgeColors(tone: ExitTone): BadgeColors {
    val scheme = MaterialTheme.colorScheme
    return when (tone) {
        // The only green in the identities UI: verified by a real check.
        ExitTone.VERIFIED -> BadgeColors(
            container = Color(0xFFDCFCE7),
            content = Color(0xFF166534)
        )
        ExitTone.PROGRESS -> BadgeColors(
            container = scheme.tertiaryContainer,
            content = scheme.onTertiaryContainer
        )
        ExitTone.WARNING -> BadgeColors(
            container = Color(0xFFFEF3C7),
            content = Color(0xFF92400E)
        )
        ExitTone.BLOCKED -> BadgeColors(
            container = scheme.errorContainer,
            content = scheme.onErrorContainer
        )
        ExitTone.NEUTRAL -> BadgeColors(
            container = scheme.surfaceVariant,
            content = scheme.onSurfaceVariant
        )
    }
}

private fun badgeIcon(tone: ExitTone): ImageVector = when (tone) {
    ExitTone.VERIFIED -> Icons.Filled.CheckCircle
    ExitTone.PROGRESS -> Icons.Filled.HourglassEmpty
    ExitTone.WARNING -> Icons.Filled.Error
    ExitTone.BLOCKED -> Icons.Filled.Block
    ExitTone.NEUTRAL -> Icons.Outlined.HelpOutline
}

/**
 * Identity avatar: gallery photo when set, else chosen symbol, else first
 * letter of the name, on the identity colour. A missing/corrupt photo file
 * falls back to symbol/letter instead of a blank circle.
 */
@Composable
fun IdentityAvatar(
    name: String,
    colorHex: String?,
    modifier: Modifier = Modifier,
    symbol: String? = null,
    size: Dp = 52.dp,
    photoPath: String? = null
) {
    val background = parseHexColorOrNull(colorHex)?.let { Color(it.toInt()) }
        ?: MaterialTheme.colorScheme.primary
    val content = if (background.luminance() > 0.5f) Color.Black else Color.White
    val context = LocalContext.current
    val photoBitmap = remember(photoPath) {
        photoPath?.let { path ->
            runCatching {
                val file = IdentityPhotoStore.photoFile(context, path)
                if (file.exists()) BitmapFactory.decodeFile(file.absolutePath) else null
            }.getOrNull()
        }
    }

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(background)
            .semantics { contentDescription = "صورة هوية $name" },
        contentAlignment = Alignment.Center
    ) {
        if (photoBitmap != null) {
            Image(
                bitmap = photoBitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(size).clip(CircleShape)
            )
        } else {
            Text(
                text = symbol?.takeIf { it.isNotBlank() } ?: avatarLetter(name),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = content,
                maxLines = 1
            )
        }
    }
}
