package com.pmcl.ui.viewmodel

import com.google.gson.reflect.TypeToken
import com.pmcl.core.i18n.I18n
import com.pmcl.music.cache.AudioCache
import com.pmcl.music.lyrics.LyricsLine
import com.pmcl.music.lyrics.LyricsParser
import com.pmcl.music.lyrics.LyricsProvider
import com.pmcl.music.player.PlaybackState
import com.pmcl.music.source.LocalAudioSource
import com.pmcl.ui.page.MusicTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.io.File
import java.net.URI
import java.nio.charset.CharacterCodingException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * 音乐播放器域：解析 / 播放 / 多列表 / 历史 / 缓存 / 歌词。
 */

private const val MUSIC_HISTORY_LIMIT = 50
private const val DEFAULT_PLAYLIST_ID = "default"
internal const val FAVORITES_PLAYLIST_ID = "favorites"

/**
 * 歌单在第一次需要时才从磁盘读入。保存必须等这次读完，
 * 否则空的内存列表会盖掉还没读出来的歌单。
 */
private val musicLoadMutex = Mutex()
private val musicHotLock = Any()
@Volatile private var musicStateLoaded = false
private val musicViewers = java.util.concurrent.atomic.AtomicInteger()
private val musicPins = java.util.concurrent.atomic.AtomicInteger()
private val blockedMusicFiles = java.util.Collections.synchronizedSet(mutableSetOf<String>())

private fun LauncherViewModel.musicHeldForPlayback(): Boolean {
    if (!_musicLoadingUrl.value.isNullOrBlank()) return true
    return when (_musicPlaybackState.value) {
        PlaybackState.LOADING, PlaybackState.PLAYING, PlaybackState.PAUSED -> true
        else -> false
    }
}

private fun LauncherViewModel.clearMusicHotFields() {
    _musicPlaylist.value = emptyList()
    _musicHistory.value = emptyList()
    _musicFavorites.value = emptyList()
    _musicLyrics.value = emptyList()
    _musicPlaylistIndex.value = emptyList()
    _musicCurrentIndex.value = -1
}

/** 打开音乐页时记下还有人在看，并开始读歌单。 */
fun LauncherViewModel.retainMusic() {
    synchronized(musicHotLock) { musicViewers.incrementAndGet() }
    if (!musicStateLoaded) scope.launch { awaitMusicFiles() }
}

/** 离开音乐页。正在播放时歌单留着，封面由页面自己丢掉。 */
fun LauncherViewModel.releaseMusic() {
    synchronized(musicHotLock) {
        if (musicViewers.decrementAndGet() < 0) musicViewers.set(0)
    }
    releaseMusicHotData()
}

/**
 * 没人在看、也没在播放时，放掉歌单、历史和歌词。
 * 音量和循环模式很小，留给播放器继续用。磁盘上的歌单不动。
 */
internal fun LauncherViewModel.releaseMusicHotData() {
    synchronized(musicHotLock) {
        if (!musicStateLoaded) return
        if (musicViewers.get() > 0 || musicPins.get() > 0 || musicHeldForPlayback()) return
        musicStateLoaded = false
        clearMusicHotFields()
    }
}

/**
 * 磁盘还没读完时先占住数据，读完再改。
 * 调用方如果已经读完，块会立刻在当前线程执行，这样点击里的保存能在离开页面前拿到快照。
 */
private fun LauncherViewModel.whenMusicLoaded(block: () -> Unit) {
    val ready = synchronized(musicHotLock) {
        if (musicStateLoaded) true
        else {
            musicPins.incrementAndGet()
            false
        }
    }
    if (ready) {
        block()
        return
    }
    scope.launch {
        try {
            awaitMusicFiles()
            block()
        } finally {
            if (musicPins.get() > 0) musicPins.decrementAndGet()
            releaseMusicHotData()
        }
    }
}

internal suspend fun LauncherViewModel.awaitMusicFiles() {
    if (musicStateLoaded) return
    musicLoadMutex.withLock {
        if (musicStateLoaded) return
        loadMusicPersistedState()
    }
}

private fun safePlaylistFile(id: String): File? {
    if (!id.matches(Regex("[A-Za-z0-9._-]{1,64}")) || id.contains("..")) return null
    val dir = playlistsDir()
    dir.mkdirs()
    val file = File(dir, "$id.json")
    val parent = file.canonicalFile.parentFile ?: return null
    if (parent != dir.canonicalFile) return null
    return file
}

private fun blockMusicFile(file: File) {
    blockedMusicFiles.add(file.absolutePath)
    val backup = File(file.parentFile, file.name + ".corrupt." + System.currentTimeMillis())
    try {
        file.copyTo(backup, overwrite = true)
    } catch (_: Throwable) {
    }
    System.err.println("[VM] 音乐文件无法解析，已保留原文件: ${file.name}")
}

private fun writeMusicFile(file: File, text: String) {
    if (file.absolutePath in blockedMusicFiles) {
        System.err.println("[VM] 音乐文件无法解析，拒绝覆盖: ${file.name}")
        return
    }
    file.parentFile?.mkdirs()
    val tmp = File(file.parentFile, file.name + ".tmp." + UUID.randomUUID())
    tmp.writeText(text)
    val tmpPath = tmp.toPath()
    val path = file.toPath()
    try {
        try {
            Files.move(tmpPath, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmpPath, path, StandardCopyOption.REPLACE_EXISTING)
        }
    } catch (t: Throwable) {
        try { Files.deleteIfExists(tmpPath) } catch (_: Throwable) {}
        throw t
    }
}

private inline fun <T> readMusicFile(file: File, parse: (String) -> T): T? {
    if (!file.isFile) return null
    return try {
        val value = parse(file.readText()) ?: throw IllegalStateException(file.name)
        blockedMusicFiles.remove(file.absolutePath)
        value
    } catch (t: Throwable) {
        blockMusicFile(file)
        null
    }
}

