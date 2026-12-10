package io.wren.ministream

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import io.wren.ministream.data.EpgIndex
import io.wren.ministream.data.EpgRepository
import io.wren.ministream.data.HeaderRules
import io.wren.ministream.data.PlaylistRepository
import io.wren.ministream.data.Store
import io.wren.ministream.data.UpdateInfo
import io.wren.ministream.data.UpdateRepository
import io.wren.ministream.model.AppSettings
import io.wren.ministream.model.Channel
import io.wren.ministream.model.DecodeMode
import io.wren.ministream.model.HistoryEntry
import io.wren.ministream.model.NowNext
import io.wren.ministream.pairing.PairingServer
import io.wren.ministream.player.FrameFreezer
import io.wren.ministream.player.MultiViewEngine
import io.wren.ministream.player.PlayConfig
import io.wren.ministream.player.PlayerEngine
import io.wren.ministream.ui.AddSourceScreen
import io.wren.ministream.ui.AddType
import io.wren.ministream.ui.AspectMode
import io.wren.ministream.ui.ChannelBadge
import io.wren.ministream.ui.ChannelGroup
import io.wren.ministream.ui.ChannelOverlay
import io.wren.ministream.ui.ClockAndNumber
import io.wren.ministream.ui.ConfirmDialog
import io.wren.ministream.ui.DecodeInfoPanel
import io.wren.ministream.ui.DigitInput
import io.wren.ministream.ui.DirEntry
import io.wren.ministream.ui.ExitConfirmDialog
import io.wren.ministream.ui.LoadingScreen
import io.wren.ministream.ui.MiniStreamTheme
import io.wren.ministream.ui.MultiViewScreen
import io.wren.ministream.ui.NetSpeed
import io.wren.ministream.ui.PanelItem
import io.wren.ministream.ui.PlayInfoBlock
import io.wren.ministream.ui.PlayerScreen
import io.wren.ministream.ui.PlayerSnapshot
import io.wren.ministream.ui.SettingsCategory
import io.wren.ministream.ui.SettingsField
import io.wren.ministream.ui.SettingsRow
import io.wren.ministream.ui.SettingsScreen
import io.wren.ministream.ui.SidePanel
import io.wren.ministream.ui.SplashScreen
import io.wren.ministream.ui.StatusToast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@UnstableApi
class MainActivity : ComponentActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var store: Store
    private var engine: PlayerEngine? = null
    private var engineState = mutableStateOf<PlayerEngine?>(null)
    private var pairingServer: PairingServer? = null

    /** 多画面引擎：由设置开关控制创建，最多 4 路独立播放器。 */
    @androidx.media3.common.util.UnstableApi
    private var multiView: MultiViewEngine? = null
    @androidx.media3.common.util.UnstableApi
    private var multiViewState = mutableStateOf<MultiViewEngine?>(null)

    @androidx.media3.common.util.UnstableApi
    fun ensureMultiView(): MultiViewEngine {
        multiView?.let { return it }
        return MultiViewEngine(this, store.settings).also {
            multiView = it
            multiViewState.value = it
        }
    }

    @androidx.media3.common.util.UnstableApi
    fun releaseMultiView() {
        multiView?.release()
        multiView = null
        multiViewState.value = null
    }

    /**
     * 按键统一在这里拦：Compose 的 onPreviewKeyEvent 依赖焦点，
     * 而视频控件（PlayerView 是 Android View）会抢走方向键焦点，
     * 实测表现为「按一次换台成功，后面几次按键被吞掉」。
     */
    var keyHandler: ((Int, Boolean) -> Boolean)? = null

    /**
     * 抬起事件：短按动作延后到抬起时执行，
     * 这样长按（收藏）不会先触发一次「换台」。
     */
    var keyUpHandler: ((Int) -> Boolean)? = null

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_DOWN) {
            val h = keyHandler
            if (h != null && h(event.keyCode, event.repeatCount > 0)) return true
        } else if (event.action == android.view.KeyEvent.ACTION_UP) {
            val h = keyUpHandler
            if (h != null && h(event.keyCode)) return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)

        // 电视应用不该显示状态栏，也别让屏幕在播放时熄灭
        runCatching {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior =
                androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        setContent {
            MiniStreamTheme {
                AppRoot(
                    store = store,
                    scope = scope,
                    engine = engineState.value,
                    ensureEngine = { ensureEngine().also { engineState.value = it } },
                    releaseEngine = { releaseEngine() },
                    multiView = multiViewState.value,
                    ensureMultiView = { ensureMultiView() },
                    releaseMultiView = { releaseMultiView() },
                    startPairing = { startPairing() },
                    stopPairing = { pairingServer?.stop(); pairingServer = null },
                )
            }
        }
    }

    private fun ensureEngine(): PlayerEngine {
        engine?.let { return it }
        return PlayerEngine(this, store.settings).also {
            engine = it
            engineState.value = it   // 让 PlayerScreen 立即拿到，不必等下次重组
        }
    }

    private fun releaseEngine() {
        engine?.release()
        engine = null
        engineState.value = null
    }

    private fun startPairing() {
        pairingServer?.stop()
        // 安全：没设口令时自动生成随机 6 位口令。
        // 以前默认空口令 + 服务端只在非空时校验，等于局域网任何人都能改源。
        var s = store.settings
        if (s.pairingToken.isBlank()) {
            val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
            val token = (1..6).map { alphabet[java.security.SecureRandom().nextInt(alphabet.length)] }.joinToString("")
            s = s.copy(pairingToken = token)
            store.settings = s
        }
        PairingServer(this, store, s.pairingPort).also {
            runCatching { it.start(fi.iki.elonen.NanoHTTPD.SOCKET_READ_TIMEOUT, false) }
            pairingServer = it
        }
    }

    /**
     * 按 HOME 键退到后台时，如果设置里开了「画中画」且正在播放，进入小窗继续看。
     * 只有 Android 8+ 支持；开关默认关闭，避免误触发。
     */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) return
        if (!store.settings.pipEnabled) return
        // 只在真正有画面在播时进画中画，启动图/设置页不退
        if (engine?.player?.isPlaying != true) return
        runCatching {
            enterPictureInPictureMode(
                android.app.PictureInPictureParams.Builder().build()
            )
        }.onFailure { android.util.Log.w("MARSPiP", "进入画中画失败：${it.message}") }
    }

    /** 画中画模式下把控制界面让出来（Compose 会收到窗口尺寸变化）。 */
    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode)
        android.util.Log.i("MARSPiP", "画中画模式=$isInPictureInPictureMode")
    }

    override fun onDestroy() {
        pairingServer?.stop()
        engine?.release()
        @androidx.media3.common.util.UnstableApi
        multiView?.release()
        scope.cancel()
        super.onDestroy()
    }
}

private enum class Mode { PLAYING, OVERLAY, PANEL, SETTINGS, ADD_SOURCE, MULTIVIEW }

private enum class PanelKind(val title: String) {
    SOURCES("直播源"),
    TRACKS("轨道选择"),
    ASPECT("画面比例"),
    DECODE("解码与码流"),
    BACKUP("恢复配置"),
}

/** 面板里的一行 + 选中后要做的事。 */
private data class PanelEntry(val item: PanelItem, val action: () -> Unit)

private const val APP_VERSION = "0.9.7"
private const val APP_NAME = "MARS TV"

/** 按住确认键多久算「长按」（毫秒）。按时间判定，不依赖遥控器的自动重复事件。 */
private const val HOLD_MS = 700L

/**
 * 栏目置顶顺序：每项是一组关键字，分组名里含任一关键字（忽略大小写）即算命中。
 * 命中后按这里的先后排到栏目列最前面；一个分组只会被最近的一条规则认领。
 */
private val GROUP_PRIORITY = listOf(
    listOf("4k", "超高清", "uhd"),
    listOf("央视", "cctv", "中央"),
    listOf("卫视"),
    listOf("山西"),
)

private fun localIpAddress(): String = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .flatMap { it.inetAddresses.toList() }
        .firstOrNull { !it.isLoopbackAddress && it.address.size == 4 }
        ?.hostAddress.orEmpty()
}.getOrDefault("")

