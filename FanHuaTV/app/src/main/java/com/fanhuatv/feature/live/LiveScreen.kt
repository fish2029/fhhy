package com.fanhuatv.feature.live

import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.navigation.NavController
import com.fanhuatv.core.model.AppConfig
import com.fanhuatv.core.model.LiveChannel
import com.fanhuatv.core.util.Resource
import kotlinx.coroutines.launch

/** 直播页：进页直接开播，画面在上，下方左侧频道分组、右侧频道列表，点频道即播。 */
@Composable
fun LiveScreen(
    config: AppConfig?,
    navController: NavController,
    vm: LiveViewModel = hiltViewModel()
) {
    val liveUrl by vm.liveUrl.collectAsStateWithLifecycle(initialValue = "")
    val channelsState by vm.channels.collectAsStateWithLifecycle()

    // 订阅直播源和手动直播源任一就绪都触发加载；config 变化也要重试——
    // 首次进页时配置可能还没加载完，只盯 liveUrl 会永远错过订阅里的直播源
    LaunchedEffect(liveUrl, config?.liveSources?.size) {
        if (liveUrl.isNotBlank() || config?.liveSources?.isNotEmpty() == true) vm.loadChannels(config)
    }

    when (val state = channelsState) {
        is Resource.Loading -> Box(Modifier.fillMaxSize(), Alignment.Center) {
            CircularProgressIndicator()
        }
        is Resource.Error -> Box(Modifier.fillMaxSize(), Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(state.message, color = com.fanhuatv.ui.theme.TextPrimary)
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { vm.loadChannels() },
                    shape = com.fanhuatv.ui.theme.buttonShape(),
                    colors = com.fanhuatv.ui.theme.materialButtonColors(),
                    modifier = Modifier.then(com.fanhuatv.ui.theme.materialButtonBackground())
                ) { Text("重试", color = com.fanhuatv.ui.theme.materialButtonTextColor()) }
            }
        }
        is Resource.Success -> LivePlayerPanel(
            channels = state.data,
            navController = navController,
            engine = vm.engine
        )
    }
}

/** 记住上次看的频道：切走再回来接着播，而不是每次都从头一个开始 */
private var lastChannelKey: String = ""

