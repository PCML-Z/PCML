package com.pmcl.ui.viewmodel

import com.pmcl.core.auth.Account
import com.pmcl.core.gamecontent.DatapackManager
import com.pmcl.core.gamecontent.OfflineSkinLibrary
import com.pmcl.core.gamecontent.VersionGameFiles
import com.pmcl.ui.page.readProjection
import com.pmcl.core.gamecontent.ResourcePackManager
import com.pmcl.core.gamecontent.ScreenshotManager
import com.pmcl.core.gamecontent.RecordingManager
import com.pmcl.core.gamecontent.ShaderPackManager
import com.pmcl.core.gamecontent.WorldManager
import com.pmcl.core.i18n.I18n
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path

data class ManagedProjection(
    val fileName: String,
    val title: String,
    val path: String,
    val source: String,
    val size: Long,
    val modified: Long,
    val summary: String
)

/**
 * M29 拆分：世界 / 截图 / 资源包 / 光影 / 数据包域。
 *
 * 状态字段保留在 LauncherViewModel（@PublishedApi internal），
 * UI 调用签名不变（需 import 扩展函数）。
 */

private fun LauncherViewModel.resourcePackManager(): ResourcePackManager {
    if (contentTarget.value != null) return ResourcePackManager(requireContentGameDir())
    return core.resourcePacks()
}

private fun LauncherViewModel.shaderPackManager(): ShaderPackManager {
    if (contentTarget.value != null) return ShaderPackManager(requireContentGameDir())
    return core.shaderPacks()
}

