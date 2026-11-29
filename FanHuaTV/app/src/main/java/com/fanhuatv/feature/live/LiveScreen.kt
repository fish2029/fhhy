package com.fanhuatv.feature.live

import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.ui.PlayerView
import androidx.navigation.NavController
import coil.compose.AsyncImage
import com.fanhuatv.core.model.AppConfig
import com.fanhuatv.core.model.LiveChannel
import com.fanhuatv.core.util.Resource
import com.fanhuatv.ui.theme.Accent
import com.fanhuatv.ui.theme.BgPrimary
import com.fanhuatv.ui.theme.BgSurface
import com.fanhuatv.ui.theme.TextPrimary
import com.fanhuatv.ui.theme.TextSecondary
import kotlinx.coroutines.delay

/**
 * 直播页：对齐繁华影视手机版直播页——
 * 画面贴顶，下方第一排台标+台名，第二排功能按钮（频道- / 频道+ / 上一源 / 下一源），
 * 底部左侧频道分组、右侧频道列表；进页自动接着播上次的频道。
 */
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

    if (liveUrl.isBlank() && config?.liveSources?.isEmpty() != false) {
        // 尚未配置直播源：保留原版提示页
        Box(Modifier.fillMaxSize(), Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("尚未配置直播源", color = TextSecondary)
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { navController.navigate(com.fanhuatv.navigation.Routes.CONFIG) },
                    shape = RoundedCornerShape(50),
                    modifier = Modifier.background(
                        Brush.horizontalGradient(listOf(Color(0xFF7B5FE0), Color(0xFFB06DE6))),
                        RoundedCornerShape(50)
                    )
                ) {
                    Text("去配置", color = Color.Black)
                }
            }
        }
        return
    }

    when (val state = channelsState) {
        is Resource.Loading -> Box(Modifier.fillMaxSize(), Alignment.Center) {
            CircularProgressIndicator()
        }
        is Resource.Error -> Box(Modifier.fillMaxSize(), Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(state.message, color = TextPrimary)
                Button(
                    onClick = { vm.loadChannels() },
                    shape = RoundedCornerShape(50),
                    modifier = Modifier.background(
                        Brush.horizontalGradient(listOf(Color(0xFF7B5FE0), Color(0xFFB06DE6))),
                        RoundedCornerShape(50)
                    )
                ) { Text("重试", color = Color.Black) }
            }
        }
        is Resource.Success -> LivePlayLayout(state.data, vm, navController)
    }
}

