package com.pmcl.ui.page
import com.pmcl.ui.widget.islandPageClearance

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Home
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.pmcl.core.i18n.I18n
import com.pmcl.core.web.WikiBrowser
import com.pmcl.ui.viewmodel.LauncherViewModel

/** 默认首页 URL（"主页"按钮回到这里） */
private const val WIKI_HOME = "https://minecraft.wiki/"

/**
 * 将地址栏输入归一化为可加载的 URL。
 * - 已带 http(s)://：原样返回
 * - 形如域名（含 "." 且不含空格）：补 https://
 * - 其他：当作搜索词，走 WikiBrowser 搜索
 */
private fun normalizeInput(input: String): String {
    val t = input.trim()
    if (t.isEmpty()) return WIKI_HOME
    if (t.startsWith("http://", true) || t.startsWith("https://", true)) return t
    if (t.contains(".") && !t.contains(" ")) return "https://$t"
    return WikiBrowser.searchUrl(t)
}

/**
 * Wiki 页。地址栏和书签还在，页面用系统浏览器打开。
 */
@Composable
fun WikiPage(vm: LauncherViewModel) {
    val status by vm.status.collectAsState()
    var addressText by remember { mutableStateOf(WIKI_HOME) }
    var currentUrl by remember { mutableStateOf(WIKI_HOME) }
    val addressFocus = remember { FocusRequester() }

    fun open(raw: String) {
        val url = normalizeInput(raw)
        addressText = url
        currentUrl = url
        vm.openWikiUrl(url)
    }

    Column(Modifier.fillMaxSize().islandPageClearance()) {
        Surface(tonalElevation = 1.dp) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                NavIconButton(Icons.Filled.Home) { open(WIKI_HOME) }

                OutlinedTextField(
                    value = addressText,
                    onValueChange = { addressText = it },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 8.dp)
                        .focusRequester(addressFocus),
                    placeholder = { Text(I18n.t("wiki.search_placeholder")) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { open(addressText) })
                )

                IconButton(onClick = { open(addressText) }) {
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null)
                }
            }
        }

        Surface(tonalElevation = 0.dp) {
            val bookmarks = remember {
                listOf(
                    I18n.t("wiki.mc_wiki") to "https://minecraft.wiki/",
                    I18n.t("wiki.modrinth") to "https://modrinth.com/mods",
                    I18n.t("wiki.curseforge") to "https://www.curseforge.com/minecraft/mc-mods",
                    "Fabric Wiki" to "https://fabricmc.net/wiki/",
                    I18n.t("wiki.forge_docs") to "https://docs.minecraftforge.net/",
                    I18n.t("wiki.mojang") to "https://www.minecraft.net/"
                )
            }
            LazyRow(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(horizontal = 2.dp)
            ) {
                items(bookmarks, key = { it.second }) { (label, url) ->
                    AssistChip(
                        onClick = { open(url) },
                        label = { Text(label, style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    I18n.t("wiki.external"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                Button(onClick = { open(currentUrl) }) {
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(I18n.t("common.open"))
                }
            }
        }

        Surface(tonalElevation = 1.dp) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    status,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline,
                    maxLines = 1,
                    modifier = Modifier.weight(1f)
                )
                if (currentUrl.isNotBlank()) {
                    Text(
                        currentUrl,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

/** 圆形导航按钮。 */
@Composable
private fun NavIconButton(icon: ImageVector, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(36.dp)) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
    }
}
