package com.lastwave.app.ui.feed

import android.text.format.DateFormat
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.lastwave.app.R
import com.lastwave.app.ui.common.HeaderActionIcon
import com.lastwave.app.ui.home.ProfileAvatar
import com.lastwave.app.ui.theme.Backdrop
import com.lastwave.app.ui.theme.LocalIsDarkTheme
import com.lastwave.app.ui.theme.ThemeViewModel
import com.lastwave.app.ui.theme.headerLiquidGlass
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay

private val FeedHeaderShape = RoundedCornerShape(bottomStart = 24.dp, bottomEnd = 24.dp)
private val FeedIconShape = RoundedCornerShape(10.dp)

@Composable
internal fun FeedHeader(
    avatarUrl: String?,
    showGreeting: Boolean,
    transparent: Boolean,
    backdrop: Backdrop?,
    onOpenSearch: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val themeState by hiltViewModel<ThemeViewModel>().uiState.collectAsStateWithLifecycle()
    val appIcon = themeState.appIcon
    val colors = MaterialTheme.colorScheme
    val contentColor = if (backdrop == null) colors.onSurface
        else if (LocalIsDarkTheme.current) Color.White else Color.Black
    val dateColor = if (backdrop == null) colors.onSurfaceVariant else contentColor.copy(alpha = 0.8f)
    val quickActionsLabel = stringResource(R.string.earhaven_quick_actions)
    val compactHeight = LocalConfiguration.current.screenHeightDp in 1..420
    val wash = if (transparent) {
        Modifier
    } else {
        val tint = if (backdrop != null) {
            Modifier.background((if (LocalIsDarkTheme.current) Color.Black else Color.White).copy(alpha = 0.68f))
        } else {
            Modifier
        }
        tint.background(Brush.verticalGradient(listOf(colors.primary.copy(alpha = 0.10f), Color.Transparent)))
    }

    Surface(
        shape = if (transparent) RectangleShape else FeedHeaderShape,
        color = if (transparent || backdrop != null) Color.Transparent else colors.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .then(if (backdrop != null) Modifier.headerLiquidGlass(backdrop, FeedHeaderShape) else Modifier),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(wash)
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                )
                .padding(start = 20.dp, end = 16.dp, top = 2.dp, bottom = if (showGreeting) 12.dp else 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    painter = painterResource(appIcon.logoRes),
                    contentDescription = null,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(FeedIconShape)
                        .background(colorResource(appIcon.backgroundRes)),
                )
                Text(
                    text = stringResource(R.string.feed_home),
                    modifier = Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge,
                    color = contentColor,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                HeaderActionIcon(Icons.Filled.Search, stringResource(R.string.search_cd), onOpenSearch)
                IconButton(
                    onClick = onOpenSettings,
                    modifier = Modifier.semantics { contentDescription = quickActionsLabel },
                ) {
                    ProfileAvatar(avatarUrl = avatarUrl, modifier = Modifier.size(36.dp))
                }
            }
            if (showGreeting) {
                FeedGreeting(compactHeight, contentColor, dateColor)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FeedGreeting(compactHeight: Boolean, greetingColor: Color, dateColor: Color) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val now by produceState(LocalDateTime.now(), lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = LocalDateTime.now()
                delay(60_000L - Math.floorMod(System.currentTimeMillis(), 60_000L))
            }
        }
    }
    val greetingRes = when (now.hour) {
        in 5..11 -> R.string.feed_greeting_morning
        in 12..16 -> R.string.feed_greeting_afternoon
        in 17..21 -> R.string.feed_greeting_evening
        else -> R.string.feed_greeting_night
    }
    val locale = LocalConfiguration.current.locales[0]
    val today = now.toLocalDate()
    val date = remember(locale, today) {
        val pattern = DateFormat.getBestDateTimePattern(locale, "MMMMEEEEd")
        today.format(DateTimeFormatter.ofPattern(pattern, locale))
    }

    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(greetingRes),
            modifier = if (compactHeight) Modifier else Modifier.fillMaxWidth(),
            style = if (compactHeight) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.headlineLarge,
            color = greetingColor,
        )
        Text(
            text = date,
            style = MaterialTheme.typography.bodyMedium,
            color = dateColor,
        )
    }
}
