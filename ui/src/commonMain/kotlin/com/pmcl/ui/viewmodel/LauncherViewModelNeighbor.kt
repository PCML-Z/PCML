package com.pmcl.ui.viewmodel

import com.pmcl.core.friend.FriendProtocol
import com.pmcl.core.gamecontent.WorldManager
import com.pmcl.core.i18n.I18n
import com.pmcl.core.launch.QuickPlay
import com.pmcl.core.neighbor.NeighborJump
import com.pmcl.core.version.MinecraftVersionIds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.Files

data class NeighborPlan(
    val card: FriendProtocol.NeighborJump,
    val missing: List<FriendProtocol.NeighborJump.Mod>,
    val manualNames: List<String>,
    val versionReady: Boolean
)

fun LauncherViewModel.neighborJump(world: WorldManager.WorldInfo) {
    val target = resolveNeighborTarget(world) ?: return
    scope.launch {
        _status.value = I18n.t("friend.neighbor.preparing")
        val built = withContext(Dispatchers.IO) { buildOffer(target, world) }
        if (built == null) {
            _status.value = I18n.t("world.quickplay_unsupported")
            return@launch
        }
        pendingNeighborOffer = built.first
        pendingNeighborMemory = built.second
        val play = if (QuickPlay.supports(target.versionId)) {
            try { QuickPlay.world(world.name) } catch (_: IllegalArgumentException) { null }
        } else null
        if (target.instanceId != null) launchInstance(target.instanceId, play)
        else launch(forcedVersionId = target.versionId, quickPlay = play)
        val connected = core.multiplayer().state ==
            com.pmcl.core.multiplayer.MultiplayerManager.State.CONNECTED
        if (connected) publishFriendMpSession() else createRoom()
        _status.value = I18n.t("friend.neighbor.sent", built.first.world)
    }
}

fun LauncherViewModel.neighborJumpRoom(room: com.pmcl.core.multiplayer.RoomStore.Room) {
    val memory = NeighborJump.room(config.workDir, room.id)
    if (memory == null || memory.versionId.isBlank()) {
        _status.value = I18n.t("friend.neighbor.no_record")
        return
    }
    scope.launch {
        _status.value = I18n.t("friend.neighbor.preparing")
        val modsDir = withContext(Dispatchers.IO) { modsDir(memory) }
        val offer = withContext(Dispatchers.IO) {
            val card = FriendProtocol.NeighborJump()
            card.world = memory.world.ifBlank { memory.folder }
            card.folder = memory.folder
            card.game = memory.game
            card.loader = memory.loader
            card.loaderVersion = memory.loaderVersion
            card.versionId = memory.versionId
            if (modsDir != null) {
                val mods = NeighborJump.fingerprint(modsDir)
                attachModrinth(mods)
                card.mods = mods
            }
            card
        }
        pendingNeighborOffer = offer
        pendingNeighborMemory = memory
        val play = if (memory.folder.isNotBlank() && QuickPlay.supports(memory.versionId)) {
            try { QuickPlay.world(memory.folder) } catch (_: IllegalArgumentException) { null }
        } else null
        if (memory.instanceId.isNotBlank()) launchInstance(memory.instanceId, play)
        else launch(forcedVersionId = memory.versionId, quickPlay = play)
        val connected = core.multiplayer().state ==
            com.pmcl.core.multiplayer.MultiplayerManager.State.CONNECTED
        if (connected) publishFriendMpSession() else joinSavedRoom(room)
        _status.value = I18n.t("friend.neighbor.sent", offer.world)
    }
}

fun LauncherViewModel.neighborAccept(card: FriendProtocol.NeighborJump) {
    scope.launch {
        val plan = withContext(Dispatchers.IO) { planFor(card) }
        val match = withContext(Dispatchers.IO) { matchingInstance(card) }
        if (match != null) {
            neighborPlan.value = null
            joinFriendMultiplayer(card.invitation, card.backend, "", 0)
            launchInstance(match)
            _status.value = I18n.t("friend.neighbor.same", card.world)
            return@launch
        }
        neighborPlan.value = plan
    }
}

fun LauncherViewModel.dismissNeighborPlan() {
    neighborPlan.value = null
}