internal fun musicPlaylistName(meta: MusicPlaylistMeta): String =
    if (meta.id == FAVORITES_PLAYLIST_ID) I18n.t("music.favorites") else meta.name

private fun LauncherViewModel.syncOptionalMusicSources() {
    val p = preferences
    audioResolver.setOptionalSources(p.isParseKuaishou(), p.isParseDouyin(), p.isParseYoutube())
}

/** 解析 URL / 本地路径并添加到当前播放列表 */
fun LauncherViewModel.resolveAndAddMusicTrack(url: String) {
    if (url.isBlank()) return
    if (!musicStateLoaded) {
        whenMusicLoaded { resolveAndAddMusicTrack(url) }
        return
    }
    val trimmed = url.trim()
    val existing = _musicPlaylist.value.indexOfFirst { it.sourceUrl == trimmed }
    if (existing >= 0) {
        _status.value = I18n.t("music.already_in_playlist", _musicPlaylist.value[existing].title)
        return
    }
    scope.launch {
        _musicLoadingUrl.value = trimmed
        try {
            val info = withContext(Dispatchers.IO) {
                syncOptionalMusicSources()
                audioResolver.resolve(trimmed)
            }
            val track = MusicTrack(
                sourceUrl = if (info.sourceType == "local") info.audioUrl else trimmed,
                title = info.title.ifBlank { trimmed },
                uploader = info.uploader,
                durationMs = info.durationMs,
                coverUrl = info.coverUrl ?: "",
                sourceType = info.sourceType,
                originalId = info.originalId
            )
            _musicPlaylist.update { it + track }
            persistMusicPlaylist()
            _status.value = I18n.t("music.resolve_success", track.title)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            _status.value = I18n.t("music.resolve_failed", e.message ?: "?")
        } finally {
            _musicLoadingUrl.value = null
        }
    }
}

/** 批量添加本地文件路径 */
fun LauncherViewModel.addLocalMusicFiles(paths: List<String>) {
    if (paths.isEmpty()) return
    if (!musicStateLoaded) {
        whenMusicLoaded { addLocalMusicFiles(paths) }
        return
    }
    scope.launch {
        var added = 0
        for (p in paths) {
            val abs = File(p).absolutePath
            if (_musicPlaylist.value.any { it.sourceUrl == abs }) continue
            try {
                val info = withContext(Dispatchers.IO) { audioResolver.resolve(abs) }
                val track = MusicTrack(
                    sourceUrl = info.audioUrl,
                    title = info.title,
                    uploader = info.uploader,
                    durationMs = info.durationMs,
                    coverUrl = "",
                    sourceType = "local",
                    originalId = info.audioUrl
                )
                _musicPlaylist.update { it + track }
                added++
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                System.err.println("[Music] skip local $p: ${e.message}")
            }
        }
        if (added > 0) {
            persistMusicPlaylist()
            _status.value = I18n.t("music.local_added", added)
        } else {
            _status.value = I18n.t("music.local_none_added")
        }
    }
}

/** 扫描文件夹内音频并添加 */
fun LauncherViewModel.addLocalMusicFolder(folderPath: String) {
    scope.launch {
        val files = withContext(Dispatchers.IO) {
            val dir = File(folderPath)
            if (!dir.isDirectory) emptyList()
            else dir.walkTopDown()
                .maxDepth(3)
                .filter { LocalAudioSource.isSupportedAudioFile(it) }
                .map { it.absolutePath }
                .toList()
        }
        addLocalMusicFiles(files)
    }
}

fun LauncherViewModel.playMusicAt(index: Int) {
    if (!musicStateLoaded) {
        whenMusicLoaded { playMusicAt(index) }
        return
    }
    musicPlaybackRetryCount.set(0)
    startMusicAt(index, fresh = false)
}

private fun LauncherViewModel.startMusicAt(index: Int, fresh: Boolean) {
    val list = _musicPlaylist.value
    if (index !in list.indices) return
    val track = list[index]
    // 先标成加载中，离开页面时才知道这首还要接着播，不能把歌单放掉。
    _musicPlaybackState.value = PlaybackState.LOADING
    _musicCurrentIndex.value = index
    _musicCurrentMs.value = 0L
    _musicDurationMs.value = track.durationMs
    _musicLyrics.value = emptyList()
    _musicVideoUrl.value = ""
    _musicVideoHeaders.value = emptyMap()
    musicPlayJob?.cancel()
    musicPlayJob = scope.launch {
        try {
            val info = withContext(Dispatchers.IO) {
                syncOptionalMusicSources()
                if (fresh) audioResolver.resolveFresh(track.sourceUrl)
                else audioResolver.resolve(track.sourceUrl)
            }
            // 缓存命中时播放本地文件；未命中立即播放远程流。
            // 不再等整首歌下载完，慢速 CDN 也不会让界面一直停在 LOADING。
            val playUrl = withContext(Dispatchers.IO) {
                audioCache.findCached(info.sourceType, info.originalId, info.audioUrl)
                    ?: info.audioUrl
            }
            if (!isActive) return@launch
            _musicVideoUrl.value = info.videoUrl
            _musicVideoHeaders.value = info.headers.toMap()
            val headers = if (playUrl.startsWith("http")) info.headers else emptyMap()
            withContext(Dispatchers.IO) {
                musicPlayer.play(playUrl, headers, info.durationMs.coerceAtLeast(track.durationMs))
            }
            prefetchNextMusic(index)
            recordMusicHistory(track)
            loadMusicLyrics(track)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            _musicVideoUrl.value = ""
            _musicVideoHeaders.value = emptyMap()
            _musicPlaybackState.value = PlaybackState.ERROR
            _status.value = I18n.t("music.error_load", e.message ?: "?")
        }
    }
}

