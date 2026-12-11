package com.pmcl.ui.page

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.pmcl.core.i18n.I18n
import com.pmcl.core.projection.ProjectionFile
import com.pmcl.core.projection.ProjectionListing
import com.pmcl.core.projection.ProjectionMarket
import com.pmcl.ui.theme.cardSlot
import com.pmcl.ui.theme.cardSlotContainer
import com.pmcl.ui.theme.cardSlotId
import com.pmcl.ui.theme.glassContainerColor
import com.pmcl.ui.util.decodeSampledBitmap
import com.pmcl.ui.viewmodel.LauncherViewModel
import com.pmcl.ui.viewmodel.downloadProjection
import com.pmcl.ui.widget.PmclLazyColumn
import com.pmcl.ui.widget.pmclHorizontalScroll
import java.awt.Desktop
import java.net.URI
import kotlin.math.ceil
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val PAGE_SIZE = 20

@Composable
fun ProjectionMarketPage(vm: LauncherViewModel, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var gameVersion by remember { mutableStateOf("") }
    var format by remember { mutableStateOf("") }
    var sort by remember { mutableStateOf("latest") }
    var source by remember { mutableStateOf(ProjectionMarket.ALL) }
    var pageIndex by remember { mutableStateOf(0) }
    var total by remember { mutableStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var warning by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<ProjectionListing>>(emptyList()) }
    var selected by remember { mutableStateOf<ProjectionListing?>(null) }

    fun search(page: Int) {
        pageIndex = page
        scope.launch {
            loading = true
            error = ""
            try {
                val result = withContext(Dispatchers.IO) {
                    vm.core.projectionMarket().search(source, query, gameVersion, format, sort, page, PAGE_SIZE)
                }
                items = result.items
                total = result.total
                warning = result.warning
            } catch (e: Throwable) {
                items = emptyList()
                total = 0
                warning = ""
                error = e.message ?: I18n.t("common.unknown")
            } finally {
                loading = false
            }
        }
    }

    LaunchedEffect(Unit) { search(0) }

    val pageCount = max(1, ceil(total / PAGE_SIZE.toDouble()).toInt())
    val chosen = selected
    val knownVersions = vm.knownMarketGameVersions()
    Column(modifier.fillMaxWidth()) {
        if (chosen != null) {
            ProjectionDetail(
                item = chosen,
                onBack = { selected = null },
                onDownload = { file ->
                    vm.downloadProjection(file.url, file.name.ifBlank { chosen.title + ".litematic" })
                }
            )
        } else {
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                FilterBarLabel(I18n.t("market.name"))
                CompactSearchField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = I18n.t("content.projection.search"),
                    onSearch = { if (!loading) search(0) },
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth().pmclHorizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterBarLabel(I18n.t("market.search_options"))
                CompactFilterDropdown(
                    label = I18n.t("content.projection_market.source"),
                    selectedValue = source,
                    options = listOf(
                        ProjectionMarket.ALL to I18n.t("content.projection_market.source.all"),
                        ProjectionMarket.REDEN to I18n.t("content.projection_market.source.reden"),
                        ProjectionMarket.MCS to I18n.t("content.projection_market.source.mcs"),
                    ),
                    onSelect = { source = it },
                    modifier = Modifier.width(148.dp)
                )
                CompactVersionField(
                    value = gameVersion,
                    knownVersions = knownVersions,
                    onValueChange = { gameVersion = it },
                    placeholder = I18n.t("market.game_version_hint"),
                    modifier = Modifier.width(200.dp)
                )
                CompactFilterDropdown(
                    label = I18n.t("content.projection_market.format"),
                    selectedValue = format,
                    options = listOf(
                        "" to I18n.t("content.projection_market.format.all"),
                        "litematica" to "litematic",
                        "create" to "nbt",
                        "schem" to "schem",
                    ),
                    onSelect = { format = it },
                    modifier = Modifier.width(148.dp)
                )
                CompactFilterDropdown(
                    label = I18n.t("market.sort"),
                    selectedValue = sort,
                    options = listOf(
                        "latest" to I18n.t("content.projection_market.sort.latest"),
                        "popular" to I18n.t("content.projection_market.sort.popular"),
                    ),
                    onSelect = { sort = it },
                    modifier = Modifier.width(148.dp)
                )
                MarketPrimaryButton(
                    onClick = { if (!loading) search(0) },
                    enabled = !loading
                ) {
                    if (loading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(if (loading) I18n.t("market.searching") else I18n.t("market.search"))
                }
            }
            Text(
                I18n.t("content.projection_market.hint"),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline,
                modifier = Modifier.padding(top = 8.dp)
            )
            if (loading) {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
            } else {
                Spacer(Modifier.height(8.dp))
            }
            if (warning.isNotBlank()) {
                Text(
                    I18n.t("content.projection_market.warning", warning),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline
                )
            }
            if (error.isNotBlank()) {
                Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            when {
                items.isEmpty() && !loading -> {
                    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        Text(I18n.t("market.empty"), color = MaterialTheme.colorScheme.outline)
                    }
                }
                else -> {
                    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                        val columns = when {
                            maxWidth >= 1080.dp -> 3
                            maxWidth >= 680.dp -> 2
                            else -> 1
                        }
                        PmclLazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            contentPadding = PaddingValues(bottom = 8.dp)
                        ) {
                            itemsIndexed(items.chunked(columns), key = { _, row ->
                                row.joinToString("|") { it.source + "/" + it.id }
                            }) { _, row ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    row.forEach { item ->
                                        ProjectionCard(item, Modifier.weight(1f)) { selected = item }
                                    }
                                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                                }
                            }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { if (pageIndex > 0 && !loading) search(pageIndex - 1) }, enabled = pageIndex > 0 && !loading) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                }
                Text(I18n.t("market.page_indicator", pageIndex + 1, pageCount))
                IconButton(
                    onClick = { if (pageIndex + 1 < pageCount && !loading) search(pageIndex + 1) },
                    enabled = pageIndex + 1 < pageCount && !loading
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null)
                }
            }
        }
    }
}

