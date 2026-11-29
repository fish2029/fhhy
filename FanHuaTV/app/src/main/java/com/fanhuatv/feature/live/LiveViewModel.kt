package com.fanhuatv.feature.live

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fanhuatv.core.model.AppConfig
import com.fanhuatv.core.model.LiveChannel
import com.fanhuatv.core.storage.MainRepository
import com.fanhuatv.core.storage.SettingsDataStore
import com.fanhuatv.core.util.Resource
import com.fanhuatv.player.Media3Engine
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class LiveViewModel @Inject constructor(
    private val repository: MainRepository,
    private val settings: SettingsDataStore,
    val engine: Media3Engine
) : ViewModel() {

    val liveUrl = settings.liveUrl

    private val _channels = MutableStateFlow<Resource<List<LiveChannel>>>(Resource.Loading)
    val channels: StateFlow<Resource<List<LiveChannel>>> = _channels.asStateFlow()

    /** 当前频道的节目单地址模板（订阅 lives[].epg，含 {name}/{date} 占位符） */
    private var epgTemplate: String = ""

    /** 当前正在播放的节目，如「正在播放：新闻联播 19:00~19:30」；无节目单为空串 */
    private val _epgNow = MutableStateFlow("")
    val epgNow: StateFlow<String> = _epgNow.asStateFlow()

    fun loadChannels(config: AppConfig? = null) {
        viewModelScope.launch {
            // 优先订阅配置里的 lives 字段（TVBox 约定），没配置再回退手动设置的直播源
            val fromConfig = config?.liveSources?.firstOrNull { it.enabled && it.url.isNotBlank() }
            epgTemplate = fromConfig?.epg.orEmpty()
            val url = fromConfig?.url ?: liveUrl.first()
            if (url.isBlank()) {
                _channels.value = Resource.Error("未配置直播源")
                return@launch
            }
            _channels.value = Resource.Loading
            // format 传 auto：订阅里 txt/m3u 都有，按内容自动识别，别写死
            _channels.value = repository.loadLive(url, fromConfig?.format?.ifBlank { "auto" } ?: "auto")
        }
    }

    /** 换台时刷新节目单：模板替换占位符后拉 XML，取当前时段的节目名和起止时间 */
    fun refreshEpg(channelName: String) {
        _epgNow.value = ""
        val tpl = epgTemplate
        if (tpl.isBlank() || channelName.isBlank()) return
        viewModelScope.launch {
            runCatching {
                val date = java.time.LocalDate.now().toString()
                val epgUrl = tpl
                    .replace("{name}", java.net.URLEncoder.encode(channelName, "UTF-8"))
                    .replace("{ch}", java.net.URLEncoder.encode(channelName, "UTF-8"))
                    .replace("{date}", date)
                val resp = repository.fetchRawText(epgUrl)
                val body = resp?.body()?.string().orEmpty()
                _epgNow.value = parseCurrentProgramme(body)
            }
        }
    }

    /** diyp 节目单 XML：取 start<=现在<stop 的 programme 的 title 和起止时间 */
    private fun parseCurrentProgramme(xml: String): String {
        if (!xml.contains("<programme")) return ""
        val now = System.currentTimeMillis()
        val regex = Regex(
            "<programme[^>]*start=\"(\\d{8}\\d{2}\\d{2}\\d{2})[^\"]*\"[^>]*stop=\"(\\d{8}\\d{2}\\d{2}\\d{2})[^\"]*\"[^>]*>\\s*<title>(.*?)</title>",
            RegexOption.DOT_MATCHES_ALL
        )
        val fmt = java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss")
            .withZone(java.time.ZoneId.systemDefault())
        for (m in regex.findAll(xml)) {
            val (startStr, stopStr, titleRaw) = m.destructured
            val start = runCatching { java.time.LocalDateTime.parse(startStr, fmt).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() }.getOrDefault(0L)
            val stop = runCatching { java.time.LocalDateTime.parse(stopStr, fmt).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() }.getOrDefault(0L)
            if (start <= now && now < stop) {
                val title = titleRaw.trim()
                val sh = startStr.substring(8, 10) + ":" + startStr.substring(10, 12)
                val eh = stopStr.substring(8, 10) + ":" + stopStr.substring(10, 12)
                return "正在播放：$title $sh~$eh"
            }
        }
        return ""
    }

    /** 在直播页内直接起播（不跳播放器页）；err 非 null 表示起播失败，交给界面提示 */
    fun play(channel: LiveChannel, onResult: (String?) -> Unit = {}) {
        viewModelScope.launch {
            val err = engine.play(channel.url)
            if (err == null) {
                // 进程内记住上次看的频道：下次进直播页接着播（对齐繁华影视的 keep 逻辑）
                lastUrl = channel.url
                lastName = channel.name
            }
            onResult(err)
        }
    }

    companion object {
        /** 上次看的频道（仅内存，进程活着就有效） */
        var lastUrl: String = ""
        var lastName: String = ""
    }
}