/** 播放流过期或 CDN 拒绝时，清掉临时地址并自动重新解析一次。 */
internal fun LauncherViewModel.retryCurrentMusicAfterError(): Boolean {
    val index = _musicCurrentIndex.value
    val list = _musicPlaylist.value
    if (index !in list.indices) return false
    if (!musicPlaybackRetryCount.compareAndSet(0, 1)) return false
    audioResolver.invalidate(list[index].sourceUrl)
    _status.value = I18n.t("music.retrying")
    startMusicAt(index, fresh = true)
    return true
}

/** 当前曲目稳定播放后，低优先级预解析下一首，自动切歌时可直接打开流。 */
private fun LauncherViewModel.prefetchNextMusic(index: Int) {
    val snapshot = _musicPlaylist.value
    if (snapshot.size < 2) return
    val next = (index + 1) % snapshot.size
    val nextUrl = snapshot[next].sourceUrl
    scope.launch {
        kotlinx.coroutines.delay(2_000)
        if (_musicCurrentIndex.value != index || _musicPlaybackState.value != PlaybackState.PLAYING) {
            return@launch
        }
        try {
            withContext(Dispatchers.IO) {
                syncOptionalMusicSources()
                audioResolver.resolve(nextUrl)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Throwable) {
            // 预解析只是优化，不影响当前播放，也不向用户报错。
        }
    }
}

fun LauncherViewModel.toggleMusicPlayPause() {
    when (_musicPlaybackState.value) {
        PlaybackState.PLAYING -> musicPlayer.pause()
        PlaybackState.PAUSED -> musicPlayer.resume()
        PlaybackState.IDLE, PlaybackState.STOPPED, PlaybackState.ENDED, PlaybackState.ERROR -> {
            val idx = _musicCurrentIndex.value
            if (idx >= 0) playMusicAt(idx)
            else if (_musicPlaylist.value.isNotEmpty()) playMusicAt(0)
        }
        else -> {}
    }
}

fun LauncherViewModel.playOrToggleMusicAt(index: Int) {
    if (index == _musicCurrentIndex.value && _musicPlaybackState.value == PlaybackState.PLAYING) {
        toggleMusicPlayPause()
    } else {
        playMusicAt(index)
    }
}

fun LauncherViewModel.pauseMusic() { musicPlayer.pause() }
fun LauncherViewModel.resumeMusic() { musicPlayer.resume() }

fun LauncherViewModel.stopMusic() {
    musicPlayJob?.cancel()
    musicPlayJob = null
    musicPlayer.stop()
    _musicCurrentMs.value = 0
    _musicVideoUrl.value = ""
    _musicVideoHeaders.value = emptyMap()
}

fun LauncherViewModel.playNextMusic() {
    val list = _musicPlaylist.value
    if (list.isEmpty()) return
    val cur = _musicCurrentIndex.value
    val next = if (_musicShuffle.value) {
        if (list.size == 1) 0 else (0 until list.size).filter { it != cur }.random()
    } else {
        when (_musicRepeatMode.value) {
            2 -> cur
            1 -> (cur + 1) % list.size
            else -> if (cur + 1 < list.size) cur + 1 else -1
        }
    }
    if (next >= 0) playMusicAt(next)
    else stopMusic()
}

fun LauncherViewModel.playPreviousMusic() {
    val list = _musicPlaylist.value
    if (list.isEmpty()) return
    val cur = _musicCurrentIndex.value
    val prev = if (cur - 1 >= 0) cur - 1 else list.size - 1
    playMusicAt(prev)
}

fun LauncherViewModel.seekMusicTo(ms: Long) { musicPlayer.seekTo(ms) }

fun LauncherViewModel.setMusicVolume(v: Int) {
    if (!musicStateLoaded) {
        whenMusicLoaded { setMusicVolume(v) }
        return
    }
    val normalized = v.coerceIn(0, 100)
    if (normalized > 0) {
        _musicVolume.value = normalized
        _musicVolumeBeforeMute.value = normalized
        _musicMuted.value = false
        musicPlayer.setVolume(normalized)
    } else {
        if (_musicVolume.value > 0) _musicVolumeBeforeMute.value = _musicVolume.value
        _musicVolume.value = 0
        _musicMuted.value = true
        musicPlayer.setVolume(0)
    }
    persistMusicPrefs()
}

fun LauncherViewModel.toggleMusicMute() {
    if (!musicStateLoaded) {
        whenMusicLoaded { toggleMusicMute() }
        return
    }
    if (_musicMuted.value) {
        val restore = _musicVolumeBeforeMute.value.coerceIn(1, 100)
        _musicMuted.value = false
        _musicVolume.value = restore
        musicPlayer.setVolume(restore)
    } else {
        val current = _musicVolume.value.coerceIn(1, 100)
        if (current > 0) _musicVolumeBeforeMute.value = current
        _musicMuted.value = true
        musicPlayer.setVolume(0)
    }
    persistMusicPrefs()
}

fun LauncherViewModel.cycleMusicRepeatMode() {
    if (!musicStateLoaded) {
        whenMusicLoaded { cycleMusicRepeatMode() }
        return
    }
    _musicRepeatMode.value = (_musicRepeatMode.value + 1) % 3
    persistMusicPrefs()
}

fun LauncherViewModel.toggleMusicShuffle() {
    if (!musicStateLoaded) {
        whenMusicLoaded { toggleMusicShuffle() }
        return
    }
    _musicShuffle.value = !_musicShuffle.value
    persistMusicPrefs()
}

fun LauncherViewModel.removeMusicTrack(index: Int) {
    if (!musicStateLoaded) {
        whenMusicLoaded { removeMusicTrack(index) }
        return
    }
    var removed = false
    _musicPlaylist.update { list ->
        if (index !in list.indices) return@update list
        removed = true
        list.toMutableList().apply { removeAt(index) }
    }
    if (!removed) return
    persistMusicPlaylist()
    val cur = _musicCurrentIndex.value
    when {
        index < cur -> _musicCurrentIndex.value = cur - 1
        index == cur -> {
            stopMusic()
            _musicCurrentIndex.value = -1
            _musicLyrics.value = emptyList()
        }
    }
}

fun LauncherViewModel.clearMusicPlaylist() {
    if (!musicStateLoaded) {
        whenMusicLoaded { clearMusicPlaylist() }
        return
    }
    stopMusic()
    _musicPlaylist.value = emptyList()
    _musicCurrentIndex.value = -1
    _musicLyrics.value = emptyList()
    persistMusicPlaylist()
}

fun LauncherViewModel.openMusicSourceUrl(url: String) {
    if (url.isBlank() || url.startsWith("/") || url.contains(":\\") || url.startsWith("file:")) return
    scope.launch {
        try {
            withContext(Dispatchers.IO) {
                if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                    Desktop.getDesktop().browse(URI(url))
                }
            }
        } catch (t: Throwable) {
            _status.value = I18n.t("music.open_url_failed", t.message ?: "?")
        }
    }
}

