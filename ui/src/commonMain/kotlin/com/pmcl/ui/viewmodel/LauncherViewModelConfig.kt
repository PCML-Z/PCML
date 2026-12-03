package com.pmcl.ui.viewmodel

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.pmcl.core.i18n.I18n
import com.pmcl.core.gamecontent.ConfigFileManager


/**
 * M29 拆分：配置文件编辑器域。
 */

// ============ 配置文件编辑器 ============

/** 已选内容目标时用该目录的 config/，不创建、不灌入。否则沿用启动所选版本。 */
fun LauncherViewModel.getConfigDir(): java.nio.file.Path {
    if (contentTarget.value != null) return requireContentGameDir().resolve("config")
    val versionId = _selectedVersion.value
    if (versionId != null) {
        return com.pmcl.core.launch.GameDirResolver(config, preferences)
            .resolveGameDir(versionId)
            .resolve("config")
    }
    return config.getWorkDir().resolve("config")
}

/** 开关版本隔离：打开时把当前版本已有模组/配置灌进隔离目录 */
fun LauncherViewModel.setVersionIsolation(enabled: Boolean) {
    preferences.setVersionIsolation(enabled)
    if (!enabled) return
    val versionId = _selectedVersion.value
    scope.launch {
        withContext(Dispatchers.IO) {
            if (versionId != null) {
                runCatching {
                    com.pmcl.core.launch.GameDirResolver(config, preferences)
                        .resolveGameDir(versionId)
                }.onFailure {
                    System.err.println("[setVersionIsolation] 灌入隔离目录失败: ${it.message}")
                }
            }
        }
        refreshInstalledMods()
    }
}

/** 创建 ConfigFileManager 实例（基于当前选中版本的 config 目录） */
fun LauncherViewModel.createConfigFileManager(): ConfigFileManager {
    return ConfigFileManager(getConfigDir())
}

/**
 * 在调用线程上取 config 目录。协程里再取会读到已经换掉的内容目标，
 * 打开的文件会被写进另一个实例。
 */
private inline fun LauncherViewModel.configDirOrNull(onError: (Throwable) -> Unit): java.nio.file.Path? {
    return try {
        getConfigDir()
    } catch (e: Throwable) {
        onError(e)
        null
    }
}

/** 刷新配置文件列表 */
fun LauncherViewModel.refreshConfigFiles(subDir: String = "") {
    val stamp = contentScanStamp()
    val dir = configDirOrNull { e ->
        if (!contentScanCurrent(stamp)) return
        _configFiles.value = emptyList()
        _configCurrentDir.value = subDir
        _status.value = I18n.t("status.config_files_load_failed", e.message ?: I18n.t("common.unknown"))
    } ?: return
    scope.launch {
        try {
            val files = withContext(Dispatchers.IO) {
                ConfigFileManager(dir).listFiles(subDir)
            }
            if (!contentScanCurrent(stamp)) return@launch
            _configFiles.value = files
            _configCurrentDir.value = subDir
        } catch (e: Throwable) {
            if (!contentScanCurrent(stamp)) return@launch
            _status.value = I18n.t("status.config_files_load_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

/** 读取配置文件内容 */
fun LauncherViewModel.readConfigFile(relativePath: String) {
    val dir = configDirOrNull { e ->
        _status.value = I18n.t("status.config_file_read_failed", e.message ?: I18n.t("common.unknown"))
        _configFileContent.value = null
        _currentConfigPath.value = null
    } ?: return
    scope.launch {
        try {
            val content = withContext(Dispatchers.IO) {
                ConfigFileManager(dir).readFile(relativePath)
            }
            _configFileContent.value = content
            _currentConfigPath.value = relativePath
            _configFileDirty.value = false
        } catch (e: Throwable) {
            _status.value = I18n.t("status.config_file_read_failed", e.message ?: I18n.t("common.unknown"))
            _configFileContent.value = null
            _currentConfigPath.value = null
        }
    }
}

/** 保存配置文件内容 */
fun LauncherViewModel.saveConfigFile(content: String) {
    val path = _currentConfigPath.value ?: return
    val dir = configDirOrNull { e ->
        _status.value = I18n.t("status.config_file_save_failed", e.message ?: I18n.t("common.unknown"))
    } ?: return
    scope.launch {
        try {
            withContext(Dispatchers.IO) {
                ConfigFileManager(dir).writeFile(path, content)
            }
            _configFileDirty.value = false
            _status.value = I18n.t("status.config_file_saved", path)
        } catch (e: Throwable) {
            _status.value = I18n.t("status.config_file_save_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

/** 删除配置文件 */
fun LauncherViewModel.deleteConfigFile(relativePath: String) {
    val dir = configDirOrNull { e ->
        _status.value = I18n.t("status.delete_failed", e.message ?: I18n.t("common.unknown"))
    } ?: return
    val listDir = _configCurrentDir.value
    scope.launch {
        try {
            withContext(Dispatchers.IO) {
                ConfigFileManager(dir).deleteFile(relativePath)
            }
            if (_currentConfigPath.value == relativePath) {
                _configFileContent.value = null
                _currentConfigPath.value = null
                _configFileDirty.value = false
            }
            _status.value = I18n.t("status.config_file_deleted", relativePath)
            refreshConfigFiles(listDir)
        } catch (e: Throwable) {
            _status.value = I18n.t("status.delete_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

/** 创建新配置文件 */
fun LauncherViewModel.createConfigFile(fileName: String) {
    val dir = configDirOrNull { e ->
        _status.value = I18n.t("status.config_file_create_failed", e.message ?: I18n.t("common.unknown"))
    } ?: return
    val listDir = _configCurrentDir.value
    val relativePath = if (listDir.isEmpty()) fileName else "$listDir/$fileName"
    scope.launch {
        try {
            withContext(Dispatchers.IO) {
                ConfigFileManager(dir).createFile(relativePath)
            }
            _status.value = I18n.t("status.config_file_created", fileName)
            refreshConfigFiles(listDir)
        } catch (e: Throwable) {
            _status.value = I18n.t("status.config_file_create_failed", e.message ?: I18n.t("common.unknown"))
        }
    }
}

/** 标记当前文件已修改（未保存） */
fun LauncherViewModel.markConfigDirty() {
    _configFileDirty.value = true
}

/** 关闭当前编辑的文件 */
fun LauncherViewModel.closeConfigFile() {
    _configFileContent.value = null
    _currentConfigPath.value = null
    _configFileDirty.value = false
}

/** 进入子目录 */
fun LauncherViewModel.enterConfigDir(subDir: String) {
    val newDir = if (_configCurrentDir.value.isEmpty()) subDir
                 else "${_configCurrentDir.value}/$subDir"
    refreshConfigFiles(newDir)
}

/** 返回上级目录 */
fun LauncherViewModel.navigateConfigUp() {
    val current = _configCurrentDir.value
    if (current.isEmpty()) return
    val idx = current.lastIndexOf('/')
    val parent = if (idx < 0) "" else current.substring(0, idx)
    refreshConfigFiles(parent)
}

/** 在系统文件管理中打开 config 目录 */
fun LauncherViewModel.openConfigDir() {
    try {
        val dir = getConfigDir().toFile()
        if (!dir.isDirectory) dir.mkdirs()
        openDir(dir)
    } catch (e: Throwable) {
        _status.value = I18n.t("status.open_dir_failed", e.message ?: I18n.t("common.unknown"))
    }
}