@Composable
@androidx.media3.common.util.UnstableApi
private fun AppRoot(
    store: Store,
    scope: CoroutineScope,
    engine: PlayerEngine?,
    ensureEngine: () -> PlayerEngine,
    releaseEngine: () -> Unit,
    multiView: MultiViewEngine?,
    ensureMultiView: () -> MultiViewEngine,
    releaseMultiView: () -> Unit,
    startPairing: () -> Unit,
    stopPairing: () -> Unit,
) {
    var settingsVersion by remember { mutableStateOf(0) }
    val settings = remember(settingsVersion) { store.settings }

    var channels by remember { mutableStateOf(emptyList<Channel>()) }
    var groups by remember { mutableStateOf(emptyList<ChannelGroup>()) }
    var groupIndex by remember { mutableStateOf(0) }
    var channelIndex by remember { mutableStateOf(0) }
    var focusChannelColumn by remember { mutableStateOf(true) }
    /** 焦点是否在节目单列：右键进来上下浏览节目单，左键回到频道列。 */
    var focusEpgColumn by remember { mutableStateOf(false) }
    /** 节目单列的光标（节目下标），-1 表示没有光标。 */
    var epgCursor by remember { mutableStateOf(-1) }
    var current by remember { mutableStateOf<Channel?>(null) }

    var mode by remember { mutableStateOf(Mode.PLAYING) }
    var panel by remember { mutableStateOf(PanelKind.SOURCES) }
    var panelIndex by remember { mutableStateOf(0) }
    /** 面板关掉后回到哪个界面（设置页 / 选台浮层）。 */
    var panelReturn by remember { mutableStateOf(Mode.PLAYING) }
    /** 选台浮层关掉后回到哪个界面：单画面 / 多画面。 */
    var overlayReturn by remember { mutableStateOf(Mode.PLAYING) }

    var toast by remember { mutableStateOf("") }
    var toastIsError by remember { mutableStateOf(false) }
    // 每次弹出都换一个序号，用来重启自动消失的计时器
    var toastSeq by remember { mutableStateOf(0) }
    var osdVisible by remember { mutableStateOf(true) }
    var epg by remember { mutableStateOf<EpgIndex?>(null) }
    /** 节目单状态：空 = 已就绪；非空 = 加载中或失败原因（节目单面板显示）。 */
    var epgStatus by remember { mutableStateOf("正在加载节目单…") }
    /** 数字键选台：已输入的数字，最多 3 位。 */
    var digitBuffer by remember { mutableStateOf("") }
    var digitSeq by remember { mutableStateOf(0) }
    /** 确认键当前是否按着（长按判定用）。 */
    var okHeld by remember { mutableStateOf(false) }
    /** 这次按住已经触发过长按动作，抬起时不再执行短按。 */
    var okLongFired by remember { mutableStateOf(false) }
    /** 确认键按下后等抬起再执行短按动作；长按触发收藏时会被取消。 */
    var pendingOverlayOk by remember { mutableStateOf(false) }
    var favorites by remember { mutableStateOf(store.getFavorites(settings.currentSource)) }
    var snapshot by remember { mutableStateOf(PlayerSnapshot()) }
    var aspect by remember { mutableStateOf(AspectMode.FIT) }
    var loading by remember { mutableStateOf(false) }
    /** 还没有画面时盖一张启动图：冷启动、加载中、播放失败都不再是黑屏。 */
    var showSplash by remember { mutableStateOf(true) }

    // ---------------- 设置页 ----------------
    // 焦点完全由这里管（左栏 / 内容区 / 编辑态），不走 Compose 焦点。
    var settingsCategory by remember { mutableStateOf(0) }
    var settingsInContent by remember { mutableStateOf(false) }
    var settingsRow by remember { mutableStateOf(0) }
    var settingsEditing by remember { mutableStateOf(false) }
    var settingsEditField by remember { mutableStateOf<SettingsField?>(null) }
    var settingsEditText by remember { mutableStateOf("") }
    /** 播放列表头部带的 x-tvg-url，重新加载节目单时要用。 */
    var playlistEpgUrl by remember { mutableStateOf("") }


    // ---------------- 设置里管理已保存的源 ----------------
    // 已保存的源以列表样式逐条显示：确认键切换到这一条，行尾带「删除」键。
    /** 焦点是否落在当前行的「删除」键上（遥控器按右键移过去）。 */
    var settingsOnDelete by remember { mutableStateOf(false) }
    /** 删除确认框：null = 没打开；非空 = 这次要删的是直播源还是节目单。 */
    var deleteTarget by remember { mutableStateOf<AddType?>(null) }
    /** 删除确认框里要删的那一条的名字。 */
    var deleteName by remember { mutableStateOf("") }
    var deleteChoice by remember { mutableStateOf(0) } // 0=取消 1=删除

    // ---------------- 添加直播源 / 节目单 ----------------
    var addType by remember { mutableStateOf(AddType.PLAYLIST) }
    /** 0 本地文件、1 手机扫码、2 电脑添加。 */
    var addMethod by remember { mutableStateOf(0) }
    var addInContent by remember { mutableStateOf(false) }
    var addDir by remember { mutableStateOf("") }
    var addEntries by remember { mutableStateOf(emptyList<DirEntry>()) }
    var addIndex by remember { mutableStateOf(0) }
    var addHint by remember { mutableStateOf("") }

    val appContext = androidx.compose.ui.platform.LocalContext.current
    val cacheDir = remember(appContext) { appContext.cacheDir }
    val activity = appContext as? MainActivity
    val repo = remember { PlaylistRepository() }
    val epgRepo = remember { EpgRepository() }
    val focusRequester = remember { FocusRequester() }
    val localIp = remember { localIpAddress() }
    // 换台保帧：切台前定格上一台画面，新台首帧出来再撤掉
    val freezer = remember { FrameFreezer() }
    val playSeq = remember { java.util.concurrent.atomic.AtomicInteger(0) }

    // ---------------- 应用内升级（GitHub Releases） ----------------
    val updateRepo = remember { UpdateRepository(appContext) }
    /** null = 未检查；非空 = 检查结果（有更新时携带下载信息）。 */
    var updateInfo by remember { mutableStateOf<UpdateInfo?>(null) }
    /** 检查/下载时的状态文案，空 = 空闲。 */
    var updateStatus by remember { mutableStateOf("") }
    var updateProgress by remember { mutableStateOf(0) }

    // ---------------- 多画面（宫格） ----------------
    /** 当前高亮的格子下标（0..count-1），确认键在这里换台。 */
    var mvFocus by remember { mutableStateOf(0) }
    /** 每格当前播放的频道名，画在角标上。 */
    var mvNames by remember { mutableStateOf(listOf("", "", "", "")) }
    /** 多画面时选台浮层要作用到哪个格子；-1 表示单画面。 */
    var mvTarget by remember { mutableStateOf(-1) }

    fun showToast(text: String, error: Boolean = false) {
        toast = text
        toastIsError = error
        toastSeq++
    }

    fun clearToast() {
        toast = ""
        toastSeq++
    }

    // ---------------- 升级动作 ----------------
    fun checkUpdate() {
        if (updateStatus.isNotBlank()) return
        updateStatus = "正在检查更新…"
        updateInfo = null
        scope.launch {
            val result = updateRepo.check()
            result.onSuccess { info ->
                val newer = updateRepo.isNewer(info.versionName, APP_VERSION)
                updateInfo = info
                updateStatus = ""
                if (newer) {
                    showToast("发现新版本 ${info.versionName}，在关于页确认下载")
                } else {
                    showToast("已是最新版本（${APP_VERSION}）")
                }
            }.onFailure { e ->
                updateStatus = ""
                showToast("检查更新失败：${e.message ?: "未知错误"}", error = true)
            }
        }
    }

    fun downloadAndInstall(info: UpdateInfo) {
        if (updateStatus.isNotBlank()) return
        if (!updateRepo.canInstallUnknownApps()) {
            showToast("请先在系统设置里允许本应用安装未知应用", error = true)
            return
        }
        updateStatus = "正在下载 ${info.versionName}…"
        updateProgress = 0
        scope.launch {
            val result = updateRepo.download(info.apkUrl) { p -> updateProgress = p }
            result.onSuccess { file ->
                updateStatus = ""
                showToast("下载完成，正在调起安装器")
                updateRepo.install(file)
            }.onFailure { e ->
                updateStatus = ""
                showToast("下载失败：${e.message ?: "未知错误"}", error = true)
            }
        }
    }

    // ---------------- 退出确认 ----------------
    // 返回键第一次只提示，2 秒内再按一次弹确认框，绝不直接退。
    var exitPrompt by remember { mutableStateOf(false) }
    // 默认停在「退出」，用户双击返回后直接按确认键就能退出
    var exitChoice by remember { mutableStateOf(1) } // 0=取消 1=退出
    val lastBackAt = remember { mutableStateOf(0L) }

    fun backTwice(): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastBackAt.value <= 2000L) {
            lastBackAt.value = 0L
            exitChoice = 1
            exitPrompt = true
            return true
        }
        lastBackAt.value = now
        showToast("再按一次返回键退出")
        return false
    }

    fun confirmExit(choice: Int) {
        exitChoice = choice
        if (choice == 1) activity?.finish() else exitPrompt = false
    }

    // 提示不能常驻：正常 2.2 秒、错误 4 秒后自动消失
    LaunchedEffect(toastSeq) {
        if (toast.isBlank()) return@LaunchedEffect
        delay(if (toastIsError) 4000 else 2200)
        toast = ""
    }

    // ---------------- 分组与索引 ----------------

    fun buildGroups(list: List<Channel>): List<ChannelGroup> {
        // 同样读最新值：切换源后立刻重建分组时，settings 快照还是旧源名
        val src = store.settings.currentSource
        val out = mutableListOf<ChannelGroup>()
        val favIds = store.getFavorites(src)
        val recentIds = store.getRecent(src, 20)

        // 播放列表自带的分组，按 group-title 首次出现顺序排
        val byGroup = list.groupBy { it.group.ifBlank { "未分组" } }

        // 栏目顺序：4K → 央视 → 卫视 固定排最前（按关键字匹配，兼容「4K超清」「CCTV」这类写法），
        // 其余分组保持播放列表里的原始顺序。
        val pinned = mutableListOf<ChannelGroup>()
        val taken = mutableSetOf<String>()
        GROUP_PRIORITY.forEach { keys ->
            val hit = byGroup.entries.firstOrNull { (name, _) ->
                name !in taken && keys.any { k -> name.contains(k, ignoreCase = true) }
            }
            if (hit != null) {
                taken += hit.key
                pinned += ChannelGroup(hit.key, hit.value)
            }
        }

        out += pinned
        if (favIds.isNotEmpty()) out += ChannelGroup("收藏", list.filter { it.id in favIds })
        if (recentIds.isNotEmpty()) {
            val recent = recentIds.mapNotNull { id -> list.firstOrNull { it.id == id } }
            if (recent.isNotEmpty()) out += ChannelGroup("最近", recent)
        }
        out += ChannelGroup("全部", list)
        // 播放列表自带「全部」分组时不再单独列一遍：上面这个「全部」已经包含所有频道，
        // 再列一个同名栏目只会让人分不清哪个是哪个。
        byGroup.forEach { (g, l) -> if (g !in taken && g != "全部") out += ChannelGroup(g, l) }
        return out
    }

    fun syncIndicesToCurrent() {
        val cur = current ?: return
        // 优先留在当前栏目：上下键换台只改频道，不改栏目。
        // 否则同一频道会出现在「收藏 / 最近 / 全部」里，一换台栏目就跳到排在最前的那个。
        val here = groups.getOrNull(groupIndex)?.channels?.indexOfFirst { it.id == cur.id } ?: -1
        if (here >= 0) {
            channelIndex = here
            return
        }
        // 当前栏目里没有这个台：先找它自己的 group（播放列表里的分组），再退而求其次
        val ownName = cur.group.ifBlank { "未分组" }
        val own = groups.indexOfFirst { g -> g.name == ownName && g.channels.any { it.id == cur.id } }
        val gi = if (own >= 0) own else groups.indexOfFirst { g -> g.channels.any { it.id == cur.id } }
        if (gi >= 0) {
            groupIndex = gi
            channelIndex = groups[gi].channels.indexOfFirst { it.id == cur.id }.coerceAtLeast(0)
        }
    }

    fun rebuildGroups() {
        groups = buildGroups(channels)
        favorites = store.getFavorites(store.settings.currentSource)
        syncIndicesToCurrent()
    }

    // ---------------- 播放 ----------------

    /**
     * 线路自动重试的当前进度：频道 id + 正在试第几条线路。
     * 播放出错时由此决定要不要自动切下一条，而不是直接黑屏。
     */
    var retryChannelId by remember { mutableStateOf("") }
    var retryStreamIndex by remember { mutableStateOf(0) }
    var retryGeneration by remember { mutableStateOf(0) }

    /** 起播某条线路；线路失败时由 onPlaybackFailed 回调递增 index 再调本函数。 */
    fun playStream(ch: Channel, streamIndex: Int = -1) {
        val e = ensureEngine()
        val src = store.settings.currentSource
        // -1 表示从「上次成功的线路」开始；>=0 表示重试指定的线路
        val idx = if (streamIndex >= 0) streamIndex else {
            val preferred = store.getPreferredUrl(ch.id, src)
            ch.streams.indexOfFirst { it.url == preferred }
                .let { if (it >= 0) it else 0 }
        }
        val stream = ch.streams.getOrNull(idx)
        val url = stream?.url.orEmpty()
        if (url.isBlank()) {
            showToast("这个频道没有可用线路", true)
            return
        }
        val headers = HeaderRules.resolve(
            url,
            HeaderRules.parse(store.getChannelHeaders(ch.id, src)),
            store.getHeaderRules(Store.LEVEL_PLAYLIST),
            store.getHeaderRules(Store.LEVEL_GLOBAL),
        ) + (stream?.headers ?: emptyMap())
        // FCC 总开关关闭时不传服务器，走纯组播（列表里写的 ?fcc= 也一并禁用）
        val fcc = if (settings.fccEnabled) {
            stream?.fcc?.takeIf { it.isNotBlank() } ?: settings.fccServer
        } else ""

        current = ch
        retryChannelId = ch.id
        retryStreamIndex = idx
        // 换台序号：连按时只有最后一次真正切流，避免旧请求盖掉新台
        val seq = playSeq.incrementAndGet()
        val start = {
            if (seq == playSeq.get()) {
                e.play(url, PlayConfig(fcc = fcc, headers = headers))
                // 软解时 CPU 已经被解码吃满，再预连接下一个频道只会更卡
                if (settings.prewarm && store.settings.decodeMode != DecodeMode.SOFTWARE) {
                    val g = groups.getOrNull(groupIndex)
                    val ci = g?.channels?.indexOfFirst { it.id == ch.id } ?: -1
                    val next = if (g != null && ci >= 0) g.channels.getOrNull(ci + 1) else null
                    e.prewarm(next?.primary)
                }
            }
        }
        // 先把上一台画面定格下来，抓完再切流，否则抓到的会是重置后的黑底。
        // 重试时画面已经是黑的，没必要再等抓帧——直接切，省下 260ms。
        val retrying = streamIndex > 0
        if (settings.keepLastFrame && !retrying) freezer.freeze { start() } else start()

        store.setLastChannel(ch.id, src)
        store.addRecent(ch.id, src)
        store.setPreferredUrl(ch.id, url, src)
        store.record(
            HistoryEntry(ch.id, ch.name, url, watchedAt = System.currentTimeMillis())
        )
    }

    // ---------------- 多画面（宫格） ----------------

    /** 解析某频道的主线路 URL 与播放配置（请求头 / FCC），供格子换台复用。 */
    fun resolveStream(ch: Channel): Pair<String, PlayConfig>? {
        val src = store.settings.currentSource
        val stream = ch.streams.firstOrNull() ?: return null
        val url = stream.url
        if (url.isBlank()) return null
        val headers = HeaderRules.resolve(
            url,
            HeaderRules.parse(store.getChannelHeaders(ch.id, src)),
            store.getHeaderRules(Store.LEVEL_PLAYLIST),
            store.getHeaderRules(Store.LEVEL_GLOBAL),
        ) + stream.headers
        val fcc = if (settings.fccEnabled) {
            stream.fcc.takeIf { it.isNotBlank() } ?: settings.fccServer
        } else ""
        return url to PlayConfig(fcc = fcc, headers = headers)
    }

    /** 进入多画面：按设置的宫格数创建对应格子，前 N 个频道依次填入。 */
    fun enterMultiView() {
        if (!settings.multiViewEnabled) {
            showToast("请先在「设置 → 多画面」里打开多画面总开关", true)
            return
        }
        val vm = ensureMultiView()
        val n = settings.multiViewLayout.coerceIn(1, 4)
        vm.setCount(n)
        mvFocus = 0
        // 从当前频道开始，往后取 n 个频道分别填进格子
        val all = channels
        val startIdx = all.indexOfFirst { it.id == current?.id }.coerceAtLeast(0)
        val names = mutableListOf<String>()
        for (i in 0 until n) {
            val ch = all.getOrNull((startIdx + i) % all.size.coerceAtLeast(1))
            if (ch != null) {
                resolveStream(ch)?.let { (url, cfg) -> vm.play(i, url, cfg) }
                names += ch.name
            } else names += ""
        }
        mvNames = names + List(4 - names.size) { "" }
        // 暂停单画面主播放器，避免同一路流被解两次
        engine?.player?.pause()
        mode = Mode.MULTIVIEW
        osdVisible = true
    }

    /** 退出多画面：释放多路播放器，恢复单画面播放。 */
    fun exitMultiView() {
        releaseMultiView()
        mode = Mode.PLAYING
        current?.let { playStream(it) }
        showToast("已退出多画面")
    }

    /** 在指定格子播放某频道（选台浮层确认时调用）。 */
    fun playInCell(index: Int, ch: Channel) {
        val vm = multiView ?: return
        resolveStream(ch)?.let { (url, cfg) -> vm.play(index, url, cfg) }
        val updated = mvNames.toMutableList()
        updated[index] = ch.name
        mvNames = updated
    }

    /**
     * 播放失败：尝试下一条线路。只往后走不回头，最多试完所有线路，不会死循环。
     * 全部失败才盖启动图提示用户。
     */
    fun onPlaybackFailed() {
        freezer.release()
        val ch = channels.firstOrNull { it.id == retryChannelId }
        val nextIdx = retryStreamIndex + 1
        if (ch != null && nextIdx < ch.streams.size) {
            val gen = ++retryGeneration
            showToast("线路不通，尝试第 ${nextIdx + 1} 条", true)
            scope.launch {
                delay(180)   // 给错误状态一点时间收尾，避免立刻被新错误覆盖
                if (gen == retryGeneration && retryChannelId == ch.id) {
                    playStream(ch, nextIdx)
                }
            }
        } else {
            showSplash = true
            showToast("这个频道所有线路都不通", true)
        }
    }

    /**
     * 上下键换台：只在**当前栏目内循环**（到头绕回另一头），不跨栏目。
     * 栏目不动是因为同一频道会同时出现在「收藏 / 最近 / 全部」，跨栏目找就会莫名跳走。
     */
    fun stepChannel(delta: Int) {
        val g = groups.getOrNull(groupIndex) ?: return
        val n = g.channels.size
        if (n == 0) return
        val cur = current
        val idx = if (cur == null) -1 else g.channels.indexOfFirst { it.id == cur.id }
        val target = if (idx < 0) {
            if (delta > 0) g.channels.first() else g.channels.last()
        } else {
            g.channels[(((idx + delta) % n) + n) % n]
        }
        playStream(target)
        channelIndex = g.channels.indexOfFirst { it.id == target.id }.coerceAtLeast(0)
    }

    // ---------------- 收藏 / 数字键选台 ----------------

    fun toggleFavorite(ch: Channel) {
        val src = store.settings.currentSource
        val was = store.isFavorite(ch.id, src)
        store.toggleFavorite(ch.id, src)
        rebuildGroups()
        showToast(if (was) "已取消收藏 ${ch.name}" else "已收藏 ${ch.name}")
    }

    /** 跳到指定序号（列表里的位置，OSD 右上角那个号）。 */
    fun jumpToNumber(n: Int) {
        val target = channels.firstOrNull { it.number == n }
        if (target == null) {
            showToast("没有 $n 号频道", true)
            return
        }
        playStream(target)
        // 栏目跟着跳到它自己的分组，而不是留在原栏目
        val ownName = target.group.ifBlank { "未分组" }
        val gi = groups.indexOfFirst { g -> g.name == ownName && g.channels.any { it.id == target.id } }
        if (gi >= 0) {
            groupIndex = gi
            channelIndex = groups[gi].channels.indexOfFirst { it.id == target.id }.coerceAtLeast(0)
        } else {
            syncIndicesToCurrent()
        }
    }

    fun commitDigits() {
        val n = digitBuffer.toIntOrNull()
        digitBuffer = ""
        if (n != null && n > 0) jumpToNumber(n)
    }

    fun onDigit(d: Int) {
        digitBuffer = (digitBuffer + d).takeLast(3)
        digitSeq++
        // 满 3 位直接跳，不再等超时
        if (digitBuffer.length >= 3) commitDigits()
    }

    // 2 秒内没有再按数字就跳转
    LaunchedEffect(digitSeq) {
        if (digitBuffer.isBlank()) return@LaunchedEffect
        delay(2000)
        commitDigits()
    }

    /**
     * 加载节目单。
     *
     * 软件不带任何内置节目单：来源只有「设置里的地址」和「列表头部的 x-tvg-url」，
     * 两个都没有就明确提示去设置里加，不再悄悄回落到公开源。
     */
    fun loadEpg(primary: String, force: Boolean = false) {
        if (!store.settings.epgEnabled) {
            epg = null
            epgStatus = "节目单已关闭\n在「设置 → 节目单」里可以打开"
            return
        }
        val src = primary.trim()
        if (src.isBlank()) {
            epg = null
            epgStatus = "还没有设置节目单地址\n在「设置 → 节目单」里添加"
            return
        }
        // 节目单状态：空串 = 正常；非空 = 原因（加载中 / 源过期 / 失败），浮层的节目单栏直接显示它
        epgStatus = "正在加载节目单…"
        scope.launch {
            // 先让起播把 CPU 和网络占住，EPG 解析晚一点再开始
            delay(if (force) 0L else 8000L)
            val result = epgRepo.load(
                src,
                cacheDir = cacheDir,
                maxCacheAgeMs = if (force) 0L else 6 * 3600_000L,
            )
            val idx = result.getOrNull()
            if (idx != null && !idx.isEmpty) {
                epg = idx
                epgStatus = ""
                android.util.Log.i("MiniStreamEpg", "EPG 生效：$src（${idx.channelCount} 个频道）")
                return@launch
            }
            // 运营商 EPG 常常过期（解析出来 0 个节目），所以「有节目」才算成功
            val why = when {
                idx != null && idx.isStale -> "已过期（节目只在 ${idx.rangeText()}，今天没有）"
                idx != null -> "源里没有节目"
                else -> result.exceptionOrNull()?.message ?: "加载失败"
            }
            epg = null
            epgStatus = "节目单不可用：$why"
            android.util.Log.w("MiniStreamEpg", "EPG 不可用：$src → $why")
            showToast("节目单加载失败：$why", true)
        }
    }

    fun loadPlaylist() {
        // 必须读 store 里的最新值：`settings` 是本次重组的快照，
        // 「切换源 / 添加源」刚写完就调本函数时它还是旧地址（会加载到上一个源，甚至黑屏）。
        val s = store.settings
        val src = s.playlistUrl
        if (src.isBlank()) {
            showToast("请先在「主菜单 → 设置」里填写 M3U 地址", true)
            return
        }
        loading = true
        showToast("正在加载播放列表…")
        scope.launch {
            val headers = HeaderRules.resolve(
                src,
                emptyList(),
                store.getHeaderRules(Store.LEVEL_PLAYLIST),
                store.getHeaderRules(Store.LEVEL_GLOBAL),
            )
            val ua = headers["User-Agent"] ?: PlaylistRepository.DEFAULT_UA
            repo.load(src, ua, headers["Referer"])
                .onSuccess { parsed ->
                    channels = parsed.channels
                    groups = buildGroups(parsed.channels)
                    favorites = store.getFavorites(s.currentSource)
                    val lastId = store.getLastChannel(s.currentSource)
                    val target = parsed.channels.firstOrNull { it.id == lastId }
                        ?: parsed.channels.firstOrNull()
                    if (target != null) {
                        current = target
                        groupIndex = 0
                        channelIndex = 0
                        syncIndicesToCurrent()
                        playStream(target)
                    }
                    // 加载成功的提示以前会一直挂在画面上，改为直接清掉
                    clearToast()
                    playlistEpgUrl = parsed.epgUrl
                    loadEpg(s.epgUrl.ifBlank { parsed.epgUrl })
                }
                .onFailure { showToast("加载失败：${it.message}", true) }
            loading = false
        }
    }

    // ---------------- 面板数据 ----------------

    /**
     * 备份配置：把整个 SharedPreferences 导出到 app 专属目录，文件名带时间戳。
     * 恢复时会在面板里列出这些文件让用户选。
     */
    fun backupConfig() {
        val json = runCatching { store.exportBackup() }
            .onFailure { showToast("备份失败：${it.message ?: "未知错误"}", true) }
            .getOrNull() ?: return
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.getDefault()).format(Date())
        val file = runCatching { store.writeBackupFile("backup-$stamp.json", json) }
            .onFailure { showToast("写入失败：${it.message ?: "未知错误"}", true) }
            .getOrNull() ?: return
        showToast("已备份：${file.name}")
    }

    /**
     * 从备份文件恢复：先解析校验，成功后再刷新所有内存状态。
     * 解码方式/缓冲可能变，需要重建播放器；播放列表和收藏变了要重建分组。
     */
    fun restoreFromFile(file: File) {
        val raw = runCatching { store.readBackupFile(file) }
            .onFailure { showToast("读取失败：${it.message ?: "未知错误"}", true) }
            .getOrNull() ?: return
        val count = runCatching { store.importBackup(raw) }
            .onFailure { showToast("恢复失败：${it.message ?: "格式不正确"}", true) }
            .getOrNull() ?: return
        // 恢复后重新读取 settings 并全量刷新
        val refreshed = store.settings
        val needNewEngine = refreshed.decodeMode != settings.decodeMode ||
            refreshed.bufferMs != settings.bufferMs
        settingsVersion++
        rebuildGroups()
        if (needNewEngine) {
            releaseEngine()
            val ch = current
            if (ch != null) scope.launch { delay(120); playStream(ch) }
        }
        showToast("已恢复 $count 项配置")
    }

    fun sourceEntries(): List<PanelEntry> {
        val out = mutableListOf<PanelEntry>()
        settings.sources.forEach { (name, url) ->
            out += PanelEntry(
                PanelItem(name, url, enabled = true)
            ) {
                val base = store.settings
                store.settings = base.copy(playlistUrl = url, currentSource = name)
                settingsVersion++
                loadPlaylist()
                mode = Mode.PLAYING
            }
        }
        out += PanelEntry(PanelItem("当前地址", settings.playlistUrl)) {
            showToast("在「主菜单 → 设置」里修改地址")
        }
        return out
    }

    /** 恢复配置面板：列出备份目录里的文件，最新的在最上面。 */
    fun backupEntries(): List<PanelEntry> {
        val dir = store.backupDir()
        val out = mutableListOf<PanelEntry>()
        out += PanelEntry(PanelItem("备份目录：${dir.absolutePath}", "在「设置 → 高级 → 备份目录」修改")) {
            showToast("备份目录：${dir.absolutePath}")
        }
        val files = store.listBackups()
        if (files.isEmpty()) {
            out += PanelEntry(PanelItem("暂无备份", "请先在设置里执行「备份配置」")) {
                showToast("还没有备份文件")
            }
            return out
        }
        files.forEach { file ->
            val sub = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                .format(Date(file.lastModified())) + "　${file.length() / 1024} KB"
            out += PanelEntry(PanelItem(file.name, sub)) { restoreFromFile(file) }
        }
        return out
    }

    fun trackEntries(): List<PanelEntry> {
        val e = engine ?: return listOf(PanelEntry(PanelItem("播放器未就绪")) {})
        val out = mutableListOf<PanelEntry>()
        e.player.currentTracks.groups.forEach { g ->
            for (i in 0 until g.length) {
                val f = g.getTrackFormat(i)
                val label = when (g.type) {
                    C.TRACK_TYPE_VIDEO -> "视频 ${f.width}×${f.height} ${f.codecs.orEmpty()}"
                    C.TRACK_TYPE_AUDIO -> "音频 ${f.sampleMimeType.orEmpty()} ${f.language.orEmpty()}"
                    else -> "字幕 ${f.sampleMimeType.orEmpty()}"
                }
                val selected = g.isTrackSelected(i)
                out += PanelEntry(
                    PanelItem(label, if (selected) "当前使用" else "")
                ) {
                    e.player.trackSelectionParameters = e.player.trackSelectionParameters
                        .buildUpon()
                        .setTrackTypeDisabled(g.type, false)
                        .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i))
                        .build()
                }
            }
        }
        out += PanelEntry(PanelItem("关闭音频")) {
            e.player.trackSelectionParameters = e.player.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                .build()
        }
        return out
    }

    fun aspectEntries(): List<PanelEntry> = AspectMode.entries.map { m ->
        PanelEntry(PanelItem(m.label, if (m == aspect) "当前使用" else "")) { aspect = m }
    }

    // ---------------- 面板导航 ----------------
    // 菜单键直接进设置页；原来主菜单面板里的功能（收藏 / 画面比例 / 轨道 / 解码信息）
    // 暂时收进「设置 → 菜单」分组，面板本身只作为设置里的二级页面存在。

    fun openPanel(kind: PanelKind) {
        if (mode != Mode.PANEL) panelReturn = mode
        panel = kind
        panelIndex = 0
        mode = Mode.PANEL
        osdVisible = true
    }

    fun openSettings() {
        settingsCategory = 0
        settingsRow = 0
        settingsInContent = false
        settingsOnDelete = false
        settingsEditing = false
        settingsEditField = null
        mode = Mode.SETTINGS
        osdVisible = true
    }

    /** 选台浮层里光标所在的频道：节目单栏跟着光标走，而不是跟着正在播放的频道。 */
    val overlayChannel: Channel? = groups.getOrNull(groupIndex)?.channels?.getOrNull(channelIndex)

    val overlayPrograms = remember(overlayChannel, epg) {
        overlayChannel?.let { epg?.programs(it) }.orEmpty()
    }

    /**
     * 节目单里「现在」那条的下标：右键进入节目单时，光标从这里起步。
     *
     * 故意写成函数而不是 remember —— 浮层可能开着很久，记住的值会过期，
     * 进去时光标就落到已经播完的节目上。
     */
    fun overlayNowIndex(): Int {
        val now = System.currentTimeMillis()
        val list = overlayPrograms
        return list.indexOfFirst { it.isLiveAt(now) }
            .let { if (it >= 0) it else list.indexOfFirst { it.startMs > now } }
            .let { if (it >= 0) it else list.lastIndex }
    }

    val panelEntries: List<PanelEntry> = when (panel) {
        PanelKind.SOURCES -> sourceEntries()
        PanelKind.TRACKS -> trackEntries()
        PanelKind.ASPECT -> aspectEntries()
        PanelKind.DECODE -> emptyList()
        PanelKind.BACKUP -> backupEntries()
    }

    // ---------------- 设置页数据与动作 ----------------

    /** 起播缓冲可选值（毫秒）。确认键在它们之间循环。 */
    val bufferOptions = listOf(500, 1000, 1500, 3000, 5000)

    fun applySettings(new: AppSettings, tip: String? = null) {
        // 解码方式和缓冲会影响解码器/LoadControl，必须重建播放器才生效
        val needNewEngine = new.decodeMode != settings.decodeMode ||
            new.bufferMs != settings.bufferMs
        store.settings = new
        settingsVersion++
        if (needNewEngine) {
            releaseEngine()
            // 引擎被释放后 PlayerScreen 就不存在了，不重新起播的话
            // 设置页一关就是黑屏（只剩 OSD）。延后一点，等重组把新引擎装上。
            val ch = current
            if (ch != null) scope.launch { delay(120); playStream(ch) }
        }
        if (tip != null) showToast(tip)
    }

    fun clearEpgCache(): Int {
        val files = cacheDir.listFiles { f -> f.name.startsWith("epg-") && f.name.endsWith(".json") }
        var n = 0
        files?.forEach { if (it.delete()) n++ }
        return n
    }

    fun commitSettingsEdit() {
        val text = settingsEditText.trim()
        when (settingsEditField) {
            SettingsField.PLAYLIST_URL -> {
                applySettings(settings.copy(playlistUrl = text))
                settingsEditing = false
                mode = Mode.PLAYING
                loadPlaylist()
            }
            SettingsField.EPG_URL -> {
                applySettings(settings.copy(epgUrl = text), "已更新节目单地址，正在重新加载")
                settingsEditing = false
                loadEpg(text.ifBlank { playlistEpgUrl }, force = true)
            }
            SettingsField.FCC -> applySettings(settings.copy(fccServer = text), "已更新 FCC 服务器，下次换台生效")
            SettingsField.PAIRING_PORT -> applySettings(
                settings.copy(pairingPort = text.toIntOrNull()?.coerceIn(1024, 65535) ?: 8899),
                "已更新配对端口，重新启动配对后生效",
            )
            SettingsField.PAIRING_TOKEN -> applySettings(settings.copy(pairingToken = text), "已更新配对口令")
            SettingsField.BACKUP_DIR -> {
                applySettings(settings.copy(backupDir = text), "已更新备份目录：${text.ifBlank { "默认目录" }}")
            }
            SettingsField.HEADERS -> {
                store.setHeaderRules(Store.LEVEL_GLOBAL, text)
                settingsVersion++
                showToast("已保存全局请求头规则")
            }
            null -> Unit
        }
        settingsEditing = false
        settingsEditField = null
    }

    // ---------------- 添加直播源 / 节目单 ----------------

    /** 本地文件方式的起始目录。第一个不需要存储权限。 */
    fun addRoots(): List<DirEntry> = listOf(
        DirEntry("应用目录", "/sdcard/Android/data/io.wren.ministream/files", true),
        DirEntry("下载", "/sdcard/Download", true),
        DirEntry("内部存储", "/sdcard", true),
    )

    fun hasStoragePermission(): Boolean =
        androidx.core.content.ContextCompat.checkSelfPermission(
            appContext,
            android.Manifest.permission.READ_EXTERNAL_STORAGE,
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED

    fun loadDir(path: String) {
        addDir = path
        addIndex = 0
        val exts = if (addType == AddType.EPG) listOf("xml", "gz", "txt") else listOf("m3u", "m3u8", "txt")
        val entries: List<DirEntry> = if (path.isBlank()) {
            addRoots().filter { java.io.File(it.path).isDirectory }
        } else {
            val files = java.io.File(path).listFiles()
            if (files == null) {
                addHint = if (hasStoragePermission()) "无法读取这个目录" else "需要存储权限才能读取这个目录"
                emptyList()
            } else {
                files
                    .filter { it.isDirectory || exts.any { e -> it.name.endsWith(".$e", true) } }
                    .sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
                    .map { DirEntry(it.name, it.absolutePath, it.isDirectory) }
            }
        }
        addEntries = entries
        if (entries.isEmpty()) {
            if (path.isNotBlank() && addHint.isBlank()) addHint = "这个目录里没有可用的文件"
        } else {
            addHint = ""
        }
    }

    /** 进入某种添加方式：本地文件要先列目录，扫码/电脑方式要确保配对服务在跑。 */
    fun enterAddMethod() {
        if (addMethod == 0) {
            if (!hasStoragePermission()) {
                activity?.let {
                    androidx.core.app.ActivityCompat.requestPermissions(
                        it,
                        arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE),
                        1001,
                    )
                }
            }
            addHint = ""
            loadDir("")
        } else {
            startPairing()
        }
    }

    /** 真正写入设置：直播源进 sources，节目单进 epgSources。 */
    fun addSourceEntry(type: AddType, name: String, url: String, switch: Boolean) {
        val base = store.settings
        if (type == AddType.EPG) {
            val n = name.ifBlank { "节目单 ${base.epgSources.size + 1}" }
            val map = base.epgSources + (n to url)
            store.settings =
                if (switch) base.copy(epgSources = map, epgUrl = url) else base.copy(epgSources = map)
            settingsVersion++
            if (switch) {
                mode = Mode.PLAYING
                loadEpg(url, force = true)
            } else {
                showToast("已添加节目单：$n")
            }
        } else {
            val n = name.ifBlank { "直播源 ${base.sources.size + 1}" }
            val map = base.sources + (n to url)
            store.settings =
                if (switch) base.copy(sources = map, playlistUrl = url, currentSource = n)
                else base.copy(sources = map)
            settingsVersion++
            if (switch) {
                mode = Mode.PLAYING
                loadPlaylist()
            } else {
                showToast("已添加直播源：$n")
            }
        }
    }

    /** 打开本地文件浏览器里光标所在的一项：目录进去，文件直接添加并切换。 */
    fun openAddEntry() {
        val e = addEntries.getOrNull(addIndex) ?: return
        if (e.isDir) {
            addHint = ""
            loadDir(e.path)
        } else {
            val name = e.name.substringBeforeLast('.', e.name)
            addSourceEntry(addType, name, e.path, switch = true)
        }
    }

    fun openAddPanel(type: AddType) {
        addType = type
        addMethod = 0
        addInContent = false
        addDir = ""
        addEntries = emptyList()
        addIndex = 0
        addHint = ""
        mode = Mode.ADD_SOURCE
    }

    // ---------------- 设置里管理 / 删除已保存的源 ----------------
    // 已保存的源在设置里以列表样式逐条显示：确认键切换到这一条，行尾「删除」键删除。

    /** 切换到已保存列表里的某一条（直播源：加载并播放；节目单：改地址并重新加载）。 */
    fun useSource(type: AddType, name: String) {
        val base = store.settings
        val url = if (type == AddType.EPG) base.epgSources[name] else base.sources[name]
        if (url == null) {
            showToast("「$name」已经不在列表里了", true)
            return
        }
        if (type == AddType.EPG) {
            applySettings(base.copy(epgUrl = url), "已切换节目单：$name")
            loadEpg(url, force = true)
        } else {
            store.settings = base.copy(playlistUrl = url, currentSource = name)
            settingsVersion++
            mode = Mode.PLAYING
            loadPlaylist()
        }
    }

    /** 打开删除确认框（默认停在「取消」）。 */
    fun requestDelete(type: AddType, name: String) {
        if (name.isBlank()) return
        deleteName = name
        deleteChoice = 0
        deleteTarget = type
    }

    /** 删除确认框的结果：0 取消、1 删除。 */
    fun confirmDelete(choice: Int) {
        val type = deleteTarget ?: return
        val name = deleteName
        deleteChoice = choice
        deleteTarget = null
        if (choice != 1) return
        val base = store.settings
        if (type == AddType.EPG) {
            val url = base.epgSources[name] ?: return
            val map = base.epgSources - name
            // 删掉的正好是正在用的那个：地址清空，不再回落任何内置源
            store.settings = base.copy(
                epgSources = map,
                epgUrl = if (base.epgUrl == url) "" else base.epgUrl,
            )
            settingsVersion++
            if (base.epgUrl == url) loadEpg("")
            showToast("已删除节目单：$name")
        } else {
            if (!base.sources.containsKey(name)) return
            val map = base.sources - name
            // 只从「已保存的列表」里移除；正在播放的源保持播放，收藏和历史也按原名保留
            store.settings = base.copy(sources = map)
            settingsVersion++
            showToast("已删除直播源：$name")
        }
    }

    // 缓存设置行列表：移动光标只改 settingsRow，不该每次都重建整个列表（含每行 lambda）。
    // key 覆盖所有影响行内容的状态；光标位置不在其中，所以上下移动不会失效。
    val settingsRows: List<SettingsRow> = remember(
        settings, epg, epgStatus, channels, current, localIp, settingsCategory, settingsVersion,
        updateInfo, updateStatus, updateProgress
    ) { when (SettingsCategory.entries.getOrNull(settingsCategory)) {
        SettingsCategory.SOURCES -> buildList<SettingsRow> {
            add(
                SettingsRow.Action(
                    title = "添加直播源",
                    desc = "本地文件 / 手机扫码 / 电脑浏览器",
                    onRun = { openAddPanel(AddType.PLAYLIST) },
                )
            )
            if (settings.sources.isEmpty()) {
                add(
                    SettingsRow.Info(
                        title = "已保存的直播源",
                        desc = "还没有保存任何源，先用上面的「添加直播源」",
                        value = "0 个",
                    )
                )
            }
            // 列表样式：每条源一行，确认键切换，行尾「删除」键删除
            settings.sources.forEach { (name, url) ->
                add(
                    SettingsRow.SourceItem(
                        title = name,
                        desc = url,
                        active = name == settings.currentSource,
                        onUse = { useSource(AddType.PLAYLIST, name) },
                        onDelete = { requestDelete(AddType.PLAYLIST, name) },
                    )
                )
            }
            add(
                SettingsRow.Text(
                    title = "播放列表地址",
                    desc = "支持 http / file:// / 绝对路径，也可以直接粘贴 M3U 文本",
                    value = settings.playlistUrl,
                    field = SettingsField.PLAYLIST_URL,
                )
            )
            add(
                SettingsRow.Action(
                    title = "重新加载播放列表",
                    desc = "重新拉取并解析列表，频道数：${channels.size}",
                    onRun = {
                        mode = Mode.PLAYING
                        loadPlaylist()
                    },
                )
            )
        }

        SettingsCategory.EPG -> buildList<SettingsRow> {
            // 结构和「直播源」完全一致：添加 → 已保存列表 → 地址 → 重新加载 → 其余
            add(
                SettingsRow.Action(
                    title = "添加节目单",
                    desc = "本地文件 / 手机扫码 / 电脑浏览器",
                    onRun = { openAddPanel(AddType.EPG) },
                )
            )
            if (settings.epgSources.isEmpty()) {
                add(
                    SettingsRow.Info(
                        title = "已保存的节目单",
                        desc = "还没有保存任何节目单，先用上面的「添加节目单」",
                        value = "0 个",
                    )
                )
            }
            // 列表样式：每条节目单一行，确认键改用这一条，行尾「删除」键删除
            settings.epgSources.forEach { (name, url) ->
                add(
                    SettingsRow.SourceItem(
                        title = name,
                        desc = url,
                        active = url == settings.epgUrl,
                        onUse = { useSource(AddType.EPG, name) },
                        onDelete = { requestDelete(AddType.EPG, name) },
                    )
                )
            }
            add(
                SettingsRow.Text(
                    title = "节目单地址",
                    desc = "留空则用列表头部的 x-tvg-url；软件不带任何内置节目单",
                    value = settings.epgUrl,
                    field = SettingsField.EPG_URL,
                )
            )
            add(
                SettingsRow.Action(
                    title = "重新加载节目单",
                    desc = epgStatus.ifBlank { "忽略缓存，重新下载并解析" },
                    onRun = { loadEpg(settings.epgUrl.ifBlank { playlistEpgUrl }, force = true) },
                )
            )
            add(
                SettingsRow.Action(
                    title = "清除节目单缓存",
                    desc = "缓存 6 小时有效；节目单不对时先清缓存再重新加载",
                    onRun = {
                        val n = clearEpgCache()
                        epg = null
                        showToast(if (n > 0) "已清除 $n 个缓存文件" else "没有缓存文件")
                    },
                )
            )
            add(
                SettingsRow.Info(
                    title = "当前状态",
                    desc = "节目单只保留过去 3 小时到未来 30 小时的节目",
                    value = when {
                        !settings.epgEnabled -> "已关闭"
                        epg != null -> "已就绪 · ${epg?.channelCount} 个频道"
                        else -> "不可用"
                    },
                )
            )
            add(
                SettingsRow.Toggle(
                    title = "节目单显示",
                    desc = "关掉后不加载节目单，选台浮层也不显示节目单那一栏",
                    checked = settings.epgEnabled,
                    onToggle = { on ->
                        applySettings(
                            settings.copy(epgEnabled = on),
                            if (on) "节目单已打开" else "节目单已关闭",
                        )
                        if (on) {
                            loadEpg(settings.epgUrl.ifBlank { playlistEpgUrl })
                        } else {
                            epg = null
                            epgStatus = "节目单已关闭\n在「设置 → 节目单」里可以打开"
                        }
                    },
                )
            )
        }

        SettingsCategory.PLAYBACK -> listOf(
            SettingsRow.Choice(
                title = "起播缓冲",
                desc = "抗抖动余量。越小越省内存、越容易卡；不影响换台起播速度",
                value = "${settings.bufferMs} 毫秒",
                onCycle = {
                    val i = bufferOptions.indexOf(settings.bufferMs)
                    val next = bufferOptions[(i + 1) % bufferOptions.size]
                    applySettings(settings.copy(bufferMs = next), "起播缓冲已改为 $next 毫秒")
                },
            ),
            SettingsRow.Choice(
                title = "解码方式",
                desc = "自动：优先硬解、失败回落软解；系统硬解：只用硬件解码器；软解：CPU 解码，1080p 也可能卡",
                value = settings.decodeMode.label,
                onCycle = {
                    val modes = DecodeMode.entries
                    val next = modes[(settings.decodeMode.ordinal + 1) % modes.size]
                    val tip = if (next == DecodeMode.SOFTWARE) {
                        "已改为软解：软解很吃 CPU，1080p 也可能卡顿，只建议硬解不可用时用"
                    } else {
                        "解码方式已改为：${next.label}"
                    }
                    applySettings(settings.copy(decodeMode = next), tip)
                },
            ),
            SettingsRow.Toggle(
                title = "预连接下一个频道",
                desc = "占一份码流带宽，换来更快切台",
                checked = settings.prewarm,
                onToggle = { applySettings(settings.copy(prewarm = it)) },
            ),
            SettingsRow.Toggle(
                title = "换台保留上一画面",
                desc = "新画面出现前定格上一台，不黑屏",
                checked = settings.keepLastFrame,
                onToggle = { applySettings(settings.copy(keepLastFrame = it)) },
            ),
            SettingsRow.Toggle(
                title = "显示实时网速",
                desc = "右下角显示当前下载速度",
                checked = settings.showNetSpeed,
                onToggle = { applySettings(settings.copy(showNetSpeed = it)) },
            ),
        )

        SettingsCategory.MENU -> {
            val cur = current
            val isFav = cur != null && store.isFavorite(cur.id, settings.currentSource)
            listOf(
                SettingsRow.Action(
                    title = if (isFav) "取消收藏当前频道" else "收藏当前频道",
                    desc = "当前频道：${cur?.name ?: "无"}；收藏跟着「当前直播源」走，换源后要重新收藏",
                    onRun = { cur?.let { toggleFavorite(it) } },
                ),
                SettingsRow.Choice(
                    title = "画面比例",
                    desc = "确认键在 适应 / 铺满 / 裁切放大 / 固定 16:9 之间循环",
                    value = aspect.label,
                    onCycle = {
                        val modes = AspectMode.entries
                        aspect = modes[(modes.indexOf(aspect) + 1) % modes.size]
                        showToast("画面比例：${aspect.label}")
                    },
                ),
                SettingsRow.Action(
                    title = "轨道选择",
                    desc = "切换视频 / 音频轨道，可关闭音频",
                    onRun = { openPanel(PanelKind.TRACKS) },
                ),
                SettingsRow.Action(
                    title = "解码与码流",
                    desc = "当前解码器、分辨率、码率与起播耗时拆解",
                    onRun = { openPanel(PanelKind.DECODE) },
                ),
                SettingsRow.Action(
                    title = "已保存的直播源",
                    desc = "在已保存的源之间快速切换",
                    onRun = { openPanel(PanelKind.SOURCES) },
                ),
                SettingsRow.Action(
                    title = "重新加载播放列表",
                    desc = "重新拉取并解析列表，频道数：${channels.size}",
                    onRun = {
                        mode = Mode.PLAYING
                        loadPlaylist()
                    },
                ),
            )
        }

        SettingsCategory.NETWORK -> listOf(
            SettingsRow.Toggle(
                title = "启用 FCC 快速切台",
                desc = "关闭后走纯组播，即使配了服务器地址也不使用 FCC",
                checked = settings.fccEnabled,
                onToggle = { on ->
                    applySettings(settings.copy(fccEnabled = on), if (on) "FCC 已开启" else "FCC 已关闭，下次换台生效")
                },
            ),
            SettingsRow.Text(
                title = "FCC 服务器",
                desc = "IP:端口，用于组播快速切台；留空不启用",
                value = settings.fccServer,
                field = SettingsField.FCC,
            ),
            SettingsRow.Text(
                title = "配对端口",
                desc = "手机浏览器访问本机用的端口",
                value = settings.pairingPort.toString(),
                field = SettingsField.PAIRING_PORT,
                numeric = true,
            ),
            SettingsRow.Text(
                title = "配对口令",
                desc = "留空则局域网内无需口令",
                value = settings.pairingToken,
                field = SettingsField.PAIRING_TOKEN,
            ),
            SettingsRow.Info(
                title = "手机访问地址",
                desc = "在手机浏览器里打开即可推送列表、导出配置",
                value = "http://${localIp.ifBlank { "本机IP" }}:${settings.pairingPort}/?k=${settings.pairingToken}",
            ),
            SettingsRow.Action(
                title = "启动手机配对服务",
                desc = "重新启动配对服务（改端口/口令后用）",
                onRun = {
                    startPairing()
                    showToast("配对已启动：http://$localIp:${settings.pairingPort}/?k=${settings.pairingToken}")
                },
            ),
        )

        SettingsCategory.ADVANCED -> listOf(
            SettingsRow.Text(
                title = "全局请求头规则",
                desc = "每行：主机模式|头名|头值　例：39.134.115.*|Referer|http://a/",
                value = store.getHeaderRulesText(Store.LEVEL_GLOBAL),
                field = SettingsField.HEADERS,
                multiline = true,
            ),
            SettingsRow.Text(
                title = "备份目录",
                desc = "留空用默认目录；可填任意可写绝对路径，如 /sdcard/MARS备份",
                value = settings.backupDir,
                field = SettingsField.BACKUP_DIR,
            ),
            SettingsRow.Action(
                title = "备份配置",
                desc = "把直播源、收藏、历史、请求头等全部设置存到「备份目录」",
                onRun = { backupConfig() },
            ),
            SettingsRow.Action(
                title = "恢复配置",
                desc = "从本机备份里选一份恢复（会覆盖当前全部设置）",
                onRun = { openPanel(PanelKind.BACKUP) },
            ),
            SettingsRow.Action(
                title = "清除观看历史",
                desc = "清空「最近」栏目和历史记录，收藏不受影响",
                onRun = {
                    store.clearHistory()
                    rebuildGroups()
                    showToast("已清除观看历史")
                },
            ),
            SettingsRow.Action(
                title = "恢复默认设置",
                desc = "保留直播源地址，其余全部恢复默认",
                onRun = {
                    store.setHeaderRules(Store.LEVEL_GLOBAL, "")
                    applySettings(
                        AppSettings(
                            playlistUrl = settings.playlistUrl,
                            sources = settings.sources,
                            currentSource = settings.currentSource,
                        ),
                        "已恢复默认设置",
                    )
                },
            ),
        )

        SettingsCategory.EXTRA -> buildList<SettingsRow> {
            add(
                SettingsRow.Toggle(
                    title = "开机自启",
                    desc = "开机后自动打开 MARS TV（国产盒子需在系统里允许自启动）",
                    checked = settings.autoStart,
                    onToggle = { on ->
                        applySettings(settings.copy(autoStart = on), if (on) "开机自启已开启" else "开机自启已关闭")
                    },
                )
            )
            add(
                SettingsRow.Toggle(
                    title = "画中画",
                    desc = "按 HOME 退到后台时以小窗继续播放（Android 8+）",
                    checked = settings.pipEnabled,
                    onToggle = { on ->
                        applySettings(settings.copy(pipEnabled = on), if (on) "画中画已开启" else "画中画已关闭")
                    },
                )
            )
            add(
                SettingsRow.Toggle(
                    title = "多画面总开关",
                    desc = "关掉后不显示多画面入口，也不会创建多路播放器",
                    checked = settings.multiViewEnabled,
                    onToggle = { on ->
                        if (!on && mode == Mode.MULTIVIEW) exitMultiView()
                        applySettings(settings.copy(multiViewEnabled = on), if (on) "多画面已开启" else "多画面已关闭")
                    },
                )
            )
            if (settings.multiViewEnabled) {
                add(
                    SettingsRow.Choice(
                        title = "多画面布局",
                        desc = "同时播放几个画面；路数越多对解码器压力越大",
                        value = when (settings.multiViewLayout) {
                            1 -> "单画面"
                            2 -> "二宫格"
                            else -> "四宫格"
                        },
                        onCycle = {
                            val next = when (settings.multiViewLayout) { 1 -> 2; 2 -> 4; else -> 1 }
                            applySettings(settings.copy(multiViewLayout = next), "布局已切换为 $next 画面")
                        },
                    )
                )
                add(
                    SettingsRow.Action(
                        title = "进入多画面",
                        desc = "立即按当前布局打开多路同看；播放页按菜单键也能进",
                        onRun = { enterMultiView() },
                    )
                )
            }
        }

        SettingsCategory.ABOUT -> buildList<SettingsRow> {
            add(
                SettingsRow.Info(
                    title = "版本",
                    desc = APP_NAME,
                    value = APP_VERSION,
                )
            )
            add(
                SettingsRow.Action(
                    title = "检查更新",
                    desc = if (updateStatus.isNotBlank()) updateStatus
                           else if (updateInfo != null && updateRepo.isNewer(updateInfo!!.versionName, APP_VERSION))
                               "发现新版本 ${updateInfo!!.versionName} · ${updateInfo!!.publishedAt.take(10)}"
                           else "从 GitHub Releases 检查最新版本",
                    onRun = {
                        val info = updateInfo
                        if (info != null && updateRepo.isNewer(info.versionName, APP_VERSION) && updateStatus.isBlank()) {
                            downloadAndInstall(info)
                        } else {
                            checkUpdate()
                        }
                    },
                )
            )
            if (updateInfo != null && updateStatus.isNotBlank() && updateProgress > 0) {
                add(
                    SettingsRow.Info(
                        title = "下载进度",
                        desc = updateInfo!!.versionName,
                        value = "$updateProgress%",
                    )
                )
            }
            add(
                SettingsRow.Info(
                    title = "播放内核",
                    desc = "机顶盒硬解 + 本地 RTP/UDP 组播",
                    value = "Media3 1.5.1 · FFmpeg 6.0 音频软解",
                )
            )
            add(
                SettingsRow.Info(
                    title = "已知限制",
                    desc = "按需求未实现的功能",
                    value = "回看/时移、字幕、画中画、开机自启",
                )
            )
        }

        null -> emptyList()
    } }

    fun activateSettingsRow() {
        when (val row = settingsRows.getOrNull(settingsRow)) {
            is SettingsRow.Toggle -> row.onToggle(!row.checked)
            is SettingsRow.Choice -> row.onCycle()
            is SettingsRow.Action -> row.onRun()
            is SettingsRow.SourceItem -> row.onUse()
            is SettingsRow.Text -> {
                settingsEditField = row.field
                settingsEditText = row.value
                settingsEditing = true
            }
            is SettingsRow.Info, null -> Unit
        }
    }

    /** 焦点在行尾「删除」键上时按确认键：删掉当前这一行（会先弹确认框）。 */
    fun activateDelete() {
        (settingsRows.getOrNull(settingsRow) as? SettingsRow.SourceItem)?.onDelete?.invoke()
    }

    // 扫码 / 电脑添加时轮询配对服务写进 Store 的设置，收到就自动生效
    val latestSettings by androidx.compose.runtime.rememberUpdatedState(settings)
    LaunchedEffect(mode) {
        if (mode != Mode.ADD_SOURCE) return@LaunchedEffect
        while (true) {
            delay(2000)
            val s = store.settings
            val old = latestSettings
            if (s == old) continue
            settingsVersion++
            when {
                s.playlistUrl != old.playlistUrl -> {
                    showToast("已切换到直播源：${s.currentSource.ifBlank { "新源" }}")
                    mode = Mode.PLAYING
                    loadPlaylist()
                    break
                }
                s.epgUrl != old.epgUrl -> {
                    showToast("已切换节目单")
                    mode = Mode.PLAYING
                    loadEpg(s.epgUrl, force = true)
                    break
                }
                else -> showToast("已收到新的添加请求")
            }
        }
    }

    // ---------------- 按键 ----------------

    /** 执行等待中的确认键短按动作（选台浮层换台）。 */
    fun runPendingOk(): Boolean = when {
        mode == Mode.OVERLAY && pendingOverlayOk -> {
            pendingOverlayOk = false
            when {
                // 节目单列只浏览不选：确认键在这里什么都不做
                focusEpgColumn -> Unit
                focusChannelColumn -> {
                    val ch = groups.getOrNull(groupIndex)?.channels?.getOrNull(channelIndex)
                    if (mvTarget >= 0 && mode == Mode.OVERLAY) {
                        // 从多画面进来的选台：只替换高亮格子，不退出多画面
                        if (ch != null) playInCell(mvTarget, ch)
                        mvTarget = -1
                        mode = Mode.MULTIVIEW
                    } else {
                        if (ch != null) playStream(ch)
                        mode = Mode.PLAYING
                    }
                    osdVisible = true
                }
                else -> focusChannelColumn = true
            }
            true
        }
        else -> false
    }

    /** 兜底：个别遥控器只发按下不发抬起，1.2 秒后还没等到抬起就照常执行。 */
    fun schedulePendingOk() {
        scope.launch {
            delay(1200)
            runPendingOk()
        }
    }

    /**
     * 确认键按下后开始计时：按住满 HOLD_MS 还没抬起就算长按，执行 longAction。
     *
     * 以前靠「自动重复事件数够 8 次」判定长按，但有些遥控器（和 adb 的 --longpress）
     * 根本不产生重复事件，结果长按只会当成短按执行。改成按时间判定后两者都能用。
     */
    fun startOkHold(longAction: () -> Unit) {
        okHeld = true
        okLongFired = false
        scope.launch {
            delay(HOLD_MS)
            if (okHeld && !okLongFired) {
                okLongFired = true
                pendingOverlayOk = false
                longAction()
            }
        }
        schedulePendingOk()
    }

    fun openOverlay() {
        syncIndicesToCurrent()
        focusChannelColumn = true
        focusEpgColumn = false
        epgCursor = -1
        mode = Mode.OVERLAY
        osdVisible = true
    }

    val handleKey: (Int, Boolean) -> Boolean = handleKey@{ code, repeat ->
        var handled = true
        // 任何非确认键都会取消「等待抬起」的短按动作
        if (code != KeyEvent.KEYCODE_DPAD_CENTER && code != KeyEvent.KEYCODE_ENTER &&
            code != KeyEvent.KEYCODE_NUMPAD_ENTER
        ) {
            pendingOverlayOk = false
        }
        if (exitPrompt) {
            // 确认框打开时按键全部归它：左右选、确认执行、返回取消
            when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN ->
                    exitChoice = 1 - exitChoice
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                    if (!repeat) confirmExit(exitChoice)
                KeyEvent.KEYCODE_BACK -> exitPrompt = false
                else -> handled = false
            }
        } else if (deleteTarget != null) {
            // 删除确认框：和退出确认框同一套按键逻辑，默认停在「取消」
            when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN ->
                    deleteChoice = 1 - deleteChoice
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                    if (!repeat) confirmDelete(deleteChoice)
                KeyEvent.KEYCODE_BACK -> deleteTarget = null
                else -> handled = false
            }
        } else when (mode) {
            Mode.SETTINGS -> {
                val catCount = SettingsCategory.entries.size
                if (settingsEditing) {
                    // 编辑态：除了确认/返回，其余按键全部放给输入框和软键盘
                    when (code) {
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                        KeyEvent.KEYCODE_NUMPAD_ENTER -> if (!repeat) commitSettingsEdit()
                        KeyEvent.KEYCODE_BACK -> {
                            settingsEditing = false
                            settingsEditField = null
                        }
                        else -> handled = false
                    }
                } else {
                    when (code) {
                        KeyEvent.KEYCODE_DPAD_UP ->
                            if (settingsInContent) {
                                settingsOnDelete = false
                                settingsRow = (settingsRow - 1).coerceAtLeast(0)
                            } else {
                                settingsCategory = (settingsCategory - 1 + catCount + 1) % (catCount + 1)
                                settingsRow = 0
                            }
                        KeyEvent.KEYCODE_DPAD_DOWN ->
                            if (settingsInContent) {
                                settingsOnDelete = false
                                settingsRow = (settingsRow + 1).coerceAtMost(settingsRows.lastIndex.coerceAtLeast(0))
                            } else {
                                settingsCategory = (settingsCategory + 1) % (catCount + 1)
                                settingsRow = 0
                            }
                        // 左键：先从行尾的「删除」键退回这一行，再从内容区退回左栏
                        KeyEvent.KEYCODE_DPAD_LEFT ->
                            if (settingsInContent) {
                                if (settingsOnDelete) settingsOnDelete = false else settingsInContent = false
                            }
                        // 右键：从左栏进内容区；已经在一行上时，把焦点移到行尾的「删除」键
                        KeyEvent.KEYCODE_DPAD_RIGHT ->
                            if (!settingsInContent && settingsCategory < catCount) {
                                settingsInContent = true
                                settingsRow = 0
                                settingsOnDelete = false
                            } else if (settingsInContent &&
                                settingsRows.getOrNull(settingsRow) is SettingsRow.SourceItem
                            ) {
                                settingsOnDelete = true
                            }
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                        KeyEvent.KEYCODE_NUMPAD_ENTER -> if (!repeat) {
                            if (!settingsInContent) {
                                if (settingsCategory >= catCount) mode = Mode.PLAYING
                                else {
                                    settingsInContent = true
                                    settingsRow = 0
                                    settingsOnDelete = false
                                }
                            } else if (settingsOnDelete) {
                                activateDelete()
                            } else {
                                activateSettingsRow()
                            }
                        }
                        KeyEvent.KEYCODE_BACK ->
                            if (settingsInContent) {
                                if (settingsOnDelete) settingsOnDelete = false else settingsInContent = false
                            } else mode = Mode.PLAYING
                        else -> handled = false
                    }
                }
            }

            Mode.ADD_SOURCE -> {
                if (!addInContent) {
                    when (code) {
                        KeyEvent.KEYCODE_DPAD_UP -> addMethod = (addMethod - 1 + 3) % 3
                        KeyEvent.KEYCODE_DPAD_DOWN -> addMethod = (addMethod + 1) % 3
                        KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER,
                        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                            addInContent = true
                            enterAddMethod()
                        }
                        KeyEvent.KEYCODE_BACK -> mode = Mode.SETTINGS
                        else -> handled = false
                    }
                } else if (addMethod == 0) {
                    // 本地文件浏览
                    when (code) {
                        KeyEvent.KEYCODE_DPAD_UP -> addIndex = (addIndex - 1).coerceAtLeast(0)
                        KeyEvent.KEYCODE_DPAD_DOWN ->
                            addIndex = (addIndex + 1).coerceAtMost(addEntries.lastIndex.coerceAtLeast(0))
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                        KeyEvent.KEYCODE_NUMPAD_ENTER -> if (!repeat) openAddEntry()
                        KeyEvent.KEYCODE_DPAD_LEFT -> addInContent = false
                        KeyEvent.KEYCODE_BACK ->
                            if (addDir.isBlank()) {
                                addInContent = false
                            } else {
                                loadDir(java.io.File(addDir).parent.orEmpty())
                            }
                        else -> handled = false
                    }
                } else {
                    // 扫码 / 电脑方式：内容区只需要看，左键或返回键回左栏
                    when (code) {
                        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_BACK -> addInContent = false
                        else -> handled = false
                    }
                }
            }

            Mode.PLAYING -> when (code) {
                KeyEvent.KEYCODE_DPAD_UP -> { stepChannel(-1); osdVisible = true }
                KeyEvent.KEYCODE_DPAD_DOWN -> { stepChannel(1); osdVisible = true }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    openOverlay()
                }
                KeyEvent.KEYCODE_MENU -> { openSettings(); osdVisible = true }
                // 返回键只管退出：第一次提示，2 秒内再按一次弹确认框。
                // 以前这里会顺手打开选台浮层，和「退出」抢同一个键，现在去掉了。
                KeyEvent.KEYCODE_BACK -> backTwice()
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    engine?.player?.let { it.playWhenReady = !it.playWhenReady }
                    osdVisible = true
                }
                // 多画面快捷入口：快进键 / TV 键（开关关闭时这两个键不响应，交给系统）
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_TV -> {
                    if (settings.multiViewEnabled) {
                        enterMultiView()
                        true
                    } else handled = false
                }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> osdVisible = true
                // 数字键直接选台：按 1-3 位频道号，2 秒不按或满 3 位就跳
                KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_3,
                KeyEvent.KEYCODE_4, KeyEvent.KEYCODE_5, KeyEvent.KEYCODE_6, KeyEvent.KEYCODE_7,
                KeyEvent.KEYCODE_8, KeyEvent.KEYCODE_9 -> onDigit(code - KeyEvent.KEYCODE_0)
                KeyEvent.KEYCODE_NUMPAD_0, KeyEvent.KEYCODE_NUMPAD_1, KeyEvent.KEYCODE_NUMPAD_2,
                KeyEvent.KEYCODE_NUMPAD_3, KeyEvent.KEYCODE_NUMPAD_4, KeyEvent.KEYCODE_NUMPAD_5,
                KeyEvent.KEYCODE_NUMPAD_6, KeyEvent.KEYCODE_NUMPAD_7, KeyEvent.KEYCODE_NUMPAD_8,
                KeyEvent.KEYCODE_NUMPAD_9 -> onDigit(code - KeyEvent.KEYCODE_NUMPAD_0)
                else -> handled = false
            }

            Mode.MULTIVIEW -> when (code) {
                // 上下左右切换高亮格子；1/2/4 宫格按实际格子数循环
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    val n = multiView?.count ?: 1
                    if (n > 1) {
                        val step = if (code == KeyEvent.KEYCODE_DPAD_DOWN ||
                            code == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1
                        mvFocus = (mvFocus + step + n) % n
                    }
                    osdVisible = true
                }
                // 确认键：把高亮格子切到选台浮层，选台后只换这一格
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (!repeat) {
                        mvTarget = mvFocus
                        syncIndicesToCurrent()
                        focusChannelColumn = true
                        focusEpgColumn = false
                        epgCursor = -1
                        // 借用 OVERLAY 浮层选台，返回时回到 MULTIVIEW
                        overlayReturn = Mode.MULTIVIEW
                        mode = Mode.OVERLAY
                        osdVisible = true
                    }
                }
                KeyEvent.KEYCODE_MENU -> openSettings()
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_TV -> {
                    if (!repeat) exitMultiView()
                }
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    multiView?.setPlayWhenReady(multiView?.allCells()?.firstOrNull()?.engine?.player?.playWhenReady != true)
                    osdVisible = true
                }
                else -> handled = false
            }

            Mode.OVERLAY -> when (code) {
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (focusEpgColumn) {
                        epgCursor = (epgCursor - 1).coerceAtLeast(0)
                    } else if (focusChannelColumn) {
                        channelIndex = (channelIndex - 1).coerceAtLeast(0)
                        epgCursor = -1
                    } else {
                        groupIndex = (groupIndex - 1).coerceAtLeast(0)
                        channelIndex = 0
                        epgCursor = -1
                    }
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (focusEpgColumn) {
                        epgCursor = (epgCursor + 1).coerceAtMost(overlayPrograms.lastIndex.coerceAtLeast(0))
                    } else if (focusChannelColumn) {
                        val last = (groups.getOrNull(groupIndex)?.channels?.lastIndex ?: 0)
                        channelIndex = (channelIndex + 1).coerceAtMost(last)
                        epgCursor = -1
                    } else {
                        groupIndex = (groupIndex + 1).coerceAtMost(groups.lastIndex.coerceAtLeast(0))
                        channelIndex = 0
                        epgCursor = -1
                    }
                }
                // 三列焦点：栏目 ← 频道 ← 节目单
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (focusEpgColumn) {
                        focusEpgColumn = false
                        focusChannelColumn = true
                    } else {
                        focusChannelColumn = false
                    }
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    when {
                        focusEpgColumn -> Unit
                        !focusChannelColumn -> focusChannelColumn = true
                        // 节目单开着且这个频道有节目才能进第三列
                        settings.epgEnabled && overlayPrograms.isNotEmpty() -> {
                            focusEpgColumn = true
                            epgCursor = overlayNowIndex().coerceAtLeast(0)
                        }
                    }
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (!repeat) {
                        // 短按动作延后到抬起时执行（handleKeyUp），长按只做收藏
                        pendingOverlayOk = true
                        startOkHold {
                            if (mode == Mode.OVERLAY && !focusEpgColumn) {
                                groups.getOrNull(groupIndex)?.channels?.getOrNull(channelIndex)
                                    ?.let { toggleFavorite(it) }
                            }
                        }
                    }
                }
                KeyEvent.KEYCODE_MENU -> openSettings()
                // 浮层开着时返回键只负责关浮层，不参与退出流程
                KeyEvent.KEYCODE_BACK -> {
                    mode = if (mvTarget >= 0) Mode.MULTIVIEW else overlayReturn
                    mvTarget = -1
                }
                else -> handled = false
            }

            Mode.PANEL -> when (code) {
                KeyEvent.KEYCODE_DPAD_UP -> panelIndex = (panelIndex - 1).coerceAtLeast(0)
                KeyEvent.KEYCODE_DPAD_DOWN ->
                    panelIndex = (panelIndex + 1).coerceAtMost(panelEntries.lastIndex.coerceAtLeast(0))
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    // 面板里确认键就是短按执行；删除源改到「设置」里做，不再用长按
                    if (!repeat) panelEntries.getOrNull(panelIndex)?.action?.invoke()
                }
                // 面板是设置页（或选台浮层）的二级页面：返回键回到来处
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_BACK -> mode = panelReturn
                KeyEvent.KEYCODE_MENU -> mode = Mode.PLAYING
                else -> handled = false
            }
        }
        handled
    }

    /**
     * 确认键抬起时才执行短按动作。
     * 以前按下就执行，长按（收藏 / 删除）会先触发一次「换台 / 切换源」，
     * 结果长按既换了台又没做成收藏，面板也已经关了。
     */
    val handleKeyUp: (Int) -> Boolean = handleKeyUp@{ code ->
        val isOk = code == KeyEvent.KEYCODE_DPAD_CENTER ||
            code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER
        if (!isOk) {
            false
        } else {
            okHeld = false
            if (okLongFired) {
                // 长按已经处理过，抬起不再执行短按动作
                okLongFired = false
                true
            } else {
                runPendingOk()
            }
        }
    }

    // ---------------- 副作用 ----------------

    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
        // 冷启动优化：先建好播放器（FFmpeg 初始化 / MediaCodec 查询），
        // 和下面的播放列表下载并行，省掉串行等待的那几百毫秒。
        ensureEngine()
        if (settings.playlistUrl.isNotBlank()) loadPlaylist()
    }

    LaunchedEffect(mode) {
        runCatching { focusRequester.requestFocus() }
    }

    // OSD 无操作 6 秒后自动淡出（只在纯播放状态）
    LaunchedEffect(osdVisible, mode, current?.id) {
        if (osdVisible && mode == Mode.PLAYING) {
            delay(6000)
            osdVisible = false
        }
    }

    // 新台首帧渲染（或播放出错）就撤掉定格画面；启动图跟着首帧走
    androidx.compose.runtime.DisposableEffect(engine) {
        val e = engine
        e?.onFirstFrameRendered = { freezer.releaseSoon(); showSplash = false }
        e?.onPlaybackFailed = { onPlaybackFailed() }
        onDispose {
            e?.onFirstFrameRendered = null
            e?.onPlaybackFailed = null
            freezer.release()
        }
    }

    // 每秒采样一次播放指标
    LaunchedEffect(engine) {
        while (true) {
            val e = engine
            if (e != null) {
                val vf = e.videoFormat
                val audioGroup = e.player.currentTracks.groups
                    .firstOrNull { it.type == C.TRACK_TYPE_AUDIO }
                snapshot = PlayerSnapshot(
                    videoCodec = e.videoCodec,
                    decoderName = e.videoDecoderName,
                    hardware = e.isHardwareDecoded,
                    width = vf?.width ?: 0,
                    height = vf?.height ?: 0,
                    // TS 直播流常不带 frameRate / bitrate，退回实测值
                    frameRate = vf?.frameRate?.takeIf { it > 0f } ?: e.measuredFps,
                    bitrate = (vf?.bitrate?.takeIf { it > 0 } ?: 0).toLong()
                        .takeIf { it > 0 } ?: (e.bytesPerSecond * 8),
                    bytesPerSecond = e.bytesPerSecond,
                    latencyMs = (e.player.bufferedPosition - e.player.currentPosition)
                        .coerceAtLeast(0L),
                    audioMime = e.audioFormat?.sampleMimeType.orEmpty(),
                    audioSupported = audioGroup?.isSupported ?: true,
                    audioDecoder = e.audioDecoderName,
                )
            }
            delay(1000)
        }
    }

    val nowNext by produceState(initialValue = NowNext(null, null), current, epg) {
        while (true) {
            val ch = current
            value = if (ch != null) epg?.nowNext(ch) ?: NowNext(null, null)
            else NowNext(null, null)
            delay(30_000)
        }
    }

    // ---------------- 界面 ----------------

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(focusRequester)
            .focusable()
            .onPreviewKeyEvent { ev ->
                val native = ev.nativeKeyEvent
                if (native.action != KeyEvent.ACTION_DOWN) return@onPreviewKeyEvent false
                handleKey(native.keyCode, native.repeatCount > 0)
            }
    ) {
        if (mode == Mode.MULTIVIEW && multiView != null) {
            MultiViewScreen(
                vm = multiView,
                focused = mvFocus,
                cellNames = mvNames,
                modifier = Modifier.fillMaxSize(),
            )
        } else if (engine != null) {
            PlayerScreen(
                engine = engine,
                aspect = aspect,
                freezer = freezer,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            LoadingScreen(
                text = if (loading) "正在加载…" else "按菜单键进入设置",
                modifier = Modifier.fillMaxSize(),
            )
        }

        // 冷启动 / 加载中 / 播放失败：盖一张启动图，不让用户对着黑屏。
        // 首帧渲染后自动撤掉；设置页和浮层画在它后面，不会被挡住。
        if (showSplash) {
            SplashScreen(
                hint = when {
                    loading -> "正在加载播放列表…"
                    current == null -> "按菜单键进入设置，添加直播源"
                    else -> "正在起播…"
                },
                modifier = Modifier.fillMaxSize(),
            )
        }

        // ---- OSD：左上频道信息、右上频道号与时间、右下网速 ----
        val showOsd = osdVisible || mode != Mode.PLAYING
        if (showOsd && mode != Mode.SETTINGS) {
            current?.let { ch ->
                ChannelBadge(
                    channel = ch,
                    modifier = Modifier.align(Alignment.TopStart).padding(start = 40.dp, top = 32.dp),
                )
                ClockAndNumber(
                    channelNumber = ch.number,
                    modifier = Modifier.align(Alignment.TopEnd).padding(end = 40.dp, top = 28.dp),
                )
            }
            if (settings.showNetSpeed) {
                NetSpeed(
                    bytesPerSecond = snapshot.bytesPerSecond,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(end = 40.dp, bottom = 30.dp),
                )
            }
        }

        // 数字键选台：已输入的频道号
        if (digitBuffer.isNotBlank()) {
            DigitInput(
                text = digitBuffer,
                modifier = Modifier.align(Alignment.TopEnd).padding(end = 40.dp, top = 96.dp),
            )
        }

        when (mode) {
            Mode.OVERLAY -> ChannelOverlay(
                groups = groups,
                groupIndex = groupIndex,
                channelIndex = channelIndex,
                focusChannelColumn = focusChannelColumn,
                playingChannelId = current?.id.orEmpty(),
                epg = epg,
                favorites = favorites,
                showEpg = settings.epgEnabled,
                epgTitle = overlayChannel?.name.orEmpty(),
                epgPrograms = overlayPrograms,
                epgStatus = epgStatus,
                focusEpgColumn = focusEpgColumn,
                epgCursor = epgCursor,
                onEpgClick = { epgCursor = it; focusEpgColumn = true },
                onGroupClick = {
                    groupIndex = it
                    channelIndex = 0
                    focusChannelColumn = true
                    focusEpgColumn = false
                    epgCursor = -1
                },
                onChannelClick = {
                    channelIndex = it
                    val ch = groups.getOrNull(groupIndex)?.channels?.getOrNull(it)
                    if (mvTarget >= 0) {
                        if (ch != null) playInCell(mvTarget, ch)
                        mvTarget = -1
                        mode = Mode.MULTIVIEW
                    } else {
                        if (ch != null) playStream(ch)
                        mode = Mode.PLAYING
                    }
                    osdVisible = true
                },
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 40.dp, top = 110.dp, bottom = 110.dp),
            )

            Mode.PANEL -> {
                PlayInfoBlock(
                    channel = current,
                    nowNext = nowNext,
                    snapshot = snapshot,
                    modifier = Modifier.align(Alignment.BottomStart).padding(start = 40.dp, bottom = 96.dp),
                )
            }

            Mode.MULTIVIEW -> Unit // 画面已在上面的 MultiViewScreen 渲染
            Mode.SETTINGS -> Unit
            Mode.ADD_SOURCE -> Unit
            Mode.PLAYING -> Unit
        }

        if (mode == Mode.PANEL) {
            val panelModifier = Modifier
                .align(Alignment.CenterStart)
                .padding(start = 40.dp, top = 110.dp, bottom = 220.dp)
            when (panel) {
                PanelKind.DECODE -> DecodeInfoPanel(
                    snapshot = snapshot,
                    startSummary = engine?.metrics?.summary().orEmpty(),
                    fccState = when {
                        !settings.fccEnabled -> "已手动关闭"
                        settings.fccServer.isBlank() -> "未配置"
                        engine?.metrics?.fccUsed == true ->
                            "已生效（单播 ${engine.metrics.fccUnicastPackets} 包）"
                        else -> "已配置但服务器不可达，已回落纯组播"
                    },
                    decoderDetail = snapshot.decoderName.ifBlank { snapshot.videoCodec },
                    decodeMode = (engine?.decodeMode ?: settings.decodeMode).label,
                    hardware = snapshot.hardware,
                    modifier = panelModifier,
                )
                else -> SidePanel(
                    title = panel.title,
                    items = panelEntries.map { it.item },
                    selectedIndex = panelIndex,
                    onClick = { panelIndex = it; panelEntries.getOrNull(it)?.action?.invoke() },
                    modifier = panelModifier,
                    footer = when (panel) {
                        PanelKind.SOURCES -> "确认 切换　返回 回到设置　删除请到「设置 → 直播源」"
                        PanelKind.BACKUP -> "确认 恢复这份备份　返回 回到设置"
                        else -> "确认 选择　返回 回到设置"
                    },
                )
            }
        }

        if (mode == Mode.SETTINGS) {
            val editingRow = settingsRows.getOrNull(settingsRow) as? SettingsRow.Text
            SettingsScreen(
                categoryIndex = settingsCategory,
                inContent = settingsInContent,
                rows = settingsRows,
                rowIndex = settingsRow,
                editing = settingsEditing,
                editTitle = editingRow?.title.orEmpty(),
                editValue = settingsEditText,
                editMultiline = editingRow?.multiline == true,
                editNumeric = editingRow?.numeric == true,
                onEditChange = { settingsEditText = it },
                onEditCommit = { commitSettingsEdit() },
                onCategoryClick = { idx ->
                    settingsCategory = idx
                    settingsRow = 0
                    settingsInContent = false
                    if (idx >= SettingsCategory.entries.size) mode = Mode.PLAYING
                },
                onRowClick = { idx ->
                    settingsRow = idx
                    settingsInContent = true
                    activateSettingsRow()
                },
                version = APP_VERSION,
                appName = APP_NAME,
                deleteFocused = settingsOnDelete,
                onDeleteClick = { activateDelete() },
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (mode == Mode.ADD_SOURCE) {
            AddSourceScreen(
                type = addType,
                methodIndex = addMethod,
                inContent = addInContent,
                pairingUrl = "http://${localIp.ifBlank { "本机IP" }}:${settings.pairingPort}/?k=${settings.pairingToken}",
                dirPath = addDir,
                entries = addEntries,
                entryIndex = addIndex,
                hint = addHint,
                onMethodClick = { idx ->
                    if (idx < 0) {
                        mode = Mode.SETTINGS
                    } else {
                        addMethod = idx
                        addInContent = true
                        enterAddMethod()
                    }
                },
                onEntryClick = { idx ->
                    addIndex = idx
                    openAddEntry()
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (exitPrompt) {
            Box(Modifier.fillMaxSize().background(Color(0x66000000)))
            ExitConfirmDialog(
                selectedIndex = exitChoice,
                onClick = { confirmExit(it) },
                modifier = Modifier.align(Alignment.Center),
            )
        }
        // 删除确认框：盖在设置页上面，按键在 handleKey 里已经先被它拦走
        deleteTarget?.let { target ->
            Box(Modifier.fillMaxSize().background(Color(0x99000000)))
            ConfirmDialog(
                title = "删除${target.title}",
                message = "要把「$deleteName」从已保存的列表里移除吗？",
                selectedIndex = deleteChoice,
                onClick = { confirmDelete(it) },
                modifier = Modifier.align(Alignment.Center),
            )
        }

        // 提示条放在最后画：设置页是全屏不透明的，放前面会被它盖住
        if (toast.isNotBlank()) {
            StatusToast(
                text = toast,
                isError = toastIsError,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 96.dp),
            )
        }

    }

    // 按键交给 Activity 拦截（handleKey 每次重组都是新闭包，所以把它当 key）
    androidx.compose.runtime.DisposableEffect(activity, handleKey) {
        activity?.keyHandler = handleKey
        onDispose { if (activity?.keyHandler === handleKey) activity.keyHandler = null }
    }
    androidx.compose.runtime.DisposableEffect(activity, handleKeyUp) {
        activity?.keyUpHandler = handleKeyUp
        onDispose { if (activity?.keyUpHandler === handleKeyUp) activity.keyUpHandler = null }
    }

    // 离开页面时停掉配对服务
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { stopPairing() }
    }
}