fun LauncherViewModel.playMusicFromHistory(track: MusicTrack) {
    if (!musicStateLoaded) {
        whenMusicLoaded { playMusicFromHistory(track) }
        return
    }
    val existing = _musicPlaylist.value.indexOfFirst { it.sourceUrl == track.sourceUrl }
    if (existing >= 0) {
        playMusicAt(existing)
        return
    }
    _musicPlaylist.update { it + track }
    persistMusicPlaylist()
    playMusicAt(_musicPlaylist.value.lastIndex)
}

fun LauncherViewModel.removeMusicHistoryAt(index: Int) {
    if (!musicStateLoaded) {
        whenMusicLoaded { removeMusicHistoryAt(index) }
        return
    }
    _musicHistory.update { list ->
        if (index !in list.indices) list
        else list.toMutableList().apply { removeAt(index) }
    }
    persistMusicHistory()
}

fun LauncherViewModel.clearMusicHistory() {
    if (!musicStateLoaded) {
        whenMusicLoaded { clearMusicHistory() }
        return
    }
    _musicHistory.value = emptyList()
    persistMusicHistory()
}

/** 把一首曲子放进或移出收藏组。当前正在听别的列表时，不会把播放切走。 */
fun LauncherViewModel.toggleMusicFavorite(track: MusicTrack) {
    if (track.sourceUrl.isBlank()) return
    if (!musicStateLoaded) {
        whenMusicLoaded { toggleMusicFavorite(track) }
        return
    }
    if (_musicActivePlaylistId.value == FAVORITES_PLAYLIST_ID) {
        val idx = _musicPlaylist.value.indexOfFirst { it.sourceUrl == track.sourceUrl }
        if (idx >= 0) removeMusicTrack(idx) else {
            _musicPlaylist.update { it + track }
            persistMusicPlaylist()
        }
        return
    }
    val next = _musicFavorites.value.let { list ->
        if (list.any { it.sourceUrl == track.sourceUrl }) list.filterNot { it.sourceUrl == track.sourceUrl }
        else list + track
    }
    _musicFavorites.value = next
    val snapshot = next
    scope.launch {
        try {
            withContext(Dispatchers.IO) { writePlaylist(FAVORITES_PLAYLIST_ID, snapshot) }
        } catch (t: Throwable) {
            System.err.println("[VM] 保存收藏失败: ${t.message}")
        }
    }
}

/** 播放收藏组里的一首。如果当前队列不是收藏，就先把队列换成收藏组。 */
fun LauncherViewModel.playMusicFavoriteAt(index: Int) {
    if (!musicStateLoaded) {
        whenMusicLoaded { playMusicFavoriteAt(index) }
        return
    }
    val list = _musicFavorites.value
    if (index !in list.indices) return
    if (_musicActivePlaylistId.value != FAVORITES_PLAYLIST_ID) {
        val previousId = _musicActivePlaylistId.value.ifBlank { DEFAULT_PLAYLIST_ID }
        val previous = _musicPlaylist.value
        scope.launch {
            try {
                withContext(Dispatchers.IO) { writePlaylist(previousId, previous) }
            } catch (t: Throwable) {
                System.err.println("[VM] 切换收藏前保存列表失败: ${t.message}")
            }
        }
        stopMusic()
        _musicCurrentIndex.value = -1
        _musicLyrics.value = emptyList()
        _musicActivePlaylistId.value = FAVORITES_PLAYLIST_ID
        _musicPlaylist.value = list
        persistMusicPrefs()
        persistMusicPlaylist()
    }
    playMusicAt(index)
}

fun LauncherViewModel.clearMusicFavorites() {
    if (!musicStateLoaded) {
        whenMusicLoaded { clearMusicFavorites() }
        return
    }
    if (_musicActivePlaylistId.value == FAVORITES_PLAYLIST_ID) {
        clearMusicPlaylist()
        return
    }
    _musicFavorites.value = emptyList()
    scope.launch {
        awaitMusicFiles()
        try {
            withContext(Dispatchers.IO) { writePlaylist(FAVORITES_PLAYLIST_ID, emptyList()) }
        } catch (t: Throwable) {
            System.err.println("[VM] 清空收藏失败: ${t.message}")
        }
    }
}

fun LauncherViewModel.clearMusicCache() {
    scope.launch {
        try {
            withContext(Dispatchers.IO) { audioCache.clear() }
            _status.value = I18n.t("music.cache_cleared")
        } catch (t: Throwable) {
            _status.value = I18n.t("music.cache_clear_failed", t.message ?: "?")
        }
    }
}

// ===== 多播放列表 =====