@Composable
private fun ProjectionCard(item: ProjectionListing, modifier: Modifier, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val hovered by interaction.collectIsHoveredAsState()
    val shape = RoundedCornerShape(12.dp)
    val slot = cardSlotId("projection.market", item.source + "-" + item.id)
    val wash = when {
        pressed -> MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
        hovered -> MaterialTheme.colorScheme.primary.copy(alpha = 0.06f)
        else -> Color.Transparent
    }
    val border = if (hovered) MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
    else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
    Column(
        modifier
            .clip(shape)
            .cardSlot(slot, item.title.ifBlank { "投影" })
            .background(cardSlotContainer(slot, glassContainerColor(MaterialTheme.colorScheme.surface)))
            .background(wash)
            .border(BorderStroke(1.dp, border), shape)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
    ) {
        val cover = rememberProjectionImage(item.coverUrl)
        Box(
            Modifier.fillMaxWidth().height(132.dp).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
            contentAlignment = Alignment.Center
        ) {
            if (cover != null) {
                Image(cover, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                Text(item.title.take(1).ifBlank { "?" }, color = MaterialTheme.colorScheme.outline)
            }
        }
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(item.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (item.summary.isNotBlank()) {
                Text(
                    item.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                listOf(sourceLabel(item.source), item.author, item.gameVersion, item.format)
                    .filter { it.isNotBlank() }
                    .joinToString(" · "),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                I18n.t("content.projection_market.downloads", item.downloads),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline
            )
        }
    }
}

@Composable
private fun ProjectionDetail(
    item: ProjectionListing,
    onBack: () -> Unit,
    onDownload: (ProjectionFile) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null) }
        Text(item.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    Text(
        listOf(sourceLabel(item.source), item.author, item.gameVersion, item.format).filter { it.isNotBlank() }.joinToString(" · "),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.outline
    )
    if (item.summary.isNotBlank()) {
        Spacer(Modifier.height(8.dp))
        Text(item.summary, style = MaterialTheme.typography.bodyMedium)
    }
    Spacer(Modifier.height(12.dp))
    Text(I18n.t("content.projection_market.files"), fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(8.dp))
    if (item.files.isEmpty()) {
        Text(I18n.t("content.projection_market.no_file"), color = MaterialTheme.colorScheme.outline)
    } else {
        item.files.forEach { file ->
            Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(file.name.ifBlank { item.title }, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Button(onClick = { onDownload(file) }) {
                    Icon(Icons.Filled.Download, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(I18n.t("content.projection_market.install"))
                }
            }
        }
    }
    if (item.pageUrl.isNotBlank()) {
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = { openSite(item.pageUrl) }) {
            Text(I18n.t("content.projection_market.open_site"))
        }
    }
}

@Composable
private fun rememberProjectionImage(url: String): ImageBitmap? {
    var image by remember(url) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(url) {
        if (url.isBlank()) {
            image = null
            return@LaunchedEffect
        }
        image = withContext(Dispatchers.IO) {
            try {
                val bytes = com.pmcl.ui.util.SafeUrlFetcher.fetchBytes(url)
                decodeSampledBitmap(bytes, 640)
            } catch (_: Throwable) {
                null
            }
        }
    }
    return image
}

private fun sourceLabel(source: String): String = when (source) {
    ProjectionMarket.REDEN -> I18n.t("content.projection_market.source.reden")
    ProjectionMarket.MCS -> I18n.t("content.projection_market.source.mcs")
    else -> source
}

private fun openSite(url: String) {
    try {
        if (Desktop.isDesktopSupported()) Desktop.getDesktop().browse(URI(url))
    } catch (_: Throwable) {
    }
}