private fun LauncherViewModel.refreshResourcePacksIn(dir: Path, source: String, stamp: Long) {
    scope.launch {
        try {
            val packs = withContext(Dispatchers.IO) {
                resourcePackManager().list(dir, source)
            }
            if (!contentScanCurrent(stamp)) return@launch
            _resourcePacks.value = packs
            _status.value = I18n.t("status.resource_packs_scanned", packs.size)
        } catch (e: Throwable) {
            _status.value = I18n.t("status.scan_resource_packs_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

private fun LauncherViewModel.refreshShaderPacksIn(dir: Path, source: String, stamp: Long) {
    scope.launch {
        try {
            val packs = withContext(Dispatchers.IO) {
                shaderPackManager().list(dir, source)
            }
            if (!contentScanCurrent(stamp)) return@launch
            _shaderPacks.value = packs
            _status.value = I18n.t("status.shader_packs_scanned", packs.size)
        } catch (e: Throwable) {
            _status.value = I18n.t("status.scan_shader_packs_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

@PublishedApi
internal fun LauncherViewModel.contentSourceLabelFor(dir: java.nio.file.Path, subDirName: String): String {
    if (dir == config.getWorkDir().resolve(subDirName)) return "全局"
    val parent = dir.parent
    if (parent != null) {
        val grandName = parent.parent?.fileName?.toString()?.lowercase()
        if (grandName == "versions" || grandName == "instances") {
            return parent.fileName?.toString() ?: "版本"
        }
    }
    return "系统"
}

// ============ 世界管理 ============

/** 数据包页只列出当前内容目标里的存档。 */
fun LauncherViewModel.refreshContentWorlds() {
    val stamp = contentScanStamp()
    val saves = contentGameDir()?.resolve("saves")
    if (saves == null) {
        if (contentTarget.value != null && contentScanCurrent(stamp)) _contentWorlds.value = emptyList()
        return
    }
    scope.launch {
        try {
            val list = withContext(Dispatchers.IO) {
                core.worlds().listWorlds(saves, saves.parent?.fileName?.toString() ?: "")
            }
            if (!contentScanCurrent(stamp)) return@launch
            _contentWorlds.value = list
            _status.value = I18n.t("status.worlds_scanned", list.size)
        } catch (e: Throwable) {
            _status.value = I18n.t("status.scan_worlds_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

fun LauncherViewModel.refreshWorlds() {
    scope.launch {
        try {
            val list = withContext(Dispatchers.IO) {
                val all = mutableListOf<WorldManager.WorldInfo>()
                val seenPaths = mutableSetOf<String>()
                val savesDirs = mutableListOf<Pair<Path, String>>()
                // 1. PMCL 工作目录的 saves
                savesDirs.add(config.getWorkDir().resolve("saves") to "PMCL")
                // 2. 系统所有 Minecraft 根目录的 saves（HMCL / 官方启动器）
                for (mcDir in com.pmcl.core.version.VersionManager.detectAllMinecraftVersionsDirs()) {
                    val mcRoot = mcDir.parent
                    if (mcRoot != null) savesDirs.add(mcRoot.resolve("saves") to "外部启动器")
                }
                // 3. 每个版本目录下的 saves（整合包结构：versions/<id>/saves/）
                val allVersionsDirs = mutableListOf<Path>()
                allVersionsDirs.add(config.getVersionsDir())
                allVersionsDirs.addAll(com.pmcl.core.version.VersionManager.detectAllMinecraftVersionsDirs())
                for (versionsDir in allVersionsDirs) {
                    val versionsFile = versionsDir.toFile()
                    if (!versionsFile.isDirectory) continue
                    val subDirs = versionsFile.listFiles { f -> f.isDirectory } ?: continue
                    for (subDir in subDirs) {
                        val versionSaves = subDir.toPath().resolve("saves")
                        savesDirs.add(versionSaves to subDir.name)
                    }
                }
                // 4. 版本隔离目录下的 saves（instances/<id>/saves/）
                val instancesDir = config.getWorkDir().resolve("instances")
                val instancesFile = instancesDir.toFile()
                if (instancesFile.isDirectory) {
                    val instDirs = instancesFile.listFiles { f -> f.isDirectory } ?: emptyArray()
                    for (instDir in instDirs) {
                        val instSaves = instDir.toPath().resolve("saves")
                        savesDirs.add(instSaves to instDir.name)
                    }
                }
                // 扫描所有 saves 目录，按绝对路径去重
                val wm = core.worlds()
                val diag = StringBuilder()
                diag.append("savesDirs.size = ${savesDirs.size}\n")
                for ((savesDir, source) in savesDirs) {
                    try {
                        val part = wm.listWorlds(savesDir, source)
                        for (w in part) {
                            if (seenPaths.add(w.dir.toAbsolutePath().toString())) all.add(w)
                        }
                        diag.append("[$savesDir] → ${part.size} worlds (exists=${java.nio.file.Files.isDirectory(savesDir)})\n")
                    } catch (t: Throwable) {
                        diag.append("[$savesDir] → 异常: ${t.javaClass.simpleName}: ${t.message}\n")
                    }
                }
                diag.append("TOTAL = ${all.size} worlds\n")
                System.err.println("[refreshWorlds] $diag")
                all
            }
            _worlds.value = list
            _status.value = I18n.t("status.worlds_scanned", list.size)
        } catch (e: Throwable) {
            _status.value = I18n.t("status.scan_worlds_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

fun LauncherViewModel.backupWorld(world: WorldManager.WorldInfo): Job {
    return scope.launch {
        try {
            _status.value = I18n.t("status.backing_up", world.name)
            val zip = withContext(Dispatchers.IO) { core.worlds().backup(world) }
            _status.value = I18n.t("status.world_backed_up", zip.fileName.toString())
        } catch (e: Throwable) {
            _status.value = I18n.t("status.backup_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

/** 打开某个世界所在文件夹 */
fun LauncherViewModel.openWorldFolder(world: WorldManager.WorldInfo) {
    openDir(world.dir.toFile())
}

fun LauncherViewModel.deleteWorld(world: WorldManager.WorldInfo) {
    scope.launch {
        try {
            withContext(Dispatchers.IO) { core.worlds().delete(world) }
            _status.value = I18n.t("status.world_deleted", world.name)
            refreshWorlds()
        } catch (e: Throwable) {
            _status.value = I18n.t("status.delete_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

/** 列出指定世界的所有备份文件 */
suspend fun LauncherViewModel.listBackups(worldName: String): List<java.nio.file.Path> {
    return withContext(Dispatchers.IO) {
        try {
            core.worlds().listBackups(worldName)
        } catch (e: Throwable) {
            emptyList()
        }
    }
}

/** 从备份 zip 恢复世界（覆盖现有同名世界） */
fun LauncherViewModel.restoreWorld(zipFile: java.nio.file.Path, worldName: String) {
    scope.launch {
        try {
            withContext(Dispatchers.IO) { core.worlds().restore(zipFile, worldName) }
            _status.value = I18n.t("status.world_restored", worldName)
            refreshWorlds()
        } catch (e: Throwable) {
            _status.value = I18n.t("status.restore_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

/** 从 zip 导入世界（世界名取自 zip 文件名） */
fun LauncherViewModel.importWorld(zipFile: java.nio.file.Path) {
    scope.launch {
        try {
            withContext(Dispatchers.IO) { core.worlds().importWorld(zipFile) }
            _status.value = I18n.t("status.world_imported", zipFile.fileName.toString())
            refreshWorlds()
        } catch (e: Throwable) {
            _status.value = I18n.t("status.import_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

// ============ 截图 ============

fun LauncherViewModel.refreshScreenshots() {
    scope.launch {
        try {
            val list = withContext(Dispatchers.IO) {
                val all = mutableListOf<ScreenshotManager.Screenshot>()
                val seenPaths = mutableSetOf<String>()
                val shotDirs = mutableListOf<Pair<Path, String>>()
                // 1. PMCL 工作目录的 screenshots
                shotDirs.add(config.getWorkDir().resolve("screenshots") to "PMCL")
                // 2. 系统所有 Minecraft 根目录的 screenshots（HMCL / 官方启动器）
                for (mcDir in com.pmcl.core.version.VersionManager.detectAllMinecraftVersionsDirs()) {
                    val mcRoot = mcDir.parent
                    if (mcRoot != null) shotDirs.add(mcRoot.resolve("screenshots") to "外部启动器")
                }
                // 3. 每个版本目录下的 screenshots（整合包结构：versions/<id>/screenshots/）
                val allVersionsDirs = mutableListOf<Path>()
                allVersionsDirs.add(config.getVersionsDir())
                allVersionsDirs.addAll(com.pmcl.core.version.VersionManager.detectAllMinecraftVersionsDirs())
                for (versionsDir in allVersionsDirs) {
                    val versionsFile = versionsDir.toFile()
                    if (!versionsFile.isDirectory) continue
                    val subDirs = versionsFile.listFiles { f -> f.isDirectory } ?: continue
                    for (subDir in subDirs) {
                        val versionShots = subDir.toPath().resolve("screenshots")
                        shotDirs.add(versionShots to subDir.name)
                    }
                }
                // 4. 版本隔离目录下的 screenshots（instances/<id>/screenshots/）
                val instancesDir = config.getWorkDir().resolve("instances")
                val instancesFile = instancesDir.toFile()
                if (instancesFile.isDirectory) {
                    val instDirs = instancesFile.listFiles { f -> f.isDirectory } ?: emptyArray()
                    for (instDir in instDirs) {
                        val instShots = instDir.toPath().resolve("screenshots")
                        shotDirs.add(instShots to instDir.name)
                    }
                }
                // 扫描所有 screenshots 目录，按绝对路径去重
                val sm = core.screenshots()
                val diag = StringBuilder()
                diag.append("shotDirs.size = ${shotDirs.size}\n")
                for ((shotDir, source) in shotDirs) {
                    try {
                        val part = sm.list(shotDir, source)
                        for (s in part) {
                            if (seenPaths.add(s.path.toAbsolutePath().toString())) all.add(s)
                        }
                        diag.append("[$shotDir] → ${part.size} shots (exists=${java.nio.file.Files.isDirectory(shotDir)})\n")
                    } catch (t: Throwable) {
                        diag.append("[$shotDir] → 异常: ${t.javaClass.simpleName}: ${t.message}\n")
                    }
                }
                // 合并后再次按修改时间倒序
                all.sortByDescending { it.modified }
                diag.append("TOTAL = ${all.size} shots\n")
                System.err.println("[refreshScreenshots] $diag")
                all
            }
            _screenshots.value = list
            _status.value = I18n.t("status.screenshots_scanned", list.size)
        } catch (e: Throwable) {
            _status.value = I18n.t("status.scan_screenshots_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

fun LauncherViewModel.deleteScreenshot(shot: ScreenshotManager.Screenshot) {
    scope.launch {
        try {
            withContext(Dispatchers.IO) { core.screenshots().delete(shot) }
            _status.value = I18n.t("status.screenshot_deleted", shot.name)
            refreshScreenshots()
        } catch (e: Throwable) {
            _status.value = I18n.t("status.delete_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

/** 批量删除截图 */
fun LauncherViewModel.deleteScreenshots(shots: List<ScreenshotManager.Screenshot>) {
    if (shots.isEmpty()) return
    scope.launch {
        try {
            var ok = 0
            withContext(Dispatchers.IO) {
                for (shot in shots) {
                    try {
                        core.screenshots().delete(shot)
                        ok++
                    } catch (_: Throwable) {
                        // 单个失败继续删其余
                    }
                }
            }
            _status.value = I18n.t("status.screenshots_deleted", ok)
            refreshScreenshots()
        } catch (e: Throwable) {
            _status.value = I18n.t("status.delete_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

/** 复制截图到系统剪贴板（作为图片） */
fun LauncherViewModel.copyScreenshotToClipboard(shot: ScreenshotManager.Screenshot) {
    scope.launch {
        try {
            withContext(Dispatchers.IO) {
                val img = javax.imageio.ImageIO.read(shot.getPath().toFile())
                if (img != null) {
                    val selection = object : java.awt.datatransfer.Transferable {
                        override fun getTransferDataFlavors() = arrayOf(java.awt.datatransfer.DataFlavor.imageFlavor)
                        override fun isDataFlavorSupported(f: java.awt.datatransfer.DataFlavor) =
                            f == java.awt.datatransfer.DataFlavor.imageFlavor
                        override fun getTransferData(f: java.awt.datatransfer.DataFlavor): Any {
                            if (f != java.awt.datatransfer.DataFlavor.imageFlavor)
                                throw java.awt.datatransfer.UnsupportedFlavorException(f)
                            return img
                        }
                    }
                    java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(selection, null)
                }
            }
            _status.value = I18n.t("status.screenshot_copied", shot.name)
        } catch (e: Throwable) {
            _status.value = I18n.t("status.copy_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

/** 导出多张截图为 ZIP 文件 */
fun LauncherViewModel.exportScreenshotsZip(shots: List<ScreenshotManager.Screenshot>, targetPath: String) {
    scope.launch {
        try {
            withContext(Dispatchers.IO) {
                java.nio.file.Files.newOutputStream(java.nio.file.Paths.get(targetPath)).use { fos ->
                    java.util.zip.ZipOutputStream(fos).use { zos ->
                        val usedNames = mutableSetOf<String>()
                        for (shot in shots) {
                            var name = shot.getName()
                            while (!usedNames.add(name)) {
                                val dot = name.lastIndexOf('.')
                                name = if (dot > 0) name.substring(0, dot) + "_1" + name.substring(dot)
                                       else name + "_1"
                            }
                            zos.putNextEntry(java.util.zip.ZipEntry(name))
                            java.nio.file.Files.copy(shot.getPath(), zos)
                            zos.closeEntry()
                        }
                    }
                }
            }
            _status.value = I18n.t("status.screenshots_exported", shots.size, targetPath)
        } catch (e: Throwable) {
            _status.value = I18n.t("status.export_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

// ============ 录屏 ============

fun LauncherViewModel.refreshRecordings() {
    scope.launch {
        try {
            val list = withContext(Dispatchers.IO) {
                val directories = linkedMapOf<Path, String>()
                fun addRoot(root: Path?, source: String) {
                    if (root == null) return
                    directories.putIfAbsent(root.resolve("recordings").toAbsolutePath().normalize(), source)
                    directories.putIfAbsent(root.resolve("videos").toAbsolutePath().normalize(), source)
                }

                addRoot(config.getWorkDir(), "PMCL")
                val versionsDirs = linkedSetOf<Path>()
                versionsDirs.add(config.getVersionsDir())
                versionsDirs.addAll(com.pmcl.core.version.VersionManager.detectAllMinecraftVersionsDirs())
                for (versionsDir in versionsDirs) {
                    addRoot(versionsDir.parent, "外部启动器")
                    val children = versionsDir.toFile().listFiles { file -> file.isDirectory } ?: emptyArray()
                    for (child in children) addRoot(child.toPath(), child.name)
                }
                val instances = config.getWorkDir().resolve("instances").toFile()
                    .listFiles { file -> file.isDirectory } ?: emptyArray()
                for (instance in instances) addRoot(instance.toPath(), instance.name)

                val seen = mutableSetOf<String>()
                val all = mutableListOf<RecordingManager.Recording>()
                val manager = core.recordings()
                for ((directory, source) in directories) {
                    try {
                        for (recording in manager.list(directory, source)) {
                            val key = recording.path.toAbsolutePath().normalize().toString()
                            if (seen.add(key)) all.add(recording)
                        }
                    } catch (_: Throwable) {
                        // 单个来源不可读时继续扫描其它实例。
                    }
                }
                all.sortedByDescending { it.modified }
            }
            _recordings.value = list
            _status.value = I18n.t("status.recordings_scanned", list.size)
        } catch (e: Throwable) {
            _status.value = I18n.t("status.scan_recordings_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

fun LauncherViewModel.importRecordings(paths: List<String>) {
    if (paths.isEmpty()) return
    scope.launch {
        try {
            val imported = withContext(Dispatchers.IO) {
                paths.count { path ->
                    try {
                        core.recordings().importRecording(java.nio.file.Paths.get(path))
                        true
                    } catch (_: Throwable) {
                        false
                    }
                }
            }
            _status.value = I18n.t("status.recordings_imported", imported)
            refreshRecordings()
        } catch (e: Throwable) {
            _status.value = I18n.t("status.import_recordings_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

fun LauncherViewModel.deleteRecording(recording: RecordingManager.Recording) {
    scope.launch {
        try {
            withContext(Dispatchers.IO) { core.recordings().delete(recording) }
            _status.value = I18n.t("status.recording_deleted", recording.name)
            refreshRecordings()
        } catch (e: Throwable) {
            _status.value = I18n.t("status.delete_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

fun LauncherViewModel.deleteRecordings(recordings: List<RecordingManager.Recording>) {
    if (recordings.isEmpty()) return
    scope.launch {
        val deleted = withContext(Dispatchers.IO) {
            recordings.count { recording ->
                try {
                    core.recordings().delete(recording)
                    true
                } catch (_: Throwable) {
                    false
                }
            }
        }
        _status.value = I18n.t("status.recordings_deleted", deleted)
        refreshRecordings()
    }
}

fun LauncherViewModel.openRecording(recording: RecordingManager.Recording) {
    scope.launch {
        try {
            withContext(Dispatchers.IO) {
                val file = recording.path.toFile()
                if (!file.isFile) throw java.io.IOException("File not found")
                java.awt.Desktop.getDesktop().open(file)
            }
        } catch (e: Throwable) {
            _status.value = I18n.t("status.open_recording_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

fun LauncherViewModel.openRecordingFolder(recording: RecordingManager.Recording) {
    val parent = recording.path.parent?.toFile()
    if (parent == null) {
        _status.value = I18n.t("status.open_dir_failed", I18n.t("common.unknown"))
        return
    }
    openDir(parent)
}

fun LauncherViewModel.openRecordingsDir() {
    scope.launch {
        try {
            val directory = withContext(Dispatchers.IO) {
                java.nio.file.Files.createDirectories(core.recordings().recordingsDir).toFile()
            }
            openDir(directory)
        } catch (e: Throwable) {
            _status.value = I18n.t("status.open_dir_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

// ============ 资源包 ============

fun LauncherViewModel.refreshResourcePacks() {
    val stamp = contentScanStamp()
    if (contentTarget.value != null) {
        val game = contentGameDir()
        if (game == null) {
            if (contentScanCurrent(stamp)) _resourcePacks.value = emptyList()
            return
        }
        refreshResourcePacksIn(game.resolve("resourcepacks"), game.fileName?.toString() ?: "", stamp)
        return
    }
    scope.launch {
        try {
            val list = withContext(Dispatchers.IO) {
                val all = mutableListOf<ResourcePackManager.Pack>()
                val seen = mutableSetOf<String>()
                val dirs = mutableListOf<java.nio.file.Path>()
                // 1. PMCL 全局 resourcepacks
                dirs.add(config.getWorkDir().resolve("resourcepacks"))
                // 2. 系统 .minecraft/resourcepacks
                for (mcDir in com.pmcl.core.version.VersionManager.detectAllMinecraftVersionsDirs()) {
                    val mcRoot = mcDir.parent
                    if (mcRoot != null) dirs.add(mcRoot.resolve("resourcepacks"))
                }
                // 3. 版本隔离 versions/<id>/resourcepacks
                val versionsDirs = mutableListOf<java.nio.file.Path>()
                versionsDirs.add(config.getVersionsDir())
                versionsDirs.addAll(com.pmcl.core.version.VersionManager.detectAllMinecraftVersionsDirs())
                for (vd in versionsDirs) {
                    val vf = vd.toFile()
                    if (!vf.isDirectory) continue
                    val subs = vf.listFiles { f -> f.isDirectory } ?: continue
                    for (sub in subs) dirs.add(sub.toPath().resolve("resourcepacks"))
                }
                // 4. 实例 instances/<id>/resourcepacks
                val instDir = config.getWorkDir().resolve("instances")
                if (instDir.toFile().isDirectory) {
                    val insts = instDir.toFile().listFiles { f -> f.isDirectory } ?: emptyArray()
                    for (inst in insts) dirs.add(inst.toPath().resolve("resourcepacks"))
                }
                // 扫描所有目录；单目录失败不阻断，但汇总给 UI
                var dirErrors = 0
                for (dir in dirs) {
                    try {
                        val sourceLabel = contentSourceLabelFor(dir, "resourcepacks")
                        val part = resourcePackManager().list(dir, sourceLabel)
                        for (p in part) {
                            val key = "$dir/${p.name}"
                            if (seen.add(key)) all.add(p)
                        }
                    } catch (t: Throwable) {
                        if (t is kotlinx.coroutines.CancellationException) throw t
                        dirErrors++
                        System.err.println("[VM] 资源包目录扫描失败 $dir: ${t.message}")
                    }
                }
                Pair(all, dirErrors)
            }
            if (!contentScanCurrent(stamp)) return@launch
            _resourcePacks.value = list.first
            _status.value = if (list.second > 0) {
                I18n.t("status.resource_packs_scanned_partial", list.first.size, list.second)
            } else {
                I18n.t("status.resource_packs_scanned", list.first.size)
            }
        } catch (e: Throwable) {
            _status.value = I18n.t("status.scan_resource_packs_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

fun LauncherViewModel.enableResourcePack(pack: ResourcePackManager.Pack) {
    scope.launch {
        val feedbackGeneration =
            beginContentToggleFeedback(ContentToggleKind.RESOURCE_PACK, pack.name, enabled = true)
        try {
            withContext(Dispatchers.IO) { resourcePackManager().enable(pack.name) }
            _status.value = I18n.t("status.resource_pack_enabled", pack.name)
            refreshResourcePacks()
            finishContentToggleFeedback(feedbackGeneration, succeeded = true)
        } catch (e: Throwable) {
            _status.value = I18n.t("status.enable_failed", e.message ?: I18n.t("common.unknown"))
            finishContentToggleFeedback(feedbackGeneration, succeeded = false)
        }
    }
}

fun LauncherViewModel.disableResourcePack(pack: ResourcePackManager.Pack) {
    scope.launch {
        val feedbackGeneration =
            beginContentToggleFeedback(ContentToggleKind.RESOURCE_PACK, pack.name, enabled = false)
        try {
            withContext(Dispatchers.IO) { resourcePackManager().disable(pack.name) }
            _status.value = I18n.t("status.resource_pack_disabled", pack.name)
            refreshResourcePacks()
            finishContentToggleFeedback(feedbackGeneration, succeeded = true)
        } catch (e: Throwable) {
            _status.value = I18n.t("status.disable_failed", e.message ?: I18n.t("common.unknown"))
            finishContentToggleFeedback(feedbackGeneration, succeeded = false)
        }
    }
}

fun LauncherViewModel.deleteResourcePack(pack: ResourcePackManager.Pack) {
    scope.launch {
        try {
            withContext(Dispatchers.IO) { resourcePackManager().delete(pack) }
            _status.value = I18n.t("status.resource_pack_deleted", pack.name)
            refreshResourcePacks()
        } catch (e: Throwable) {
            _status.value = I18n.t("status.delete_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

/** 导入资源包文件到 resourcepacks 目录 */
fun LauncherViewModel.importResourcePack(filePath: String) {
    scope.launch {
        try {
            val fileName = withContext(Dispatchers.IO) {
                val src = java.nio.file.Paths.get(filePath)
                val targetDir = resourcePackManager().resourcePacksDir
                java.nio.file.Files.createDirectories(targetDir)
                val target = targetDir.resolve(src.fileName)
                java.nio.file.Files.copy(src, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                src.fileName.toString()
            }
            _status.value = I18n.t("status.resource_pack_imported", fileName)
            refreshResourcePacks()
        } catch (e: Throwable) {
            _status.value = I18n.t("status.import_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

/** 批量启用资源包 */
fun LauncherViewModel.batchEnableResourcePacks(packs: List<ResourcePackManager.Pack>) {
    scope.launch {
        try {
            var ok = 0; var fail = 0
            withContext(Dispatchers.IO) {
                for (pack in packs) {
                    try {
                        resourcePackManager().enable(pack.name)
                        ok++
                    } catch (t: Throwable) {
                        fail++
                        System.err.println("[VM] batchEnableResourcePacks 失败 ${pack.name}: ${t.message}")
                    }
                }
            }
            _status.value = batchResultStatus("status.batch_enabled_resource_packs", ok, fail, packs.size)
            refreshResourcePacks()
        } catch (e: Throwable) {
            _status.value = I18n.t("status.batch_enable_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

/** 批量禁用资源包 */
fun LauncherViewModel.batchDisableResourcePacks(packs: List<ResourcePackManager.Pack>) {
    scope.launch {
        try {
            var ok = 0; var fail = 0
            withContext(Dispatchers.IO) {
                for (pack in packs) {
                    try {
                        resourcePackManager().disable(pack.name)
                        ok++
                    } catch (t: Throwable) {
                        fail++
                        System.err.println("[VM] batchDisableResourcePacks 失败 ${pack.name}: ${t.message}")
                    }
                }
            }
            _status.value = batchResultStatus("status.batch_disabled_resource_packs", ok, fail, packs.size)
            refreshResourcePacks()
        } catch (e: Throwable) {
            _status.value = I18n.t("status.batch_disable_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

/** 批量删除资源包 */
fun LauncherViewModel.batchDeleteResourcePacks(packs: List<ResourcePackManager.Pack>) {
    scope.launch {
        try {
            var ok = 0; var fail = 0
            withContext(Dispatchers.IO) {
                for (pack in packs) {
                    try {
                        resourcePackManager().delete(pack)
                        ok++
                    } catch (t: Throwable) {
                        fail++
                        System.err.println("[VM] batchDeleteResourcePacks 失败 ${pack.name}: ${t.message}")
                    }
                }
            }
            _status.value = batchResultStatus("status.batch_deleted_resource_packs", ok, fail, packs.size)
            refreshResourcePacks()
        } catch (e: Throwable) {
            _status.value = I18n.t("status.batch_delete_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

// ============ 光影包 ============

fun LauncherViewModel.refreshShaderPacks() {
    val stamp = contentScanStamp()
    if (contentTarget.value != null) {
        val game = contentGameDir()
        if (game == null) {
            if (contentScanCurrent(stamp)) _shaderPacks.value = emptyList()
            return
        }
        refreshShaderPacksIn(game.resolve("shaderpacks"), game.fileName?.toString() ?: "", stamp)
        return
    }
    scope.launch {
        try {
            val list = withContext(Dispatchers.IO) {
                val all = mutableListOf<ShaderPackManager.ShaderPack>()
                val seen = mutableSetOf<String>()
                val dirs = mutableListOf<java.nio.file.Path>()
                // 1. PMCL 全局 shaderpacks
                dirs.add(config.getWorkDir().resolve("shaderpacks"))
                // 2. 系统 .minecraft/shaderpacks
                for (mcDir in com.pmcl.core.version.VersionManager.detectAllMinecraftVersionsDirs()) {
                    val mcRoot = mcDir.parent
                    if (mcRoot != null) dirs.add(mcRoot.resolve("shaderpacks"))
                }
                // 3. 版本隔离 versions/<id>/shaderpacks
                val versionsDirs = mutableListOf<java.nio.file.Path>()
                versionsDirs.add(config.getVersionsDir())
                versionsDirs.addAll(com.pmcl.core.version.VersionManager.detectAllMinecraftVersionsDirs())
                for (vd in versionsDirs) {
                    val vf = vd.toFile()
                    if (!vf.isDirectory) continue
                    val subs = vf.listFiles { f -> f.isDirectory } ?: continue
                    for (sub in subs) dirs.add(sub.toPath().resolve("shaderpacks"))
                }
                // 4. 实例 instances/<id>/shaderpacks
                val instDir = config.getWorkDir().resolve("instances")
                if (instDir.toFile().isDirectory) {
                    val insts = instDir.toFile().listFiles { f -> f.isDirectory } ?: emptyArray()
                    for (inst in insts) dirs.add(inst.toPath().resolve("shaderpacks"))
                }
                var dirErrors = 0
                for (dir in dirs) {
                    try {
                        val sourceLabel = contentSourceLabelFor(dir, "shaderpacks")
                        val part = shaderPackManager().list(dir, sourceLabel)
                        for (p in part) {
                            val key = "$dir/${p.name}"
                            if (seen.add(key)) all.add(p)
                        }
                    } catch (t: Throwable) {
                        if (t is kotlinx.coroutines.CancellationException) throw t
                        dirErrors++
                        System.err.println("[VM] 光影包目录扫描失败 $dir: ${t.message}")
                    }
                }
                Pair(all, dirErrors)
            }
            if (!contentScanCurrent(stamp)) return@launch
            _shaderPacks.value = list.first
            _status.value = if (list.second > 0) {
                I18n.t("status.shader_packs_scanned_partial", list.first.size, list.second)
            } else {
                I18n.t("status.shader_packs_scanned", list.first.size)
            }
        } catch (e: Throwable) {
            _status.value = I18n.t("status.scan_shader_packs_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

fun LauncherViewModel.enableShaderPack(pack: ShaderPackManager.ShaderPack) {
    scope.launch {
        val feedbackGeneration =
            beginContentToggleFeedback(ContentToggleKind.SHADER, pack.name, enabled = true)
        try {
            withContext(Dispatchers.IO) { shaderPackManager().enable(pack.name) }
            _status.value = I18n.t("status.shader_pack_enabled", pack.name)
            refreshShaderPacks()
            finishContentToggleFeedback(feedbackGeneration, succeeded = true)
        } catch (e: Throwable) {
            _status.value = I18n.t("status.enable_failed", e.message ?: I18n.t("common.unknown"))
            finishContentToggleFeedback(feedbackGeneration, succeeded = false)
        }
    }
}

fun LauncherViewModel.disableShaderPack(pack: ShaderPackManager.ShaderPack) {
    scope.launch {
        val feedbackGeneration =
            beginContentToggleFeedback(ContentToggleKind.SHADER, pack.name, enabled = false)
        try {
            withContext(Dispatchers.IO) { shaderPackManager().disable(pack.name) }
            _status.value = I18n.t("status.shader_pack_disabled", pack.name)
            refreshShaderPacks()
            finishContentToggleFeedback(feedbackGeneration, succeeded = true)
        } catch (e: Throwable) {
            _status.value = I18n.t("status.disable_failed", e.message ?: I18n.t("common.unknown"))
            finishContentToggleFeedback(feedbackGeneration, succeeded = false)
        }
    }
}

fun LauncherViewModel.deleteShaderPack(pack: ShaderPackManager.ShaderPack) {
    scope.launch {
        try {
            withContext(Dispatchers.IO) { shaderPackManager().delete(pack) }
            _status.value = I18n.t("status.shader_pack_deleted", pack.name)
            refreshShaderPacks()
        } catch (e: Throwable) {
            _status.value = I18n.t("status.delete_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

/** 导入光影包文件到 shaderpacks 目录 */
fun LauncherViewModel.importShaderPack(filePath: String) {
    scope.launch {
        try {
            val fileName = withContext(Dispatchers.IO) {
                val src = java.nio.file.Paths.get(filePath)
                val targetDir = shaderPackManager().shaderPacksDir
                java.nio.file.Files.createDirectories(targetDir)
                val target = targetDir.resolve(src.fileName)
                java.nio.file.Files.copy(src, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                src.fileName.toString()
            }
            _status.value = I18n.t("status.shader_pack_imported", fileName)
            refreshShaderPacks()
        } catch (e: Throwable) {
            _status.value = I18n.t("status.import_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

/** 批量启用光影包 */
fun LauncherViewModel.batchEnableShaderPacks(packs: List<ShaderPackManager.ShaderPack>) {
    scope.launch {
        try {
            var ok = 0; var fail = 0
            withContext(Dispatchers.IO) {
                for (pack in packs) {
                    try {
                        shaderPackManager().enable(pack.name)
                        ok++
                    } catch (t: Throwable) {
                        fail++
                        System.err.println("[VM] batchEnableShaderPacks 失败 ${pack.name}: ${t.message}")
                    }
                }
            }
            _status.value = batchResultStatus("status.batch_enabled_shader_packs", ok, fail, packs.size)
            refreshShaderPacks()
        } catch (e: Throwable) {
            _status.value = I18n.t("status.batch_enable_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

/** 批量禁用光影包 */
fun LauncherViewModel.batchDisableShaderPacks(packs: List<ShaderPackManager.ShaderPack>) {
    scope.launch {
        try {
            var ok = 0; var fail = 0
            withContext(Dispatchers.IO) {
                for (pack in packs) {
                    try {
                        shaderPackManager().disable(pack.name)
                        ok++
                    } catch (t: Throwable) {
                        fail++
                        System.err.println("[VM] batchDisableShaderPacks 失败 ${pack.name}: ${t.message}")
                    }
                }
            }
            _status.value = batchResultStatus("status.batch_disabled_shader_packs", ok, fail, packs.size)
            refreshShaderPacks()
        } catch (e: Throwable) {
            _status.value = I18n.t("status.batch_disable_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

/** 批量删除光影包 */
fun LauncherViewModel.batchDeleteShaderPacks(packs: List<ShaderPackManager.ShaderPack>) {
    scope.launch {
        try {
            var ok = 0; var fail = 0
            withContext(Dispatchers.IO) {
                for (pack in packs) {
                    try {
                        shaderPackManager().delete(pack)
                        ok++
                    } catch (t: Throwable) {
                        fail++
                        System.err.println("[VM] batchDeleteShaderPacks 失败 ${pack.name}: ${t.message}")
                    }
                }
            }
            _status.value = batchResultStatus("status.batch_deleted_shader_packs", ok, fail, packs.size)
            refreshShaderPacks()
        } catch (e: Throwable) {
            _status.value = I18n.t("status.batch_delete_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

/** 将指定光影包设为当前选中（写入 options.txt） */
fun LauncherViewModel.setActiveShaderPack(pack: ShaderPackManager.ShaderPack) {
    scope.launch {
        try {
            withContext(Dispatchers.IO) { shaderPackManager().setActive(pack) }
            _status.value = I18n.t("status.shader_pack_applied", pack.name)
            refreshShaderPacks()
        } catch (e: Throwable) {
            _status.value = I18n.t("status.apply_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

/** 关闭光影（清空当前选中） */
fun LauncherViewModel.clearActiveShaderPack() {
    scope.launch {
        try {
            withContext(Dispatchers.IO) { shaderPackManager().clearActive() }
            _status.value = I18n.t("status.shader_pack_cleared")
            refreshShaderPacks()
        } catch (e: Throwable) {
            _status.value = I18n.t("status.clear_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

// ============ 投影 ============

fun LauncherViewModel.refreshProjections() {
    val stamp = contentScanStamp()
    scope.launch {
        try {
            val list = withContext(Dispatchers.IO) {
                val all = mutableListOf<ManagedProjection>()
                val seen = mutableSetOf<String>()
                var dirErrors = 0
                for (dir in projectionDirs()) {
                    if (!Files.isDirectory(dir)) continue
                    try {
                        val root = dir.toAbsolutePath().normalize()
                        val source = contentSourceLabelFor(root, "schematics")
                        for (file in VersionGameFiles.schematicFiles(root)) {
                            if (all.size >= 400) break
                            val relative = VersionGameFiles.schematicRelative(root, file)
                            val path = file.toString()
                            if (!seen.add(path)) continue
                            val attrs = Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes::class.java)
                            val info = readProjection(path)
                            val title = info?.name?.takeIf { it.isNotBlank() } ?: file.fileName.toString()
                            val summary = if (info != null) {
                                I18n.t(
                                    "version_settings.projection_summary",
                                    info.width, info.height, info.length, info.blocks
                                )
                            } else {
                                projectionSize(attrs.size())
                            }
                            all.add(ManagedProjection(
                                relative, title, path, source, attrs.size(),
                                attrs.lastModifiedTime().toMillis(), summary
                            ))
                        }
                    } catch (t: Throwable) {
                        if (t is kotlinx.coroutines.CancellationException) throw t
                        dirErrors++
                        System.err.println("[VM] 投影目录扫描失败 $dir: ${t.message}")
                    }
                }
                all.sortBy { it.title.lowercase() }
                Pair(all, dirErrors)
            }
            if (!contentScanCurrent(stamp)) return@launch
            _projections.value = list.first
            _status.value = if (list.second > 0) {
                I18n.t("status.projections_scanned_partial", list.first.size, list.second)
            } else {
                I18n.t("status.projections_scanned", list.first.size)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            _status.value = I18n.t("status.scan_projections_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

fun LauncherViewModel.downloadProjection(url: String, fileName: String) {
    scope.launch {
        try {
            val saved = withContext(Dispatchers.IO) {
                val safe = fileName.replace(Regex("""[\\/:*?"<>|\u0000]"""), "_").trim()
                    .ifBlank { "projection.litematic" }
                val lower = safe.lowercase()
                if (!lower.endsWith(".litematic") && !lower.endsWith(".schem") &&
                    !lower.endsWith(".schematic") && !lower.endsWith(".nbt")
                ) {
                    throw java.io.IOException("bad-file")
                }
                val dir = projectionImportDir()
                val dot = safe.lastIndexOf('.')
                val stem = if (dot > 0) safe.substring(0, dot) else safe
                val ext = if (dot > 0) safe.substring(dot) else ""
                var target = dir.resolve(safe)
                var n = 2
                while (java.nio.file.Files.exists(target)) {
                    target = dir.resolve("$stem-$n$ext")
                    n++
                }
                core.downloads().downloadChunked(url, target) { }.get()
                target.fileName.toString()
            }
            _status.value = I18n.t("status.projection_imported", saved)
            refreshProjections()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            _status.value = I18n.t("status.import_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

fun LauncherViewModel.importProjection(filePath: String) {
    scope.launch {
        try {
            val fileName = withContext(Dispatchers.IO) {
                val src = Path.of(filePath)
                val name = src.fileName?.toString() ?: throw java.io.IOException("bad-file")
                if (!VersionGameFiles.accepts(VersionGameFiles.SCHEMATICS, name)) {
                    throw java.io.IOException("bad-file")
                }
                val targetDir = projectionImportDir()
                Files.copy(src, targetDir.resolve(name), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                name
            }
            _status.value = I18n.t("status.projection_imported", fileName)
            refreshProjections()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            _status.value = I18n.t("status.import_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

fun LauncherViewModel.deleteProjection(item: ManagedProjection) {
    scope.launch {
        try {
            withContext(Dispatchers.IO) {
                val path = Path.of(item.path).toAbsolutePath().normalize()
                val root = projectionDirs()
                    .map { it.toAbsolutePath().normalize() }
                    .firstOrNull { path.startsWith(it) && path != it }
                    ?: throw java.io.IOException("bad-path")
                VersionGameFiles.deleteSchematicFile(root, path)
            }
            _status.value = I18n.t("status.projection_deleted", item.fileName)
            refreshProjections()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            _status.value = I18n.t("status.delete_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

fun LauncherViewModel.openProjectionsDir() {
    try {
        openDir(projectionImportDir().toFile())
    } catch (e: Throwable) {
        _status.value = I18n.t("status.open_dir_failed", e.message ?: I18n.t("common.unknown"))
    }
}

fun LauncherViewModel.revealProjection(item: ManagedProjection) {
    scope.launch {
        try {
            withContext(Dispatchers.IO) {
                val file = java.io.File(item.path)
                if (!file.isFile) throw java.io.IOException(I18n.t("version_settings.open_failed"))
                val os = System.getProperty("os.name").lowercase()
                val cmd = when {
                    os.contains("mac") -> listOf("open", "-R", file.absolutePath)
                    os.contains("win") -> listOf("explorer", "/select,", file.absolutePath)
                    else -> listOf("xdg-open", file.parentFile?.absolutePath ?: file.absolutePath)
                }
                ProcessBuilder(cmd).redirectErrorStream(true).start()
            }
        } catch (e: Throwable) {
            _status.value = I18n.t("status.open_dir_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

private fun LauncherViewModel.projectionDirs(): List<Path> {
    if (contentTarget.value != null) {
        val game = contentGameDir() ?: return emptyList()
        return listOf(game.resolve("schematics"))
    }
    val dirs = mutableListOf<Path>()
    dirs.add(config.getWorkDir().resolve("schematics"))
    for (mcDir in com.pmcl.core.version.VersionManager.detectAllMinecraftVersionsDirs()) {
        mcDir.parent?.let { dirs.add(it.resolve("schematics")) }
    }
    val versionsDirs = mutableListOf<Path>()
    versionsDirs.add(config.getVersionsDir())
    versionsDirs.addAll(com.pmcl.core.version.VersionManager.detectAllMinecraftVersionsDirs())
    for (vd in versionsDirs) {
        val vf = vd.toFile()
        if (!vf.isDirectory) continue
        val subs = vf.listFiles { f -> f.isDirectory } ?: continue
        for (sub in subs) dirs.add(sub.toPath().resolve("schematics"))
    }
    val instDir = config.getWorkDir().resolve("instances")
    if (instDir.toFile().isDirectory) {
        val insts = instDir.toFile().listFiles { f -> f.isDirectory } ?: emptyArray()
        for (inst in insts) dirs.add(inst.toPath().resolve("schematics"))
    }
    return dirs
}

private fun LauncherViewModel.projectionImportDir(): Path {
    if (contentTarget.value != null) {
        return VersionGameFiles.directory(requireContentGameDir(), VersionGameFiles.SCHEMATICS)
    }
    val versionId = _selectedVersion.value
    if (!versionId.isNullOrBlank()) {
        try {
            val game = core.profileBuilder().resolveGameDirectory(versionId)
            return VersionGameFiles.directory(game, VersionGameFiles.SCHEMATICS)
        } catch (_: Throwable) {
        }
    }
    return VersionGameFiles.directory(config.getWorkDir(), VersionGameFiles.SCHEMATICS)
}

private fun projectionSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(java.util.Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    return String.format(java.util.Locale.US, "%.1f MB", mb)
}

/** 在系统文件管理中打开 shaderpacks 目录 */
fun LauncherViewModel.openShaderPacksDir() {
    openDir(shaderPackManager().shaderPacksDir.toFile())
}

/** 在系统文件管理中打开 resourcepacks 目录 */
fun LauncherViewModel.openResourcePacksDir() {
    openDir(resourcePackManager().resourcePacksDir.toFile())
}

/** 在系统文件管理中打开 screenshots 目录 */
fun LauncherViewModel.openScreenshotsDir() {
    openDir(core.screenshots().screenshotsDir.toFile())
}

/** 打开单张截图所在文件夹（版本/实例真实目录） */
fun LauncherViewModel.openScreenshotFolder(shot: ScreenshotManager.Screenshot) {
    val parent = shot.path?.parent?.toFile()
    if (parent == null) {
        _status.value = I18n.t("status.open_dir_failed", I18n.t("common.unknown"))
        return
    }
    openDir(parent)
}

// ============ 数据包 ============

fun LauncherViewModel.refreshDatapacks(worldDir: java.nio.file.Path) {
    scope.launch {
        try {
            val list = withContext(Dispatchers.IO) { core.datapacks().list(worldDir) }
            _datapacks.value = list
            _status.value = I18n.t("status.datapacks_scanned", list.size)
        } catch (e: Throwable) {
            _status.value = I18n.t("status.scan_datapacks_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

fun LauncherViewModel.deleteDatapack(pack: DatapackManager.Datapack) {
    scope.launch {
        try {
            withContext(Dispatchers.IO) { core.datapacks().delete(pack) }
            _status.value = I18n.t("status.datapack_deleted", pack.name)
            // 删除后刷新当前选中的世界
            _selectedDatapackWorld.value?.let { w ->
                val list = withContext(Dispatchers.IO) { core.datapacks().list(w.dir) }
                _datapacks.value = list
            }
        } catch (e: Throwable) {
            _status.value = I18n.t("status.delete_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

fun LauncherViewModel.enableDatapack(pack: DatapackManager.Datapack) {
    scope.launch {
        val world = _selectedDatapackWorld.value ?: return@launch
        val feedbackGeneration =
            beginContentToggleFeedback(ContentToggleKind.DATAPACK, pack.name, enabled = true)
        try {
            withContext(Dispatchers.IO) { core.datapacks().enable(world.dir, pack.name) }
            _status.value = I18n.t("status.datapack_enabled", pack.name)
            val list = withContext(Dispatchers.IO) { core.datapacks().list(world.dir) }
            _datapacks.value = list
            finishContentToggleFeedback(feedbackGeneration, succeeded = true)
        } catch (e: Throwable) {
            _status.value = I18n.t("status.enable_failed", e.message ?: I18n.t("common.unknown"))
            finishContentToggleFeedback(feedbackGeneration, succeeded = false)
        }
    }
}

fun LauncherViewModel.disableDatapack(pack: DatapackManager.Datapack) {
    scope.launch {
        val world = _selectedDatapackWorld.value ?: return@launch
        val feedbackGeneration =
            beginContentToggleFeedback(ContentToggleKind.DATAPACK, pack.name, enabled = false)
        try {
            withContext(Dispatchers.IO) { core.datapacks().disable(world.dir, pack.name) }
            _status.value = I18n.t("status.datapack_disabled", pack.name)
            val list = withContext(Dispatchers.IO) { core.datapacks().list(world.dir) }
            _datapacks.value = list
            finishContentToggleFeedback(feedbackGeneration, succeeded = true)
        } catch (e: Throwable) {
            _status.value = I18n.t("status.disable_failed", e.message ?: I18n.t("common.unknown"))
            finishContentToggleFeedback(feedbackGeneration, succeeded = false)
        }
    }
}

/** 导入数据包文件到选中世界的 datapacks 目录 */
fun LauncherViewModel.importDatapack(filePath: String) {
    val world = _selectedDatapackWorld.value
    if (world == null) {
        _status.value = I18n.t("status.world_select_first")
        return
    }
    scope.launch {
        try {
            val fileName = withContext(Dispatchers.IO) {
                val src = java.nio.file.Paths.get(filePath)
                val targetDir = world.dir.resolve("datapacks")
                java.nio.file.Files.createDirectories(targetDir)
                val target = targetDir.resolve(src.fileName)
                java.nio.file.Files.copy(src, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                src.fileName.toString()
            }
            _status.value = I18n.t("status.datapack_imported", fileName)
            val list = withContext(Dispatchers.IO) { core.datapacks().list(world.dir) }
            _datapacks.value = list
        } catch (e: Throwable) {
            _status.value = I18n.t("status.import_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

/** 批量启用数据包 */
fun LauncherViewModel.batchEnableDatapacks(packs: List<DatapackManager.Datapack>) {
    val world = _selectedDatapackWorld.value
    if (world == null) {
        _status.value = I18n.t("status.world_select_first")
        return
    }
    scope.launch {
        try {
            var ok = 0; var fail = 0
            withContext(Dispatchers.IO) {
                for (pack in packs) {
                    try {
                        core.datapacks().enable(world.dir, pack.name)
                        ok++
                    } catch (t: Throwable) {
                        fail++
                        System.err.println("[VM] batchEnableDatapacks 失败 ${pack.name}: ${t.message}")
                    }
                }
            }
            _status.value = batchResultStatus("status.batch_enabled_datapacks", ok, fail, packs.size)
            val list = withContext(Dispatchers.IO) { core.datapacks().list(world.dir) }
            _datapacks.value = list
        } catch (e: Throwable) {
            _status.value = I18n.t("status.batch_enable_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

/** 批量禁用数据包 */
fun LauncherViewModel.batchDisableDatapacks(packs: List<DatapackManager.Datapack>) {
    val world = _selectedDatapackWorld.value
    if (world == null) {
        _status.value = I18n.t("status.world_select_first")
        return
    }
    scope.launch {
        try {
            var ok = 0; var fail = 0
            withContext(Dispatchers.IO) {
                for (pack in packs) {
                    try {
                        core.datapacks().disable(world.dir, pack.name)
                        ok++
                    } catch (t: Throwable) {
                        fail++
                        System.err.println("[VM] batchDisableDatapacks 失败 ${pack.name}: ${t.message}")
                    }
                }
            }
            _status.value = batchResultStatus("status.batch_disabled_datapacks", ok, fail, packs.size)
            val list = withContext(Dispatchers.IO) { core.datapacks().list(world.dir) }
            _datapacks.value = list
        } catch (e: Throwable) {
            _status.value = I18n.t("status.batch_disable_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

/** 批量删除数据包 */
fun LauncherViewModel.batchDeleteDatapacks(packs: List<DatapackManager.Datapack>) {
    val world = _selectedDatapackWorld.value
    if (world == null) {
        _status.value = I18n.t("status.world_select_first")
        return
    }
    scope.launch {
        try {
            var ok = 0; var fail = 0
            withContext(Dispatchers.IO) {
                for (pack in packs) {
                    try {
                        core.datapacks().delete(pack)
                        ok++
                    } catch (t: Throwable) {
                        fail++
                        System.err.println("[VM] batchDeleteDatapacks 失败 ${pack.name}: ${t.message}")
                    }
                }
            }
            _status.value = batchResultStatus("status.batch_deleted_datapacks", ok, fail, packs.size)
            val list = withContext(Dispatchers.IO) { core.datapacks().list(world.dir) }
            _datapacks.value = list
        } catch (e: Throwable) {
            _status.value = I18n.t("status.batch_delete_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

fun LauncherViewModel.selectDatapackWorld(world: WorldManager.WorldInfo) {
    _selectedDatapackWorld.value = world
    refreshDatapacks(world.dir)
}

/** 清除选中的世界，返回世界列表视图 */
fun LauncherViewModel.clearDatapackWorld() {
    _selectedDatapackWorld.value = null
    _datapacks.value = emptyList()
}

/** 打开指定世界的 datapacks 目录 */
fun LauncherViewModel.openDatapacksDir(world: WorldManager.WorldInfo) {
    openDir(world.dir.resolve("datapacks").toFile())
}

fun LauncherViewModel.refreshOfflineSkins() {
    scope.launch {
        try {
            val list = withContext(Dispatchers.IO) { core.offlineSkins().list() }
            _offlineSkins.value = list
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            _status.value = offlineSkinStatus(e)
        }
    }
}

fun LauncherViewModel.offlineSkinFile(skin: OfflineSkinLibrary.Skin): String {
    return try {
        core.offlineSkins().pngFile(skin).toAbsolutePath().toString()
    } catch (_: Throwable) {
        ""
    }
}

fun LauncherViewModel.openOfflineSkinsDir() {
    scope.launch {
        try {
            val dir = withContext(Dispatchers.IO) { core.offlineSkins().directory().toFile() }
            openDir(dir)
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            _status.value = offlineSkinStatus(e)
        }
    }
}

fun LauncherViewModel.importOfflineSkin(file: Path) {
    scope.launch {
        try {
            val skin = withContext(Dispatchers.IO) {
                val raw = file.fileName?.toString().orEmpty()
                val name = raw.substringBeforeLast('.').ifBlank { "skin" }
                core.offlineSkins().importPng(file, name)
            }
            _status.value = I18n.t("status.offline_skin_imported", skin.name)
            refreshOfflineSkins()
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            _status.value = offlineSkinStatus(e)
        }
    }
}

fun LauncherViewModel.updateOfflineSkin(id: String, name: String, player: String, model: String) {
    scope.launch {
        try {
            val skin = withContext(Dispatchers.IO) {
                core.offlineSkins().update(id, name, player, model)
            }
            _status.value = I18n.t("status.offline_skin_saved", skin.name)
            refreshOfflineSkins()
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            _status.value = offlineSkinStatus(e)
        }
    }
}

fun LauncherViewModel.deleteOfflineSkin(id: String) {
    scope.launch {
        try {
            withContext(Dispatchers.IO) { core.offlineSkins().delete(id) }
            _status.value = I18n.t("status.offline_skin_deleted")
            refreshOfflineSkins()
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            _status.value = offlineSkinStatus(e)
        }
    }
}

fun LauncherViewModel.deployOfflineSkins() {
    val target = offlineSkinTarget()
    if (target == null) {
        _status.value = I18n.t("status.offline_skin_no_version")
        return
    }
    scope.launch {
        try {
            val result = withContext(Dispatchers.IO) { core.offlineSkins().deploy(target.first) }
            _status.value = offlineSkinDeployStatus(result, target.second)
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            _status.value = offlineSkinStatus(e)
        }
    }
}

fun LauncherViewModel.applyOfflineSkin(id: String, name: String, model: String) {
    val current = _account.value
    if (current == null) {
        _status.value = I18n.t("status.login_first")
        return
    }
    if (current.type != Account.AccountType.OFFLINE) {
        _status.value = I18n.t("status.offline_skin_microsoft_unsupported")
        return
    }
    scope.launch {
        try {
            val skin = withContext(Dispatchers.IO) {
                core.offlineSkins().update(id, name, current.username, model)
            }
            setOfflineSkin(core.offlineSkins().pngFile(skin).toAbsolutePath().toString(), skin.model)
            val target = offlineSkinTarget()
            if (target == null) {
                _status.value = I18n.t("status.offline_skin_applied_account", current.username)
            } else {
                val result = withContext(Dispatchers.IO) { core.offlineSkins().deploy(target.first) }
                _status.value = if (result.profileAdded) {
                    I18n.t(
                        "status.offline_skin_applied",
                        current.username,
                        result.written.toString(),
                        target.second
                    )
                } else {
                    I18n.t(
                        "status.offline_skin_applied_existing",
                        current.username,
                        result.written.toString(),
                        target.second
                    )
                }
            }
            refreshOfflineSkins()
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            _status.value = offlineSkinStatus(e)
        }
    }
}

private fun LauncherViewModel.offlineSkinTarget(): Pair<Path, String>? {
    val inst = instances.value.find { it.instanceId == _selectedInstanceId.value }
    val dir = inst?.instanceDir
    if (dir != null) return dir to (inst.name?.ifBlank { null } ?: inst.instanceId)
    val versionId = _selectedVersion.value
    if (versionId.isNullOrBlank()) return null
    return try {
        core.profileBuilder().resolveGameDirectory(versionId) to versionId
    } catch (_: Throwable) {
        null
    }
}

private fun offlineSkinDeployStatus(result: OfflineSkinLibrary.DeployResult, target: String): String {
    if (result.written == 0) return I18n.t("status.offline_skin_none_bound")
    return if (result.profileAdded) {
        I18n.t("status.offline_skin_deployed", target, result.written.toString())
    } else {
        I18n.t("status.offline_skin_deployed_existing", target, result.written.toString())
    }
}

private fun offlineSkinStatus(error: Throwable): String {
    val failure = error as? OfflineSkinLibrary.Failure
        ?: return I18n.t("status.offline_skin_failed", error.message ?: I18n.t("common.unknown"))
    return when (failure.code()) {
        OfflineSkinLibrary.Failure.Code.NOT_PNG -> I18n.t("status.offline_skin_not_png")
        OfflineSkinLibrary.Failure.Code.TOO_SMALL -> I18n.t("status.offline_skin_too_small")
        OfflineSkinLibrary.Failure.Code.TOO_LARGE -> I18n.t("status.offline_skin_too_large")
        OfflineSkinLibrary.Failure.Code.BAD_MAGIC -> I18n.t("status.offline_skin_bad_magic")
        OfflineSkinLibrary.Failure.Code.BAD_SIZE -> I18n.t("status.offline_skin_bad_size", failure.detail())
        OfflineSkinLibrary.Failure.Code.BAD_PLAYER -> I18n.t("status.offline_skin_bad_player")
        OfflineSkinLibrary.Failure.Code.DUPLICATE_PLAYER ->
            I18n.t("status.offline_skin_duplicate_player", failure.detail())
        OfflineSkinLibrary.Failure.Code.BAD_NAME -> I18n.t("status.offline_skin_bad_name")
        OfflineSkinLibrary.Failure.Code.NOT_FOUND -> I18n.t("status.offline_skin_not_found")
        OfflineSkinLibrary.Failure.Code.BAD_MODEL -> I18n.t("status.offline_skin_bad_model")
        OfflineSkinLibrary.Failure.Code.NO_GAME_DIR -> I18n.t("status.offline_skin_no_game_dir")
        OfflineSkinLibrary.Failure.Code.CONFIG_UNREADABLE -> I18n.t("status.offline_skin_config")
    }
}