fun LauncherViewModel.createMusicPlaylist(name: String) {
    if (!musicStateLoaded) {
        whenMusicLoaded { createMusicPlaylist(name) }
        return
    }
    val n = name.trim().ifBlank { I18n.t("music.playlist_untitled") }
    val id = UUID.randomUUID().toString().take(8)
    val meta = MusicPlaylistMeta(id = id, name = n)
    _musicPlaylistIndex.update { it + meta }
    persistMusicPlaylistIndex()
    scope.launch {
        awaitMusicFiles()
        withContext(Dispatchers.IO) { writePlaylist(id, emptyList()) }
    }
    switchMusicPlaylist(id)
}

fun LauncherViewModel.renameMusicPlaylist(id: String, name: String) {
    if (!musicStateLoaded) {
        whenMusicLoaded { renameMusicPlaylist(id, name) }
        return
    }
    if (id == FAVORITES_PLAYLIST_ID) return
    val n = name.trim()
    if (n.isEmpty()) return
    _musicPlaylistIndex.update { list ->
        list.map { if (it.id == id) it.copy(name = n) else it }
    }
    persistMusicPlaylistIndex()
}

fun LauncherViewModel.deleteMusicPlaylist(id: String) {
    if (!musicStateLoaded) {
        whenMusicLoaded { deleteMusicPlaylist(id) }
        return
    }
    if (id == FAVORITES_PLAYLIST_ID) {
        _status.value = I18n.t("music.favorites_keep")
        return
    }
    if (_musicPlaylistIndex.value.size <= 1) {
        _status.value = I18n.t("music.playlist_keep_one")
        return
    }
    _musicPlaylistIndex.update { it.filterNot { p -> p.id == id } }
    persistMusicPlaylistIndex()
    scope.launch {
        awaitMusicFiles()
        withContext(Dispatchers.IO) { playlistFile(id)?.delete() }
    }
    if (_musicActivePlaylistId.value == id) {
        val next = _musicPlaylistIndex.value.firstOrNull()?.id ?: DEFAULT_PLAYLIST_ID
        switchMusicPlaylist(next)
    }
}

fun LauncherViewModel.switchMusicPlaylist(id: String) {
    if (!musicStateLoaded) {
        whenMusicLoaded { switchMusicPlaylist(id) }
        return
    }
    if (id == _musicActivePlaylistId.value) return
    val leaving = _musicActivePlaylistId.value
    val snapshot = _musicPlaylist.value
    scope.launch {
        awaitMusicFiles()
        try {
            val file = safePlaylistFile(leaving)
            if (file != null && file.absolutePath in blockedMusicFiles) return@launch
            writePlaylist(leaving, snapshot)
        } catch (t: Throwable) {
            System.err.println("[VM] 保存音乐播放列表失败: ${t.message}")
        }
    }
    stopMusic()
    _musicCurrentIndex.value = -1
    _musicLyrics.value = emptyList()
    _musicActivePlaylistId.value = id
    persistMusicPrefs()
    val gen = musicPlaylistLoadGen.incrementAndGet()
    scope.launch {
        try {
            val list = withContext(Dispatchers.IO) { readPlaylist(id) }
            // H46: 丢弃过期加载结果
            if (gen != musicPlaylistLoadGen.get() || id != _musicActivePlaylistId.value) return@launch
            if (musicViewers.get() == 0 && musicPins.get() == 0 && !musicHeldForPlayback()) return@launch
            _musicPlaylist.value = list
            if (id == FAVORITES_PLAYLIST_ID) _musicFavorites.value = list
        } catch (t: Throwable) {
            if (gen != musicPlaylistLoadGen.get()) return@launch
            _musicPlaylist.value = emptyList()
            System.err.println("[Music] load playlist $id: ${t.message}")
        }
    }
}

@PublishedApi
internal fun LauncherViewModel.loadMusicLyrics(track: MusicTrack) {
    scope.launch {
        val lines = withContext(Dispatchers.IO) { readLyricsFor(track) }
        if (currentMusicTrack?.sourceUrl == track.sourceUrl) {
            _musicLyrics.value = lines
        }
    }
}

fun LauncherViewModel.hasImportedMusicLyrics(track: MusicTrack): Boolean =
    importedLyricsFile(track).isFile

/** 把用户选的 .lrc / 文本绑到这首曲子上，之后播放优先用这份。 */
fun LauncherViewModel.importMusicLyrics(
    track: MusicTrack,
    path: String,
    onImported: (Boolean) -> Unit = {}
) {
    scope.launch {
        try {
            val lines = withContext(Dispatchers.IO) {
                val text = readLyricsText(File(path))
                val parsed = LyricsParser.parse(text)
                if (parsed.isEmpty()) return@withContext emptyList()
                val dest = importedLyricsFile(track)
                com.pmcl.core.util.FileUtils.atomicWriteString(dest.toPath(), text)
                parsed
            }
            if (lines.isEmpty()) {
                _status.value = I18n.t("music.lyrics_import_empty")
                onImported(false)
                return@launch
            }
            if (currentMusicTrack?.sourceUrl == track.sourceUrl) {
                _musicLyrics.value = lines
            }
            _status.value = I18n.t("music.lyrics_imported")
            onImported(true)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            _status.value = I18n.t("music.lyrics_import_failed", e.message ?: "?")
            onImported(false)
        }
    }
}

fun LauncherViewModel.clearImportedMusicLyrics(track: MusicTrack) {
    scope.launch {
        withContext(Dispatchers.IO) { importedLyricsFile(track).delete() }
        if (currentMusicTrack?.sourceUrl == track.sourceUrl) {
            _musicLyrics.value = withContext(Dispatchers.IO) { readLyricsFor(track) }
        }
        _status.value = I18n.t("music.lyrics_cleared")
    }
}

