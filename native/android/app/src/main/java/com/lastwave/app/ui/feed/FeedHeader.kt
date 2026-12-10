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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
import com.lastwave.app.ui.home.ProfileAvatar
import com.lastwave.app.ui.shell.floatingLiquidRail
import com.lastwave.app.ui.theme.LayerBackdrop
import com.lastwave.app.ui.theme.LocalIsDarkTheme
import com.lastwave.app.ui.theme.headerLiquidGlass
import com.lastwave.app.ui.theme.ThemeViewModel
import io.github.fletchmckee.liquid.LiquidState
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay

private val FeedHeaderWithChipsShape = RoundedCornerShape(28.dp)
private val FeedIconShape = RoundedCornerShape(10.dp)

@Composable
internal fun FeedHeader(
    avatarUrl: String?,
    transparent: Boolean,
    liquidState: LiquidState?,
    compatBackdrop: LayerBackdrop?,
    onOpenSearch: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    chips: (@Composable () -> Unit)? = null,
) {
    val themeState by hiltViewModel<ThemeViewModel>().uiState.collectAsStateWithLifecycle()
    val appIcon = themeState.appIcon
    val colors = MaterialTheme.colorScheme
    val isDark = LocalIsDarkTheme.current
    val shape = if (chips == null) CircleShape else FeedHeaderWithChipsShape
    val contentColor = when {
        transparent -> Color.White
        liquidState != null -> if (isDark) Color.White else Color.Black
        else -> colors.onSurface
    }
    val quickActionsLabel = stringResource(R.string.earhaven_quick_actions)
    val chrome = when {
        transparent -> Modifier.background(Color(0x9E111319), shape)
        liquidState != null -> Modifier.floatingLiquidRail(liquidState, shape, colors.surface, isDark)
        compatBackdrop != null -> Modifier.headerLiquidGlass(compatBackdrop, shape)
        else -> Modifier.background(colors.surfaceContainerHigh, shape)
    }

    Column(
        modifier = modifier
            .widthIn(max = 600.dp)
            .fillMaxWidth()
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            )
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .then(chrome),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 54.dp)
                .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(
                painter = painterResource(appIcon.logoRes),
                contentDescription = null,
                modifier = Modifier
                    .size(32.dp)
                    .clip(FeedIconShape)
                    .background(colorResource(appIcon.backgroundRes)),
            )
            Text(
                text = stringResource(R.string.nav_feed),
                modifier = Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
                color = contentColor,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            IconButton(onClick = onOpenSearch, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Filled.Search, stringResource(R.string.search_cd), tint = contentColor)
            }
            IconButton(
                onClick = onOpenSettings,
                modifier = Modifier.size(48.dp).semantics { contentDescription = quickActionsLabel },
            ) {
                ProfileAvatar(avatarUrl = avatarUrl, modifier = Modifier.size(34.dp))
            }
        }
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            chips?.invoke()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FeedGreeting(modifier: Modifier = Modifier) {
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
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(greetingRes),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            text = date,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
