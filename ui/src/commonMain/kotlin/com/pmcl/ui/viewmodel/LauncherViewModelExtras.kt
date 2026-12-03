package com.pmcl.ui.viewmodel

import com.pmcl.core.auth.Account
import com.pmcl.core.compliance.DownloadCompliance
import com.pmcl.core.gamecontent.WorldManager
import com.pmcl.core.i18n.I18n
import com.pmcl.core.launch.QuickPlay
import com.pmcl.core.modpack.ThirdPartyPackCatalog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.Files

fun LauncherViewModel.searchPackCatalog(source: String, query: String) {
    if (catalogBusy.value) return
    scope.launch {
        catalogBusy.value = true
        catalogReleases.value = emptyList()
        try {
            catalogPacks.value = withContext(Dispatchers.IO) {
                core.packCatalog().search(source, query)
            }
            _status.value = I18n.t("modpack.catalog_count", catalogPacks.value.size)
        } catch (e: Throwable) {
            catalogPacks.value = emptyList()
            _status.value = I18n.t("modpack.catalog_failed", e.message ?: I18n.t("common.unknown"))
        } finally {
            catalogBusy.value = false
        }
    }
}

fun LauncherViewModel.loadCatalogReleases(pack: ThirdPartyPackCatalog.Pack) {
    scope.launch {
        catalogBusy.value = true
        try {
            catalogReleases.value = withContext(Dispatchers.IO) { core.packCatalog().releases(pack) }
        } catch (e: Throwable) {
            catalogReleases.value = emptyList()
            _status.value = I18n.t("modpack.catalog_failed", e.message ?: I18n.t("common.unknown"))
        } finally {
            catalogBusy.value = false
        }
    }
}

fun LauncherViewModel.installCatalogPack(
    pack: ThirdPartyPackCatalog.Pack,
    release: ThirdPartyPackCatalog.Release
) {
    if (catalogBusy.value || modpackBusy.value) {
        _status.value = I18n.t("status.modpack_busy")
        return
    }
    scope.launch {
        catalogBusy.value = true
        try {
            val file = withContext(Dispatchers.IO) {
                val dest = config.getWorkDir().resolve("cache").resolve(
                    pack.source + "-" + pack.id.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".mrpack"
                )
                if (dest.parent != null) Files.createDirectories(dest.parent)
                core.packCatalog().buildMrpack(pack, release, dest) { message ->
                    _status.value = message
                }
            }
            importModpack(file.toString())
        } catch (e: Throwable) {
            _status.value = I18n.t("status.modpack_import_failed", e.message ?: I18n.t("common.unknown"))
        } finally {
            catalogBusy.value = false
        }
    }
}

fun LauncherViewModel.refreshDedicatedServers() {
    scope.launch {
        dedicatedServers.value = withContext(Dispatchers.IO) { core.dedicatedServers().list() }
    }
}