private fun LauncherViewModel.readLyricsFor(track: MusicTrack): List<LyricsLine> {
    val imported = importedLyricsFile(track)
    if (imported.isFile) {
        val lines = LyricsParser.parse(readLyricsText(imported))
        if (lines.isNotEmpty()) return lines
    }
    val sourceLines = lyricsProvider.fetch(track.sourceType, track.sourceUrl, track.originalId)
    if (sourceLines.isNotEmpty()) return sourceLines

    val cached = lrclibLyricsFile(track)
    if (cached.isFile) {
        val lines = LyricsParser.parse(readLyricsText(cached))
        if (lines.isNotEmpty()) return lines
    }

    val matched = lyricsProvider.fetchLRCLib(track.title, track.uploader, track.durationMs)
    if (matched.isNotEmpty()) {
        try {
            com.pmcl.core.util.FileUtils.atomicWriteString(cached.toPath(), formatLyricsCache(matched))
        } catch (e: Throwable) {
            System.err.println("[Lyrics] cache LRCLIB result failed: ${e.message}")
        }
    }
    return matched
}

@PublishedApi
internal fun LauncherViewModel.recordMusicHistory(track: MusicTrack) {
    _musicHistory.update { list ->
        val without = list.filterNot { it.sourceUrl == track.sourceUrl }
        (listOf(track) + without).take(MUSIC_HISTORY_LIMIT)
    }
    persistMusicHistory()
}

@PublishedApi
internal fun LauncherViewModel.persistMusicPlaylist() {
    val snap = synchronized(musicHotLock) {
        if (!musicStateLoaded) null
        else {
            val id = _musicActivePlaylistId.value.ifBlank { DEFAULT_PLAYLIST_ID }
            if (id == FAVORITES_PLAYLIST_ID) _musicFavorites.value = _musicPlaylist.value
            id to _musicPlaylist.value.toList()
        }
    }
    if (snap == null) {
        whenMusicLoaded { persistMusicPlaylist() }
        return
    }
    val (id, tracks) = snap
    scope.launch(Dispatchers.IO) {
        try {
            val file = safePlaylistFile(id)
            if (file != null && file.absolutePath in blockedMusicFiles) {
                System.err.println("[VM] 播放列表无法解析，拒绝覆盖: ${file.name}")
                return@launch
            }
            writePlaylist(id, tracks)
            val legacy = File(musicDir(), "playlist.json")
            writeMusicFile(legacy, gson.toJson(tracks))
        } catch (t: Throwable) {
            System.err.println("[VM] 保存音乐播放列表失败: ${t.message}")
            _status.value = I18n.t(
                "music.playlist_save_failed", t.message ?: I18n.t("common.unknown")
            )
        }
    }
}

@PublishedApi
internal fun LauncherViewModel.persistMusicPlaylistIndex() {
    val snap = synchronized(musicHotLock) {
        if (!musicStateLoaded) null
        else MusicPlaylistIndex(
            activeId = _musicActivePlaylistId.value,
            playlists = _musicPlaylistIndex.value.toList()
        )
    }
    if (snap == null) {
        whenMusicLoaded { persistMusicPlaylistIndex() }
        return
    }
    scope.launch(Dispatchers.IO) {
        try {
            val file = File(playlistsDir(), "index.json")
            writeMusicFile(file, gson.toJson(snap))
        } catch (t: Throwable) {
            System.err.println("[VM] 保存播放列表索引失败: ${t.message}")
        }
    }
}

@PublishedApi
internal fun LauncherViewModel.persistMusicPrefs() {
    val prefs = synchronized(musicHotLock) {
        if (!musicStateLoaded) null
        else MusicPrefs(
            volume = _musicVolume.value,
            muted = _musicMuted.value,
            volumeBeforeMute = _musicVolumeBeforeMute.value,
            repeatMode = _musicRepeatMode.value,
            shuffle = _musicShuffle.value,
            activePlaylistId = _musicActivePlaylistId.value
        )
    }
    if (prefs == null) {
        whenMusicLoaded { persistMusicPrefs() }
        return
    }
    scope.launch(Dispatchers.IO) {
        try {
            val file = File(musicDir(), "prefs.json")
            writeMusicFile(file, gson.toJson(prefs))
        } catch (t: Throwable) {
            System.err.println("[VM] 保存音乐偏好失败: ${t.message}")
        }
    }
}

@PublishedApi
internal fun LauncherViewModel.persistMusicHistory() {
    val history = synchronized(musicHotLock) {
        if (!musicStateLoaded) null else _musicHistory.value.toList()
    }
    if (history == null) {
        whenMusicLoaded { persistMusicHistory() }
        return
    }
    scope.launch(Dispatchers.IO) {
        try {
            val file = File(musicDir(), "history.json")
            writeMusicFile(file, gson.toJson(history))
        } catch (t: Throwable) {
            System.err.println("[VM] 保存音乐历史失败: ${t.message}")
        }
    }
}

