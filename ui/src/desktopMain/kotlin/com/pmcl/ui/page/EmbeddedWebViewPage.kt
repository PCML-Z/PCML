package com.pmcl.ui.page

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pmcl.core.i18n.I18n
import com.pmcl.plugin.ComposableContent
import com.pmcl.plugin.WebViewPageFactories
import com.pmcl.plugin.WebViewPageFactory
import java.awt.Desktop
import java.net.URI

/**
 * 外部运行时插件（embed=web）的页面。
 *
 * 安装包不再带 JavaFX WebView。进入页面时用系统浏览器打开插件地址。
 */
@Composable
fun EmbeddedWebViewPage(url: String, modifier: Modifier = Modifier) {
    LaunchedEffect(url) {
        openInSystemBrowser(url)
    }

    Column(
        modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            I18n.t("wiki.external"),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (url.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                url,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.outline
            )
            Spacer(Modifier.height(12.dp))
            Button(onClick = { openInSystemBrowser(url) }) {
                Text(I18n.t("common.open"))
            }
        }
    }
}

/**
 * 把 [EmbeddedWebViewPage] 注册为全局工厂，供 `:core` 的 ExternalRuntimeBridge 取用。
 *
 * 必须在插件系统启用任何 `embed=web` 插件之前调用（`main()` 早期）。
 */
fun registerEmbeddedWebViewFactory() {
    WebViewPageFactories.register(
        WebViewPageFactory { url ->
            ComposableContent { EmbeddedWebViewPage(url) }
        }
    )
}

private fun openInSystemBrowser(url: String) {
    if (url.isBlank()) return
    runCatching {
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
            Desktop.getDesktop().browse(URI(url))
        }
    }
}