fun LauncherViewModel.installDedicatedServer(
    name: String, gameVersion: String, loader: String, loaderVersion: String,
    memoryMb: Int, acceptEula: Boolean
) {
    if (!acceptEula) {
        _status.value = I18n.t("servers.local.eula_required")
        return
    }
    scope.launch {
        _status.value = I18n.t("servers.local.installing")
        try {
            withContext(Dispatchers.IO) {
                core.dedicatedServers().install(name, gameVersion, loader, loaderVersion, memoryMb, true)
            }
            refreshDedicatedServers()
            _status.value = I18n.t("servers.local.installed", name)
        } catch (e: Throwable) {
            _status.value = I18n.t("servers.local.failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

fun LauncherViewModel.startDedicatedServer(id: String) {
    scope.launch {
        try {
            withContext(Dispatchers.IO) {
                core.dedicatedServers().start(id) { line ->
                    dedicatedLog.value = (dedicatedLog.value + "\n" + line).takeLast(12000)
                }
            }
            refreshDedicatedServers()
        } catch (e: Throwable) {
            _status.value = I18n.t("servers.local.failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

fun LauncherViewModel.stopDedicatedServer(id: String) {
    scope.launch {
        withContext(Dispatchers.IO) { core.dedicatedServers().stop(id) }
        refreshDedicatedServers()
    }
}

fun LauncherViewModel.deleteDedicatedServer(id: String) {
    scope.launch {
        try {
            withContext(Dispatchers.IO) { core.dedicatedServers().delete(id) }
            if (dedicatedLog.value.isNotEmpty()) dedicatedLog.value = ""
            refreshDedicatedServers()
        } catch (e: Throwable) {
            _status.value = I18n.t("servers.local.failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

fun LauncherViewModel.refreshRealms() {
    val account = _account.value
    if (account == null || account.type != Account.AccountType.MICROSOFT) {
        realmsWorlds.value = emptyList()
        realmInvites.value = emptyList()
        _status.value = I18n.t("servers.realms.need_microsoft")
        return
    }
    val version = selectedVersion.value ?: "1.20.1"
    scope.launch {
        try {
            val loaded = withContext(Dispatchers.IO) {
                core.realms().worlds(account, version) to core.realms().pending(account, version)
            }
            realmsWorlds.value = loaded.first
            realmInvites.value = loaded.second
        } catch (e: Throwable) {
            _status.value = I18n.t("servers.realms.failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

fun LauncherViewModel.joinRealm(id: Long) {
    if (DownloadCompliance.isServerConnectionRestricted()) {
        _status.value = I18n.t("servers.connection_restricted_notice")
        return
    }
    val account = _account.value
    if (account == null || account.type != Account.AccountType.MICROSOFT) {
        _status.value = I18n.t("servers.realms.need_microsoft")
        return
    }
    val version = selectedVersion.value
    if (version.isNullOrBlank()) {
        _status.value = I18n.t("status.version_select_first")
        return
    }
    scope.launch {
        try {
            val address = withContext(Dispatchers.IO) { core.realms().joinAddress(account, id, version) }
            if (QuickPlay.supports(version)) {
                launch(forcedVersionId = version, quickPlay = QuickPlay.realm(id.toString()))
            } else {
                val parsed = com.pmcl.core.gamecontent.GameServerList.parse(address, 25565)
                if (parsed == null) {
                    _status.value = I18n.t("servers.realms.failed", address)
                    return@launch
                }
                val name = realmsWorlds.value.find { it.id == id }?.name ?: "Realm"
                directConnectServer(name, parsed.host, parsed.port, false)
            }
        } catch (e: Throwable) {
            _status.value = I18n.t("servers.realms.failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

fun LauncherViewModel.loadRealmBackups(id: Long) {
    val account = _account.value ?: return
    val version = selectedVersion.value ?: "1.20.1"
    scope.launch {
        try {
            realmBackups.value = withContext(Dispatchers.IO) {
                core.realms().backups(account, id, version)
            }
        } catch (e: Throwable) {
            realmBackups.value = emptyList()
            _status.value = I18n.t("servers.realms.failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

fun LauncherViewModel.realmWorldDownload(realmId: Long, slot: Int) {
    val account = _account.value ?: return
    val version = selectedVersion.value ?: "1.20.1"
    scope.launch {
        try {
            realmBackupUrl.value = withContext(Dispatchers.IO) {
                core.realms().backupDownload(account, realmId, slot, version)
            }
        } catch (e: Throwable) {
            realmBackupUrl.value = ""
            _status.value = I18n.t("servers.realms.failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

fun LauncherViewModel.acceptRealmInvite(id: String) {
    val account = _account.value ?: return
    val version = selectedVersion.value ?: "1.20.1"
    scope.launch {
        try {
            withContext(Dispatchers.IO) { core.realms().accept(account, id, version) }
            refreshRealms()
        } catch (e: Throwable) {
            _status.value = I18n.t("servers.realms.failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

fun LauncherViewModel.inviteToRealm(realmId: Long, playerName: String) {
    val account = _account.value ?: return
    val version = selectedVersion.value ?: "1.20.1"
    scope.launch {
        try {
            withContext(Dispatchers.IO) {
                val uuid = core.realms().lookupUuid(account, playerName.trim())
                core.realms().invite(account, realmId, playerName.trim(), uuid, version)
            }
            _status.value = I18n.t("servers.realms.invited", playerName.trim())
        } catch (e: Throwable) {
            _status.value = I18n.t("servers.realms.failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

fun LauncherViewModel.quickPlayWorld(world: WorldManager.WorldInfo) {
    val saves = world.dir?.parent ?: return
    val owner = saves.parent
    val instancesRoot = config.workDir.resolve("instances").toAbsolutePath().normalize()
    val versionsRoot = config.versionsDir.toAbsolutePath().normalize()
    val ownerAbs = owner?.toAbsolutePath()?.normalize()
    val play = try {
        QuickPlay.world(world.name)
    } catch (e: IllegalArgumentException) {
        _status.value = e.message ?: I18n.t("world.quickplay_unsupported")
        return
    }
    when {
        ownerAbs != null && ownerAbs.parent == instancesRoot -> {
            val info = instances.value.find { it.instanceId == ownerAbs.fileName.toString() }
            val version = info?.baseVersionId
            if (info == null || version.isNullOrBlank() || !QuickPlay.supports(version)) {
                _status.value = I18n.t("world.quickplay_unsupported")
                return
            }
            launchInstance(info.instanceId, play)
        }
        ownerAbs != null && ownerAbs.parent == versionsRoot -> {
            val version = ownerAbs.fileName.toString()
            if (!QuickPlay.supports(version)) {
                _status.value = I18n.t("world.quickplay_unsupported")
                return
            }
            selectVersion(version)
            launch(forcedVersionId = version, quickPlay = play)
        }
        else -> {
            val version = selectedVersion.value
            if (version.isNullOrBlank() || !QuickPlay.supports(version)) {
                _status.value = I18n.t("world.quickplay_unsupported")
                return
            }
            val gameSaves = core.profileBuilder().resolveGameDirectory(version).resolve("saves")
                .toAbsolutePath().normalize()
            if (gameSaves != saves.toAbsolutePath().normalize()) {
                _status.value = I18n.t("world.quickplay_wrong_version")
                return
            }
            launch(forcedVersionId = version, quickPlay = play)
        }
    }
}

fun LauncherViewModel.refreshMicrosoftCapes() {
    val account = _account.value
    if (account == null || account.type != Account.AccountType.MICROSOFT) {
        microsoftCapes.value = emptyList()
        return
    }
    scope.launch {
        try {
            microsoftCapes.value = withContext(Dispatchers.IO) {
                skinManager.listMicrosoftCapes(account.accessToken)
            }
        } catch (e: Throwable) {
            _status.value = I18n.t("status.skin_upload_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

fun LauncherViewModel.activateMicrosoftCape(capeId: String) {
    val account = _account.value ?: return
    scope.launch {
        try {
            withContext(Dispatchers.IO) { skinManager.activateMicrosoftCape(account.accessToken, capeId) }
            refreshMicrosoftCapes()
            _status.value = I18n.t("accounts.cape_active")
        } catch (e: Throwable) {
            _status.value = I18n.t("status.skin_upload_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

fun LauncherViewModel.hideMicrosoftCape() {
    val account = _account.value ?: return
    scope.launch {
        try {
            withContext(Dispatchers.IO) { skinManager.hideMicrosoftCape(account.accessToken) }
            refreshMicrosoftCapes()
            _status.value = I18n.t("accounts.cape_hidden")
        } catch (e: Throwable) {
            _status.value = I18n.t("status.skin_upload_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}