private suspend fun LauncherViewModel.loadMusicPersistedState() {
    try {
            withContext(Dispatchers.IO) {
                musicDir().mkdirs()
                playlistsDir().mkdirs()

                val indexFile = File(playlistsDir(), "index.json")
                var activeId = DEFAULT_PLAYLIST_ID
                val index = readMusicFile(indexFile) { text ->
                    gson.fromJson(text, MusicPlaylistIndex::class.java)
                        ?: throw IllegalStateException("index")
                }
                if (index != null && index.playlists.isNotEmpty()) {
                    val normalized = withFavorites(index.playlists)
                    _musicPlaylistIndex.value = normalized
                    activeId = index.activeId.ifBlank { normalized.first().id }
                    if (normalized != index.playlists) {
                        writeMusicFile(indexFile, gson.toJson(MusicPlaylistIndex(activeId, normalized)))
                    }
                } else if (!indexFile.exists()) {
                    val legacy = File(musicDir(), "playlist.json")
                    val defaultMeta = MusicPlaylistMeta(DEFAULT_PLAYLIST_ID, I18n.t("music.playlist_default"))
                    val playlists = withFavorites(listOf(defaultMeta))
                    _musicPlaylistIndex.value = playlists
                    val defaultFile = safePlaylistFile(DEFAULT_PLAYLIST_ID)
                    val favoritesFile = safePlaylistFile(FAVORITES_PLAYLIST_ID)
                    if (defaultFile != null) {
                        if (legacy.isFile) legacy.copyTo(defaultFile, overwrite = true)
                        else writeMusicFile(defaultFile, "[]")
                    }
                    if (favoritesFile != null) writeMusicFile(favoritesFile, "[]")
                    writeMusicFile(indexFile, gson.toJson(MusicPlaylistIndex(DEFAULT_PLAYLIST_ID, playlists)))
                }
                if (indexFile.absolutePath !in blockedMusicFiles
                    && _musicPlaylistIndex.value.none { it.id == FAVORITES_PLAYLIST_ID }
                ) {
                    val base = _musicPlaylistIndex.value.ifEmpty {
                        listOf(MusicPlaylistMeta(DEFAULT_PLAYLIST_ID, I18n.t("music.playlist_default")))
                    }
                    val playlists = withFavorites(base)
                    _musicPlaylistIndex.value = playlists
                    writeMusicFile(indexFile, gson.toJson(MusicPlaylistIndex(activeId, playlists)))
                }

                val prefsFile = File(musicDir(), "prefs.json")
                val prefs = readMusicFile(prefsFile) { text ->
                    gson.fromJson(text, MusicPrefs::class.java) ?: throw IllegalStateException("prefs")
                }
                if (prefs != null) {
                        // 旧默认音量 80，比 B 站网页满音量小一截。没改过的升到 100。
                        val saved = prefs.volume.coerceIn(0, 100)
                        val before = prefs.volumeBeforeMute.coerceIn(1, 100)
                        val volume = if (saved == 80 && before == 80) 100 else saved
                        _musicVolume.value = volume
                        _musicVolumeBeforeMute.value = if (volume == 100 && before == 80) 100 else before
                        _musicMuted.value = prefs.muted
                        _musicRepeatMode.value = prefs.repeatMode.coerceIn(0, 2)
                        _musicShuffle.value = prefs.shuffle
                        if (prefs.activePlaylistId.isNotBlank()) activeId = prefs.activePlaylistId
                        musicPlayer.setVolume(if (prefs.muted) 0 else volume)
                }

                if (indexFile.absolutePath !in blockedMusicFiles
                    && _musicPlaylistIndex.value.none { it.id == activeId }
                ) {
                    activeId = _musicPlaylistIndex.value.firstOrNull()?.id ?: DEFAULT_PLAYLIST_ID
                }
                _musicActivePlaylistId.value = activeId

                val type = object : TypeToken<List<MusicTrack>>() {}.type
                val pf = safePlaylistFile(activeId)
                val loadedPlaylist = if (pf != null) {
                    readMusicFile(pf) { text ->
                        gson.fromJson<List<MusicTrack>>(text, type) ?: throw IllegalStateException("playlist")
                    }
                } else null
                if (loadedPlaylist != null) {
                    _musicPlaylist.value = loadedPlaylist
                } else if (pf == null || !pf.exists()) {
                    val legacy = File(musicDir(), "playlist.json")
                    val legacyTracks = readMusicFile(legacy) { text ->
                        gson.fromJson<List<MusicTrack>>(text, type) ?: throw IllegalStateException("playlist")
                    }
                    if (legacyTracks != null) _musicPlaylist.value = legacyTracks
                }

                _musicFavorites.value = if (activeId == FAVORITES_PLAYLIST_ID) {
                    _musicPlaylist.value
                } else {
                    readPlaylist(FAVORITES_PLAYLIST_ID)
                }

                val historyFile = File(musicDir(), "history.json")
                val history = readMusicFile(historyFile) { text ->
                    gson.fromJson<List<MusicTrack>>(text, type) ?: throw IllegalStateException("history")
                }
                if (history != null) _musicHistory.value = history.take(MUSIC_HISTORY_LIMIT)
            }
        } catch (t: Throwable) {
            System.err.println("[VM] 加载音乐持久化数据失败: ${t.message}")
            _status.value = I18n.t("music.playlist_load_failed", t.message ?: I18n.t("common.unknown"))
        } finally {
            synchronized(musicHotLock) {
                val keep = musicViewers.get() > 0 || musicPins.get() > 0 || musicHeldForPlayback()
                if (keep) {
                    musicStateLoaded = true
                } else {
                    musicStateLoaded = false
                    clearMusicHotFields()
                }
            }
        }
}

val LauncherViewModel.currentMusicTrack: MusicTrack?
    get() {
        val idx = _musicCurrentIndex.value
        val list = _musicPlaylist.value
        return if (idx in list.indices) list[idx] else null
    }

private fun musicDir(): File =
    File(System.getProperty("user.home"), ".pmcl/music")

private fun playlistsDir(): File = File(musicDir(), "playlists")

private fun playlistFile(id: String): File? = safePlaylistFile(id)

private fun LauncherViewModel.readPlaylist(id: String): List<MusicTrack> {
    val file = playlistFile(id) ?: return emptyList()
    val type = object : TypeToken<List<MusicTrack>>() {}.type
    return readMusicFile(file) { text ->
        gson.fromJson<List<MusicTrack>>(text, type) ?: throw IllegalStateException("playlist")
    } ?: emptyList()
}

private fun LauncherViewModel.writePlaylist(id: String, tracks: List<MusicTrack>) {
    val file = playlistFile(id) ?: return
    writeMusicFile(file, gson.toJson(tracks))
}

