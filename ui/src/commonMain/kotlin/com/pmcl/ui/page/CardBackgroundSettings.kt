package com.pmcl.ui.page

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pmcl.core.LauncherConfig
import com.pmcl.core.i18n.I18n
import com.pmcl.ui.animation.LocalPortrait
import com.pmcl.ui.theme.CardBackgrounds
import com.pmcl.ui.theme.CardSlotSpec
import com.pmcl.ui.widget.pmclVerticalScroll
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.io.FilenameFilter

private val cardGroups = listOf(
    "settings.card_bg_group.all" to setOf("*"),
    "settings.card_bg_group.launch" to setOf(
        "launch.account", "launch.version", "launch.instance", "launch.empty", "instance"
    ),
    "settings.card_bg_group.content" to setOf(
        "market.project", "market.row", "projection.market", "projection.local",
        "news.story", "music.now_playing", "modpack", "modpack.progress", "plugin"
    ),
    "settings.card_bg_group.online" to setOf(
        "server", "multiplayer.room", "friend.identity", "download.summary", "download.task"
    ),
    "settings.card_bg_group.account" to setOf(
        "accounts.current", "accounts.row", "accounts.skin", "accounts.offline",
        "accounts.microsoft", "accounts.github", "accounts.yggdrasil", "accounts.cape", "accounts.upload"
    ),
    "settings.card_bg_group.theme" to setOf(
        "settings.theme.icons", "settings.theme.color", "settings.theme.background",
        "settings.theme.effects", "settings.theme.scale", "settings.theme.font"
    )
)