@Composable
private fun LivePlayLayout(
    channels: List<LiveChannel>,
    vm: LiveViewModel,
    navController: NavController
) {
    // 分组按源里的原顺序排列，不重排
    val groups = remember(channels) {
        channels.groupBy { it.group }.entries.map { it.key to it.value }
    }
    // 上次看的频道还在列表里就接着看，否则从第一个分组的第一个台开始
    val lastChannel = remember(channels) { channels.firstOrNull { it.url == LiveViewModel.lastUrl } }
    var groupIndex by remember(channels) {
        mutableStateOf(groups.indexOfFirst { it.first == lastChannel?.group }.coerceAtLeast(0))
    }
    var currentUrl by remember(channels) {
        mutableStateOf(lastChannel?.url ?: groups.firstOrNull()?.second?.firstOrNull()?.url.orEmpty())
    }
    var playError by remember { mutableStateOf<String?>(null) }
    // 当前节目（EPG）：换台时 ViewModel 拉节目单，这里收状态显示
    val epgNow by vm.epgNow.collectAsStateWithLifecycle()

    val groupChannels = groups.getOrNull(groupIndex)?.second ?: emptyList()
    val current = channels.firstOrNull { it.url == currentUrl }
    // 同名频道视为多源（不同分组里的同名台）
    val sources = remember(channels, currentUrl) {
        channels.filter { it.name == current?.name }
    }

    fun play(ch: LiveChannel) {
        currentUrl = ch.url
        playError = null
        vm.refreshEpg(ch.name)
        vm.play(ch) { err -> if (err != null) playError = err }
    }

    fun stepChannel(delta: Int) {
        if (groupChannels.isEmpty()) return
        val i = groupChannels.indexOfFirst { it.url == currentUrl }
        val next = if (i == -1) 0 else (i + delta + groupChannels.size) % groupChannels.size
        play(groupChannels[next])
    }

    fun stepSource(delta: Int) {
        if (sources.size <= 1) return
        val i = sources.indexOfFirst { it.url == currentUrl }
        val next = if (i == -1) 0 else (i + delta + sources.size) % sources.size
        play(sources[next])
    }

    // 进页自动开播；从播放页切过来时，播放页退出会释放播放器、把刚起的直播砍掉，
    // 所以 ON_RESUME 时核查一遍，没在播就补播一次（只补一次，不循环换源）
    var resumedOnce by remember { mutableStateOf(false) }
    val currentForObserver by rememberUpdatedState(current)
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_RESUME) {
            if (!resumedOnce) {
                resumedOnce = true
            } else {
                val p = vm.engine.player
                val ch = currentForObserver
                if (ch != null && (p == null || !p.isPlaying)) vm.play(ch)
            }
        }
    }
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 首次进页开播
    LaunchedEffect(channels) { current?.let { vm.play(it) } }
    // 播放页释放竞态兜底：起播 2.5 秒后核查一次，被砍了就补播一次
    LaunchedEffect(channels) {
        delay(2500)
        val p = vm.engine.player
        val ch = currentUrl.let { url -> channels.firstOrNull { it.url == url } }
        if (ch != null && (p == null || !p.isPlaying)) vm.play(ch)
    }

    Column(Modifier.fillMaxSize()) {
        // ── 画面区：贴顶固定高度，黑底 ──
        Box(
            Modifier
                .fillMaxWidth()
                .height(220.dp)
                .background(Color.Black)
        ) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        layoutParams = FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        // 直播页不放控制条，换台靠下面的按钮排
                        useController = false
                        player = vm.engine.get()
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
            playError?.let { msg ->
                Text(
                    msg,
                    color = Color.White,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 24.dp)
                )
            }
        }

        // ── 信息面板：第一排台标+台名，第二排功能按钮 ──
        Surface(color = BgSurface) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ChannelLogo(current?.logo.orEmpty(), current?.name.orEmpty(), 60.dp, 45.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            current?.name ?: "未选择频道",
                            color = TextPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        // EPG 当前节目：有节目单才显示，超宽跑马灯滚动
                        if (epgNow.isNotBlank()) {
                            Text(
                                epgNow,
                                color = TextSecondary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .basicMarquee()
                            )
                        }
                    }
                    TextButton(onClick = { navController.navigate(com.fanhuatv.navigation.Routes.CONFIG) }) {
                        Text("配置直播源", fontSize = 12.sp)
                    }
                }
                Row(Modifier.fillMaxWidth()) {
                    LiveButton("频道-", Modifier.weight(1f)) { stepChannel(-1) }
                    Spacer(Modifier.width(4.dp))
                    LiveButton("频道+", Modifier.weight(1f)) { stepChannel(1) }
                    Spacer(Modifier.width(4.dp))
                    LiveButton("上一源", Modifier.weight(1f)) { stepSource(-1) }
                    Spacer(Modifier.width(4.dp))
                    LiveButton("下一源", Modifier.weight(1f)) { stepSource(1) }
                }
            }
        }

        // ── 底部：左频道分组、右频道列表 ──
        Row(
            Modifier
                .fillMaxSize()
                .background(BgPrimary)
        ) {
            LazyColumn(Modifier.weight(1f).fillMaxHeight().padding(4.dp)) {
                items(groups.size) { i ->
                    val selected = i == groupIndex
                    Text(
                        groups[i].first,
                        color = if (selected) Accent else TextSecondary,
                        fontSize = 14.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { groupIndex = i }
                            .padding(horizontal = 8.dp, vertical = 10.dp)
                    )
                }
            }
            LazyColumn(Modifier.weight(3f).fillMaxHeight().padding(4.dp)) {
                items(groupChannels) { ch ->
                    val selected = ch.url == currentUrl
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { play(ch) }
                            .padding(horizontal = 6.dp, vertical = 6.dp)
                    ) {
                        ChannelLogo(ch.logo, ch.name, 48.dp, 36.dp)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            ch.name,
                            color = if (selected) Accent else TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

/** 台标：源里带 logo 地址就加载图片，没有就显示台名首字的占位块 */
@Composable
private fun ChannelLogo(logo: String, name: String, width: androidx.compose.ui.unit.Dp, height: androidx.compose.ui.unit.Dp) {
    if (logo.isNotBlank()) {
        AsyncImage(
            model = logo,
            contentDescription = name,
            modifier = Modifier.size(width, height)
        )
    } else {
        Box(
            Modifier
                .size(width, height)
                .background(BgSurface, RoundedCornerShape(4.dp))
                .border(1.dp, Accent.copy(alpha = 0.35f), RoundedCornerShape(4.dp)),
            Alignment.Center
        ) {
            Text(
                name.take(1).ifBlank { "TV" },
                color = Accent,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

/** 功能按钮：胶囊形+固定紫色渐变（不跟主题走），文字黑色 */
@Composable
private fun LiveButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.Transparent,
            contentColor = Color.Black
        ),
        modifier = modifier.background(
            Brush.horizontalGradient(listOf(Color(0xFF7B5FE0), Color(0xFFB06DE6))),
            RoundedCornerShape(50)
        ),
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
    ) {
        Text(text, color = Color.Black, fontSize = 12.sp, maxLines = 1)
    }
}
