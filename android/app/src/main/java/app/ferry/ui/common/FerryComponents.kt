package app.ferry.ui.common

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.ferry.R
import app.ferry.ui.theme.FerryTokens
import app.ferry.ui.theme.LocalFerryTv

/*
 * "Ferry Night" components (design §1.5, §1.6, M235). Callers pass an already logged click
 * (`onClickLogged("<id>") { … }`), so the components themselves log nothing (TapIdLintTest: `// tap-id: caller`).
 */

/** What a focused element does (§1.6): tiles scale 1.06, buttons 1.04; both get the 3 dp cyan ring. */
enum class FocusKind(val scale: Float) { Tile(FerryTokens.focusScaleTile), Button(FerryTokens.focusScaleButton) }

/**
 * The one press/focus feedback for phone and TV (§1.6): when focused (TV, or a phone with a keyboard) a spring scale
 * ([FocusKind]) and a 3 dp cyan border inside [shape]. Only scale and border change (no layout animation, no
 * shadow). Put it before the element's own focus target (`clickable`, a Button): it watches that target.
 */
fun Modifier.ferryFocus(shape: Shape, kind: FocusKind = FocusKind.Tile, onFocus: (Boolean) -> Unit = {}): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) kind.scale else 1f, FerryTokens.springFast, label = "ferryFocus")
    val ring = MaterialTheme.colorScheme.primary
    this
        .graphicsLayer { scaleX = scale; scaleY = scale }
        .onFocusChanged {
            if (it.hasFocus != focused) {
                focused = it.hasFocus
                onFocus(it.hasFocus)
            }
        }
        .border(FerryTokens.focusRing, if (focused) ring else Color.Transparent, shape)
}

/** TV buttons (M235): neutral (surfaceContainerHigh + outline) until focused, then cyan-filled and scale 1.04. */
@Composable
private fun TvButton(onClick: () -> Unit, modifier: Modifier, enabled: Boolean, content: @Composable RowScope.() -> Unit) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val scale by animateFloatAsState(if (focused) FerryTokens.focusScaleButton else 1f, FerryTokens.springFast, label = "tvButton")
    val c = MaterialTheme.colorScheme
    Button(
        onClick = onClick, // tap-id: caller
        modifier = modifier.graphicsLayer { scaleX = scale; scaleY = scale }.heightIn(min = FerryTokens.buttonHeightTv),
        enabled = enabled,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (focused) c.primary else c.surfaceContainerHigh,
            contentColor = if (focused) c.onPrimary else c.onSurface,
        ),
        border = if (focused) null else BorderStroke(1.dp, c.outline),
        interactionSource = source,
        contentPadding = PaddingValues(horizontal = 28.dp, vertical = 12.dp),
        content = content,
    )
}

/** Main action: filled cyan pill, 48 dp (phone); on the TV the M235 focus language. */
@Composable
fun FerryButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    if (LocalFerryTv.current) return TvButton(onClick, modifier, enabled, content)
    Button(
        onClick = onClick, // tap-id: caller
        modifier = modifier.heightIn(min = FerryTokens.buttonHeight),
        enabled = enabled,
        content = content,
    )
}

/** Second action: tonal pill on surfaceContainerHigh (phone); on the TV like every TV button (M235). */
@Composable
fun FerryTonalButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    if (LocalFerryTv.current) return TvButton(onClick, modifier, enabled, content)
    FilledTonalButton(
        onClick = onClick, // tap-id: caller
        modifier = modifier.heightIn(min = FerryTokens.buttonHeight),
        enabled = enabled,
        colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        content = content,
    )
}

/** A round icon button: 48 dp (default), 64 dp (controller primary) or 80 dp (play/pause); [filled] = cyan. */
@Composable
fun FerryIconButton(
    onClick: () -> Unit,
    @DrawableRes icon: Int,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    size: Dp = FerryTokens.iconButton,
    filled: Boolean = false,
    enabled: Boolean = true,
) {
    val c = MaterialTheme.colorScheme
    Surface(
        onClick = onClick, // tap-id: caller
        enabled = enabled,
        shape = CircleShape,
        color = if (filled) c.primary else c.surfaceContainerHigh,
        contentColor = if (filled) c.onPrimary else c.onSurface,
        modifier = modifier.ferryFocus(CircleShape, FocusKind.Button).size(size),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(painterResource(icon), contentDescription = contentDescription, modifier = Modifier.size(size / 2))
        }
    }
}

/** A chip (12 dp corners): selected = primaryContainer everywhere (M235). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FerryChip(selected: Boolean, onClick: () -> Unit, label: String, modifier: Modifier = Modifier, enabled: Boolean = true) {
    FilterChip(
        selected = selected,
        onClick = onClick, // tap-id: caller
        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        modifier = modifier,
        enabled = enabled,
        shape = FerryTokens.shapeS,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            labelColor = MaterialTheme.colorScheme.onSurface,
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
    )
}

/** What a [FerrySegmented] option means: violet (secondaryContainer) is only "the TV volume" (M235). */
enum class SegmentTone { Normal, TvVolume }

