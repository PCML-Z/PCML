package com.pmcl.ui.page

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import com.pmcl.ui.companion.CompanionPairPane
import com.pmcl.ui.companion.PairingManager
import com.pmcl.ui.companion.PmclHostServer
import com.pmcl.ui.viewmodel.LauncherViewModel

class CompanionHost(
    val pairing: PairingManager,
    val server: PmclHostServer,
)

val LocalCompanionHost = staticCompositionLocalOf<CompanionHost?> { null }

@Composable
actual fun CompanionPairSettings(@Suppress("UNUSED_PARAMETER") vm: LauncherViewModel) {
    val host = LocalCompanionHost.current ?: return
    CompanionPairPane(host.pairing, host.server, Modifier.fillMaxSize())
}