@Composable
private fun LivePlayerPanel(
    channels: List<LiveChannel>,
    navController: NavController,
    engine: com.fanhuatv.player.Media3Engine
) {
    // 分组保持源文件原顺序，不重排
    val grouped: List<Pair<String, List<LiveChannel>>> = remember(channels) {
        channels.groupBy { it.group.ifBlank { "默认" } }.map { (g, list) -> g to list }
    }

    var currentGroup by remember { mutableStateOf(0) }
    var currentChannel by remember { mutableStateOf<LiveChannel?>(null) }
    var playError by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    fun playChannel(ch: LiveChannel) {
        currentChannel = ch
        lastChannelKey = ch.group + "|" + ch.name + "|" + ch.url
        playError = ""
        scope.launch {
            engine.play(ch.url, 1f)?.let { playError = it }
        }
    }

    // 进页自动开播：优先接着上次看的频道，没有就播第一个频道
    LaunchedEffect(channels) {
        if (currentChannel != null) return@LaunchedEffect
        val target = channels.firstOrNull { lastChannelKey == it.group + "|" + it.name + "|" + it.url }
            ?: channels.firstOrNull()
        if (target != null) {
            currentGroup = grouped.indexOfFirst { pair -> pair.second.any { it.url == target.url } }
                .takeIf { it >= 0 } ?: 0
            playChannel(target)
        }
    }

    // 播放错误透传到画面上提示；离开直播页暂停，避免声音在别的页继续响
    DisposableEffect(engine) {
        val player = engine.get()
        val listener = object : Player.Listener {
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                playError = "播放失败（错误码 ${error.errorCode}），试试换一个源或频道"
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.pause()
        }
    }

    val channelList = currentGroup.takeIf { it in grouped.indices }
        ?.let { grouped[it].second } ?: grouped.firstOrNull()?.second ?: emptyList()

    // 同名频道视为同一频道的多个源，上一源/下一源在它们之间切换
    val sameNameSources = currentChannel?.let { ch -> channels.filter { it.name == ch.name } } ?: emptyList()
    val sourceIndex = currentChannel?.let { ch -> sameNameSources.indexOfFirst { it.url == ch.url } } ?: -1

    Column(Modifier.fillMaxSize().background(Color.Black)) {
        // ── 画面区：16:9 贴顶 ──
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black)
        ) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        layoutParams = FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        useController = false
                        player = engine.get()
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
            if (playError.isNotBlank()) {
                Surface(
                    color = Color.Black.copy(alpha = 0.6f),
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.align(Alignment.Center)
                ) {
                    Text(
                        playError,
                        color = Color.White,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
            }
        }

        // ── 频道信息 + 操作条 ──
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    currentChannel?.name ?: "直播",
                    color = com.fanhuatv.ui.theme.TextPrimary,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
                Text(
                    currentChannel?.group ?: "",
                    color = com.fanhuatv.ui.theme.TextSecondary,
                    fontSize = 12.sp,
                    maxLines = 1
                )
            }
            TextButton(onClick = { navController.navigate(com.fanhuatv.navigation.Routes.CONFIG) }) {
                Text("配置直播源", fontSize = 12.sp)
            }
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            LiveActionButton("频道-") {
                if (channelList.isNotEmpty()) {
                    val idx = currentChannel?.let { c -> channelList.indexOfFirst { it.url == c.url } } ?: -1
                    playChannel(channelList[(idx - 1 + channelList.size) % channelList.size])
                }
            }
            LiveActionButton("频道+") {
                if (channelList.isNotEmpty()) {
                    val idx = currentChannel?.let { c -> channelList.indexOfFirst { it.url == c.url } } ?: -1
                    playChannel(channelList[(idx + 1) % channelList.size])
                }
            }
            if (sameNameSources.size > 1) {
                LiveActionButton("上一源") {
                    playChannel(sameNameSources[(sourceIndex - 1 + sameNameSources.size) % sameNameSources.size])
                }
                LiveActionButton("下一源") {
                    playChannel(sameNameSources[(sourceIndex + 1) % sameNameSources.size])
                }
            }
        }

        // ── 频道面板：左分组 / 右频道列表 ──
        Row(Modifier.fillMaxSize()) {
            Column(
                Modifier.width(96.dp).fillMaxSize()
                    .background(com.fanhuatv.ui.theme.BgSurface)
                    .verticalScroll(rememberScrollState())
            ) {
                grouped.forEachIndexed { gi, (group, _) ->
                    val selected = gi == currentGroup
                    Box(
                        Modifier.fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                            .clip(com.fanhuatv.ui.theme.buttonShape())
                            .then(if (selected) com.fanhuatv.ui.theme.buttonFill() else Modifier.background(com.fanhuatv.ui.theme.BgSurface))
                            .clickable { currentGroup = gi }
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            group,
                            color = if (selected) com.fanhuatv.ui.theme.materialButtonTextColor() else com.fanhuatv.ui.theme.TextSecondary,
                            fontSize = 14.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            maxLines = 1,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                    }
                }
            }
            LazyColumn(Modifier.weight(1f).fillMaxSize(), contentPadding = PaddingValues(8.dp)) {
                items(channelList) { ch ->
                    val selected = currentChannel?.url == ch.url
                    Box(
                        Modifier.fillMaxWidth()
                            .padding(vertical = 3.dp)
                            .clip(com.fanhuatv.ui.theme.buttonShape())
                            .then(if (selected) com.fanhuatv.ui.theme.buttonFill() else Modifier.background(com.fanhuatv.ui.theme.BgSurface))
                            .clickable { playChannel(ch) }
                            .padding(horizontal = 12.dp, vertical = 12.dp)
                    ) {
                        Text(
                            ch.name,
                            color = if (selected) com.fanhuatv.ui.theme.materialButtonTextColor() else com.fanhuatv.ui.theme.TextPrimary,
                            fontSize = 14.sp,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveActionButton(text: String, onClick: () -> Unit) {
    // 与首页按钮同一套：全局按钮形态 + 渐变底 + 黑字
    Box(
        modifier = Modifier
            .clip(com.fanhuatv.ui.theme.buttonShape())
            .then(com.fanhuatv.ui.theme.materialButtonBackground())
            .clickable(onClick = onClick)
    ) {
        Text(
            text,
            color = com.fanhuatv.ui.theme.materialButtonTextColor(),
            fontSize = 13.sp,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
        )
    }
}