fun LauncherViewModel.sendMusicToFriend(identity: String, playlistName: String, tracks: List<MusicTrack>)
        : com.pmcl.core.friend.FriendManager.TrackDelivery {
    val draft = com.pmcl.core.friend.FriendProtocol.TrackShare()
    draft.playlist = playlistName
    draft.tracks = tracks.map { track ->
        val item = com.pmcl.core.friend.FriendProtocol.TrackShare.Track()
        item.title = track.title
        item.uploader = track.uploader
        item.durationMs = track.durationMs
        item.sourceType = track.sourceType
        item.sourceUrl = track.sourceUrl
        item.originalId = track.originalId
        item.coverUrl = track.coverUrl
        item
    }
    return core.friend().sendTrack(identity, draft)
}

internal fun sharedMusicTrack(track: com.pmcl.core.friend.FriendProtocol.TrackShare.Track) = MusicTrack(
    sourceUrl = track.sourceUrl ?: "",
    title = track.title ?: "",
    uploader = track.uploader ?: "",
    durationMs = track.durationMs,
    coverUrl = track.coverUrl ?: "",
    sourceType = track.sourceType ?: "",
    originalId = track.originalId ?: ""
)

fun LauncherViewModel.addSharedMusicTracks(tracks: List<MusicTrack>): Int {
    if (tracks.isEmpty()) return 0
    if (!musicStateLoaded) {
        whenMusicLoaded {
            val added = addSharedMusicTracks(tracks)
            _status.value = if (added == 0) I18n.t("friend.track.already")
                else I18n.t("friend.track.added", added)
        }
        return -1
    }
    var added = 0
    _musicPlaylist.update { current ->
        val next = current.toMutableList()
        for (track in tracks) {
            if (track.sourceUrl.isBlank()) continue
            if (next.any { it.sourceUrl == track.sourceUrl }) continue
            next += track
            added++
        }
        next
    }
    if (added > 0) persistMusicPlaylist()
    return added
}

fun LauncherViewModel.playSharedMusic(tracks: List<MusicTrack>) {
    if (tracks.isEmpty()) return
    if (!musicStateLoaded) {
        whenMusicLoaded { playSharedMusic(tracks) }
        return
    }
    addSharedMusicTracks(tracks)
    val idx = _musicPlaylist.value.indexOfFirst { it.sourceUrl == tracks.first().sourceUrl }
    if (idx >= 0) playMusicAt(idx)
}

fun LauncherViewModel.saveSharedPlaylist(name: String, tracks: List<MusicTrack>) {
    if (tracks.isEmpty()) return
    val title = name.trim().ifBlank { tracks.first().title.ifBlank { I18n.t("music.playlist_untitled") } }
    val id = UUID.randomUUID().toString().take(8)
    scope.launch {
        // 整段保存都占着歌单，避免读完又被清掉后把索引写成只剩这一份。
        val pinnedHere = synchronized(musicHotLock) {
            if (musicStateLoaded) false
            else {
                musicPins.incrementAndGet()
                true
            }
        }
        try {
            awaitMusicFiles()
            withContext(Dispatchers.IO) { writePlaylist(id, tracks) }
            _musicPlaylistIndex.update { it + MusicPlaylistMeta(id = id, name = title) }
            persistMusicPlaylistIndex()
            switchMusicPlaylist(id)
            _status.value = I18n.t("friend.track.saved", title)
        } finally {
            if (pinnedHere && musicPins.get() > 0) musicPins.decrementAndGet()
            releaseMusicHotData()
        }
    }
}

private fun withFavorites(list: List<MusicPlaylistMeta>): List<MusicPlaylistMeta> {
    val rest = list.filter { it.id != FAVORITES_PLAYLIST_ID }
    val fav = MusicPlaylistMeta(FAVORITES_PLAYLIST_ID, I18n.t("music.favorites"))
    val defaultIdx = rest.indexOfFirst { it.id == DEFAULT_PLAYLIST_ID }
    if (defaultIdx < 0) return listOf(fav) + rest
    return rest.toMutableList().apply { add(defaultIdx + 1, fav) }
}

private fun importedLyricsFile(track: MusicTrack): File {
    val id = track.originalId.ifBlank { track.sourceUrl }
    val raw = track.sourceType + "\n" + id
    val digest = java.security.MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
    val hex = digest.joinToString("") { "%02x".format(it) }
    return File(musicDir(), "lyrics/$hex.lrc")
}

private fun lrclibLyricsFile(track: MusicTrack): File {
    val raw = "lrclib\n" + track.title + "\n" + track.uploader + "\n" + track.durationMs
    val digest = java.security.MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
    val hex = digest.joinToString("") { "%02x".format(it) }
    return File(musicDir(), "lyrics/lrclib-$hex.lrc")
}

private fun formatLyricsCache(lines: List<LyricsLine>): String = buildString {
    for (line in lines) {
        if (line.timeMs >= 0L) {
            val totalSeconds = line.timeMs / 1000L
            val minutes = totalSeconds / 60L
            val seconds = totalSeconds % 60L
            val hundredths = (line.timeMs % 1000L) / 10L
            append('[')
            append(minutes.toString().padStart(2, '0'))
            append(':')
            append(seconds.toString().padStart(2, '0'))
            append('.')
            append(hundredths.toString().padStart(2, '0'))
            append("]")
        }
        append(line.text)
        append('\n')
    }
}

private fun readLyricsText(file: File): String {
    val bytes = file.readBytes()
    if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
        return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
    }
    val utf8 = Charsets.UTF_8.newDecoder()
        .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
        .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
    return try {
        utf8.decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) {
        String(bytes, charset("GB18030"))
    }
}

internal data class MusicPrefs(
    val volume: Int = 100,
    val muted: Boolean = false,
    val volumeBeforeMute: Int = 100,
    val repeatMode: Int = 0,
    val shuffle: Boolean = false,
    val activePlaylistId: String = DEFAULT_PLAYLIST_ID
)

data class MusicPlaylistMeta(
    val id: String,
    val name: String
)

internal data class MusicPlaylistIndex(
    val activeId: String = DEFAULT_PLAYLIST_ID,
    val playlists: List<MusicPlaylistMeta> = emptyList()
)