@Composable
fun CardBackgroundPage(modifier: Modifier = Modifier) {
    val slots = CardBackgrounds.listedSlots()
    var selected by remember { mutableStateOf("*") }
    val portrait = LocalPortrait.current
    if (portrait) {
        Column(modifier) {
            CardBackgroundEditor(selected, slots, Modifier.fillMaxWidth())
            Spacer(Modifier.height(12.dp))
            CardSlotBoard(selected, slots, { selected = it }, Modifier.weight(1f))
        }
    } else {
        Row(modifier) {
            CardSlotBoard(selected, slots, { selected = it }, Modifier.weight(0.46f).fillMaxHeight())
            Spacer(Modifier.width(16.dp))
            CardBackgroundEditor(selected, slots, Modifier.weight(0.54f).fillMaxHeight())
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CardSlotBoard(
    selected: String,
    slots: List<CardSlotSpec>,
    onSelect: (String) -> Unit,
    modifier: Modifier
) {
    val grouped = cardGroups.map { (key, ids) -> key to slots.filter { it.id in ids } }
    val known = cardGroups.flatMap { it.second }.toSet()
    val seen = slots.filter { it.id !in known }
    Column(modifier.pmclVerticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        grouped.forEach { (key, items) ->
            if (items.isEmpty()) return@forEach
            Text(I18n.t(key), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items.forEach { slot ->
                    CardSlotTile(slot, selected == slot.id, slots) { onSelect(slot.id) }
                }
            }
        }
        if (seen.isNotEmpty()) {
            Text(I18n.t("settings.card_bg_group.seen"), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.outline)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                seen.forEach { slot ->
                    CardSlotTile(slot, selected == slot.id, slots) { onSelect(slot.id) }
                }
            }
        }
    }
}

@Composable
private fun CardSlotTile(slot: CardSlotSpec, selected: Boolean, slots: List<CardSlotSpec>, onClick: () -> Unit) {
    val own = CardBackgrounds.exact(slot.id)?.takeIf { it.image.isNotBlank() }
    val shown = CardBackgrounds.resolve(slot.id)?.takeIf { it.bitmap != null }
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier
            .width(128.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.45f))
            .border(
                1.dp,
                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                shape
            )
            .clickable(onClick = onClick)
    ) {
        Box(
            Modifier.fillMaxWidth().height(72.dp).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
            contentAlignment = Alignment.Center
        ) {
            val bitmap = shown?.bitmap
            if (bitmap != null) {
                Image(bitmap, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = shown.opacity)
            } else {
                Icon(Icons.Filled.Image, null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(22.dp))
            }
        }
        Text(
            slot.label,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            when {
                own != null -> I18n.t("settings.card_bg_own")
                shown != null -> I18n.t("settings.card_bg_using", labelOf(slots, CardBackgrounds.provider(slot.id)))
                else -> I18n.t("settings.card_bg_empty")
            },
            modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.outline,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun CardBackgroundEditor(selected: String, slots: List<CardSlotSpec>, modifier: Modifier) {
    val home = remember { LauncherConfig.pmclHome() }
    val slot = slots.firstOrNull { it.id == selected } ?: slots.firstOrNull()
    if (slot == null) return
    val own = CardBackgrounds.exact(slot.id)?.takeIf { it.image.isNotBlank() }
    val providerId = CardBackgrounds.provider(slot.id)
    val shown = CardBackgrounds.resolve(slot.id)
    val inherited = own == null && shown?.image?.isNotBlank() == true
    Column(modifier.pmclVerticalScroll(rememberScrollState())) {
        Text(slot.label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        Text(
            when {
                own != null -> I18n.t("settings.card_bg_own")
                inherited -> I18n.t("settings.card_bg_using", labelOf(slots, providerId))
                else -> I18n.t("settings.card_bg_empty")
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.outline
        )
        Spacer(Modifier.height(12.dp))
        val shape = RoundedCornerShape(16.dp)
        Box(
            Modifier
                .fillMaxWidth()
                .height(240.dp)
                .clip(shape)
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f), shape)
                .clickable { pickCardImage(home, slot.id, own ?: shown) },
            contentAlignment = Alignment.Center
        ) {
            val bitmap = shown?.bitmap
            if (bitmap != null) {
                Image(
                    bitmap,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = when (shown.fit) {
                        "contain" -> ContentScale.Fit
                        "fill" -> ContentScale.FillBounds
                        else -> ContentScale.Crop
                    },
                    alpha = shown.opacity
                )
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = shown.scrim)))
            }
            Text(
                I18n.t("settings.card_bg_click"),
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.82f))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                style = MaterialTheme.typography.labelLarge,
                textAlign = TextAlign.Center
            )
        }
        val fileName = (own ?: shown)?.image?.substringAfterLast('/')?.substringAfterLast('\\').orEmpty()
        if (fileName.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(fileName, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.outline, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val editable = own ?: shown
        if (editable != null && editable.image.isNotBlank()) {
            var opacity by remember(slot.id, editable.image) { mutableFloatStateOf(editable.opacity) }
            var scrim by remember(slot.id, editable.image) { mutableFloatStateOf(editable.scrim) }
            Spacer(Modifier.height(12.dp))
            Text(I18n.t("settings.card_bg_opacity"), style = MaterialTheme.typography.labelMedium)
            Slider(
                value = opacity,
                onValueChange = {
                    opacity = it
                    CardBackgrounds.assign(home, slot.id, editable.image, it, editable.fit, scrim, persist = false)
                },
                onValueChangeFinished = {
                    CardBackgrounds.assign(home, slot.id, editable.image, opacity, editable.fit, scrim)
                },
                valueRange = 0.05f..1f
            )
            Text(I18n.t("settings.card_bg_scrim"), style = MaterialTheme.typography.labelMedium)
            Slider(
                value = scrim,
                onValueChange = {
                    scrim = it
                    CardBackgrounds.assign(home, slot.id, editable.image, opacity, editable.fit, it, persist = false)
                },
                onValueChangeFinished = {
                    CardBackgrounds.assign(home, slot.id, editable.image, opacity, editable.fit, scrim)
                },
                valueRange = 0f..0.8f
            )
            Spacer(Modifier.height(4.dp))
            Text(I18n.t("settings.card_bg_fit"), style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("cover", "contain", "fill").forEach { fit ->
                    FilterChip(
                        selected = (own?.fit ?: shown?.fit) == fit,
                        onClick = { CardBackgrounds.assign(home, slot.id, editable.image, opacity, fit, scrim) },
                        label = { Text(I18n.t("settings.card_bg_fit.$fit")) }
                    )
                }
            }
        }
        if (own != null) {
            Spacer(Modifier.height(12.dp))
            OutlinedButton(onClick = { CardBackgrounds.assign(home, slot.id, "", 1f, "cover", 0.28f) }) {
                Text(I18n.t("settings.card_bg_clear"))
            }
        }
    }
}

private fun labelOf(slots: List<CardSlotSpec>, id: String?): String {
    if (id.isNullOrBlank()) return ""
    return slots.firstOrNull { it.id == id }?.label ?: id
}

private fun pickCardImage(home: java.nio.file.Path, slotId: String, current: com.pmcl.ui.theme.Assignment?) {
    val fd = FileDialog(null as Frame?, I18n.t("settings.card_bg_pick"), FileDialog.LOAD)
    fd.filenameFilter = FilenameFilter { _, name ->
        val lower = name.lowercase()
        lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") ||
            lower.endsWith(".webp") || lower.endsWith(".bmp") || lower.endsWith(".gif")
    }
    fd.isVisible = true
    if (fd.file != null) {
        CardBackgrounds.assign(
            home,
            slotId,
            File(fd.directory, fd.file).absolutePath,
            current?.opacity ?: 1f,
            current?.fit ?: "cover",
            current?.scrim ?: 0.28f
        )
    }
}