fun LauncherViewModel.neighborInstall(card: FriendProtocol.NeighborJump) {
    neighborPlan.value = null
    if (card.invitation.isNotBlank()) {
        joinFriendMultiplayer(card.invitation, card.backend, "", 0)
    }
    scope.launch {
        _status.value = I18n.t("friend.neighbor.installing", card.world)
        try {
            val instanceId = withContext(Dispatchers.IO) { installOffer(card) }
            loadInstances()
            if (instanceId.isNotBlank()) launchInstance(instanceId)
            val manual = card.mods.count { it.url.isNullOrBlank() }
            _status.value = if (manual == 0) {
                I18n.t("friend.neighbor.installed", card.world)
            } else {
                I18n.t("friend.neighbor.manual", manual)
            }
        } catch (e: Throwable) {
            _status.value = I18n.t("friend.neighbor.failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

fun LauncherViewModel.refreshNeighborGuard() {
    neighborGuard.value = NeighborJump.guardSnapshot(config.workDir, System.currentTimeMillis()).isNotEmpty()
}

fun LauncherViewModel.restoreNeighborGuard() {
    scope.launch {
        try {
            val restored = withContext(Dispatchers.IO) {
                val id = NeighborJump.guardSnapshot(config.workDir, System.currentTimeMillis())
                if (id.isBlank()) return@withContext false
                core.timeMachine().restore(id, null, true, null)
                NeighborJump.clearGuard(config.workDir)
                true
            }
            neighborGuard.value = false
            _status.value = if (restored) I18n.t("friend.neighbor.restored")
            else I18n.t("friend.neighbor.restore_failed")
        } catch (e: Throwable) {
            _status.value = I18n.t("friend.neighbor.restore_failed")
        }
    }
}

suspend fun LauncherViewModel.guardModChange() {
    try {
        withContext(Dispatchers.IO) {
            val id = NeighborJump.pinBeforeChange(core.timeMachine())
            NeighborJump.writeGuard(config.workDir, id)
        }
        neighborGuard.value = true
    } catch (_: Throwable) {
        _status.value = I18n.t("friend.neighbor.guard_skipped")
    }
}

private data class NeighborTarget(
    val instanceId: String?,
    val versionId: String,
    val modsDir: java.nio.file.Path
)

private fun LauncherViewModel.resolveNeighborTarget(world: WorldManager.WorldInfo): NeighborTarget? {
    val saves = world.dir?.parent ?: return null
    val owner = saves.parent ?: return null
    val instancesRoot = config.workDir.resolve("instances").toAbsolutePath().normalize()
    val versionsRoot = config.versionsDir.toAbsolutePath().normalize()
    val ownerAbs = owner.toAbsolutePath().normalize()
    val modsDir = ownerAbs.resolve("mods")
    return when {
        ownerAbs.parent == instancesRoot -> {
            val info = instances.value.find { it.instanceId == ownerAbs.fileName.toString() }
            val version = info?.baseVersionId
            if (info == null || version.isNullOrBlank()) {
                _status.value = I18n.t("world.quickplay_unsupported")
                null
            } else NeighborTarget(info.instanceId, version, modsDir)
        }
        ownerAbs.parent == versionsRoot -> NeighborTarget(null, ownerAbs.fileName.toString(), modsDir)
        else -> {
            val version = selectedVersion.value
            if (version.isNullOrBlank()) {
                _status.value = I18n.t("world.quickplay_wrong_version")
                null
            } else {
                val gameSaves = core.profileBuilder().resolveGameDirectory(version).resolve("saves")
                    .toAbsolutePath().normalize()
                if (gameSaves != saves.toAbsolutePath().normalize()) {
                    _status.value = I18n.t("world.quickplay_wrong_version")
                    null
                } else NeighborTarget(null, version, modsDir)
            }
        }
    }
}

private fun LauncherViewModel.buildOffer(
    target: NeighborTarget,
    world: WorldManager.WorldInfo
): Pair<FriendProtocol.NeighborJump, NeighborJump.Memory>? {
    val jsonPath = config.versionsDir.resolve(target.versionId).resolve(target.versionId + ".json")
    val json = if (Files.isRegularFile(jsonPath)) Files.readString(jsonPath) else ""
    val loader = NeighborJump.detectLoader(target.versionId, json)
    val mods = NeighborJump.fingerprint(target.modsDir)
    attachModrinth(mods)
    val card = FriendProtocol.NeighborJump()
    card.world = world.displayName?.takeIf { it.isNotBlank() } ?: world.name
    card.folder = world.name
    card.game = NeighborJump.gameVersion(target.versionId)
    card.loader = loader[0]
    card.loaderVersion = loader[1]
    card.versionId = target.versionId
    card.mods = mods
    val memory = NeighborJump.Memory()
    memory.instanceId = target.instanceId ?: ""
    memory.versionId = target.versionId
    memory.folder = world.name
    memory.world = card.world
    memory.game = card.game
    memory.loader = card.loader
    memory.loaderVersion = card.loaderVersion
    return card to memory
}

private fun LauncherViewModel.attachModrinth(mods: List<FriendProtocol.NeighborJump.Mod>) {
    val client = core.modMarket().modrinthClient ?: return
    val hashes = mods.mapNotNull { it.sha1 }.filter { it.length == 40 }
    hashes.chunked(100).forEach { chunk ->
        try {
            NeighborJump.attachModrinth(mods, client.batchCheckBySha1(chunk))
        } catch (_: Throwable) {
        }
    }
}

private fun LauncherViewModel.modsDir(memory: NeighborJump.Memory): java.nio.file.Path? {
    if (memory.instanceId.isNotBlank()) {
        val info = instances.value.find { it.instanceId == memory.instanceId } ?: return null
        return info.instanceDir?.resolve("mods")
    }
    return core.profileBuilder().resolveGameDirectory(memory.versionId).resolve("mods")
}

private fun LauncherViewModel.matchingInstance(card: FriendProtocol.NeighborJump): String? {
    for (info in instances.value) {
        val dir = info.instanceDir?.resolve("mods") ?: continue
        val diff = NeighborJump.diff(card.mods, NeighborJump.fingerprint(dir))
        val game = NeighborJump.gameVersion(info.baseVersionId)
        if (diff.same() && (card.game.isBlank() || card.game == game)) return info.instanceId
    }
    return null
}

private fun LauncherViewModel.planFor(card: FriendProtocol.NeighborJump): NeighborPlan {
    val versionReady = card.versionId.isNotBlank() && Files.isRegularFile(
        config.versionsDir.resolve(card.versionId).resolve(card.versionId + ".json")
    ) || card.loaderVersion.isNotBlank()
    val manual = card.mods.filter { it.url.isNullOrBlank() }.map { it.name }
    return NeighborPlan(card, card.mods.filter { !it.url.isNullOrBlank() }, manual, versionReady)
}

private fun LauncherViewModel.installOffer(card: FriendProtocol.NeighborJump): String {
    val versionReady = card.versionId.isNotBlank() && Files.isRegularFile(
        config.versionsDir.resolve(card.versionId).resolve(card.versionId + ".json")
    )
    val name = ("比邻跳跃 " + card.world).take(40)
    if (!versionReady && card.loaderVersion.isBlank()) {
        throw java.io.IOException(I18n.t("friend.neighbor.need_version", card.game))
    }
    val base = if (versionReady) card.versionId else card.game
    val created = core.instances().createInstance(name, base, card.loader, card.loaderVersion)
    try {
        if (versionReady) {
            val modsDir = created.instanceDir.resolve("mods")
            Files.createDirectories(modsDir)
            for (mod in card.mods) {
                if (!NeighborJump.trustedModUrl(mod.url)) continue
                core.downloads().downloadToVerified(
                    mod.url, modsDir.resolve(mod.name), mod.sha1, null)
            }
        } else {
            val pack = config.workDir.resolve("cache").resolve("neighbor-jump.mrpack")
            NeighborJump.writeMrpack(card, pack)
            core.modpacks().importModpackIntoInstance(pack, created.instanceId) { _ -> }.join()
        }
        return created.instanceId
    } catch (e: Throwable) {
        try { core.instances().deleteInstance(created.instanceId) } catch (_: Throwable) {}
        throw e
    }
}