/** 2–3 options, one selected (§1.5): selected = primaryContainer, or secondaryContainer for TV volume. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FerrySegmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier, tones: List<SegmentTone> = emptyList()) {
    val c = MaterialTheme.colorScheme
    SingleChoiceSegmentedButtonRow(modifier) {
        options.forEachIndexed { i, label ->
            val violet = tones.getOrNull(i) == SegmentTone.TvVolume
            SegmentedButton(
                selected = i == selected,
                onClick = { onSelect(i) }, // tap-id: caller (onSelect)
                shape = SegmentedButtonDefaults.itemShape(i, options.size),
                colors = SegmentedButtonDefaults.colors(
                    activeContainerColor = if (violet) c.secondaryContainer else c.primaryContainer,
                    activeContentColor = if (violet) c.onSecondaryContainer else c.onPrimaryContainer,
                    inactiveContainerColor = c.surfaceContainer,
                    inactiveContentColor = c.onSurface,
                    activeBorderColor = c.outline,
                    inactiveBorderColor = c.outline,
                ),
                label = { Text(label) },
            )
        }
    }
}

/** A card: surface colour, 16 dp corners (§1.3). */
@Composable
fun FerryCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface, shape = FerryTokens.shapeM, modifier = modifier) {
        Column(Modifier.padding(FerryTokens.space16), verticalArrangement = Arrangement.spacedBy(FerryTokens.space8), content = content)
    }
}

/** A list row (§1.5): icon · title · subtitle · trailing, on surfaceContainer with 16 dp corners. */
@Composable
fun FerryListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    @DrawableRes icon: Int? = null,
    onClick: (() -> Unit)? = null,
    /** 2.3 Ph50: the one of a list that is in use: filled, with a tick. */
    selected: Boolean = false,
    trailing: @Composable (RowScope.() -> Unit)? = null,
) {
    val shape = FerryTokens.shapeM
    val c = MaterialTheme.colorScheme
    val base = modifier.fillMaxWidth().heightIn(min = 56.dp).clip(shape).background(if (selected) c.primaryContainer else c.surfaceContainer, shape)
    val m = if (null == onClick) base
    else base.ferryFocus(shape, FocusKind.Button).clickable(onClick = onClick) // tap-id: caller
    Row(m.padding(horizontal = FerryTokens.space16, vertical = FerryTokens.space12), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FerryTokens.space16)) {
        val second = if (selected) c.onPrimaryContainer else c.onSurfaceVariant
        if (icon != null) Icon(painterResource(icon), contentDescription = null, tint = second)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = if (selected) c.onPrimaryContainer else Color.Unspecified)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = second)
        }
        trailing?.invoke(this)
        if (selected) Icon(painterResource(R.drawable.ic_check_circle), contentDescription = stringResource(R.string.choose_current), tint = second)
    }
}

/** What a [FerryBanner] says: a warning (amber), an error (red) or plain information. */
enum class BannerKind { Info, Warning, Error }

/** One-line status with an optional action (§1.5). */
@Composable
fun FerryBanner(text: String, modifier: Modifier = Modifier, kind: BannerKind = BannerKind.Warning, action: String? = null, onAction: () -> Unit = {}) {
    val c = MaterialTheme.colorScheme
    val (bg, fg) = when (kind) {
        BannerKind.Warning -> FerryTokens.warning to FerryTokens.onWarning
        BannerKind.Error -> c.error to c.onError
        BannerKind.Info -> c.surfaceContainerHigh to c.onSurface
    }
    Surface(color = bg, contentColor = fg, shape = FerryTokens.shapeM, modifier = modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = FerryTokens.space16, end = FerryTokens.space4), verticalAlignment = Alignment.CenterVertically) {
            Text(text, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f).padding(vertical = FerryTokens.space12))
            if (action != null) TextButton(onClick = onAction) { Text(action, color = fg) } // tap-id: caller
        }
    }
}

/**
 * A photo/file tile (§1.5, §1.6): 12 dp corners; [selected] true = inset to 88 % with 16 dp corners and a cyan tick
 * badge top-left; false = selection mode, not selected (empty ring badge); null = not in selection mode.
 */
@Composable
fun Thumb(modifier: Modifier = Modifier, selected: Boolean? = null, content: @Composable BoxScope.() -> Unit) {
    val inset by animateFloatAsState(if (selected == true) 0.88f else 1f, FerryTokens.springFast, label = "thumbInset")
    val shape = if (selected == true) FerryTokens.shapeM else FerryTokens.shapeS
    Box(modifier) {
        Box(
            Modifier.fillMaxSize().graphicsLayer { scaleX = inset; scaleY = inset }.clip(shape)
                .background(MaterialTheme.colorScheme.surfaceContainer, shape),
            content = content,
        )
        if (selected != null) {
            Icon(
                painterResource(if (selected) R.drawable.ic_check_circle else R.drawable.ic_radio_button_unchecked),
                contentDescription = null,
                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.align(Alignment.TopStart).padding(FerryTokens.space4).size(24.dp)
                    .background(if (selected) MaterialTheme.colorScheme.onPrimary else FerryTokens.scrim, CircleShape),
            )
        }
    }
}
