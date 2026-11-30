package com.linkinlt.tubelite

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.Image
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType

/**
 * "Cửa" cho mkodi hỏi YouTube (phần Âm nhạc - chỉ nghe tiếng).
 *
 * mkodi gọi ContentResolver.call("content://com.google.android.youtube.tv.mkodi", <lệnh>, null, <tham số>)
 * và nhận về Bundle { "json": <kết quả dạng JSON>, "v": <phiên bản cửa> } hoặc { "error": <lỗi> }.
 * Các lệnh (giống hệt phần NewPipe có sẵn trong mkodi, cùng tên trường):
 *   ping                      -> {"v":1}
 *   search   (query)          -> [ {url,title,uploader,uploaderUrl,thumb,duration,live}, ... ]
 *   suggest  (query)          -> [ "gợi ý", ... ]
 *   channel  (url)            -> {name, avatar, items:[...]}
 *   stream   (url)            -> {url, userAgent, uploader, uploaderUrl, title, related:[...]}
 *
 * Mọi việc lấy dữ liệu YouTube nằm ở YouTube Lite: YouTube đổi gì thì chỉ cần build lại YouTube Lite
 * (build.bat tự lấy bản NewPipeExtractor mới nhất), mkodi không phải cập nhật.
 * Chỉ mkodi (kodi.tungbui.movies) được hỏi.
 */
class MkodiApi : ContentProvider() {

    companion object {
        const val VERSION = 1
        private val ALLOWED = setOf("kodi.tungbui.movies")

        @Volatile
        private var inited = false

        @Synchronized
        private fun ensureInit() {
            if (inited) return
            if (NewPipe.getDownloader() == null) {
                NewPipe.init(DownloaderImpl, Localization("vi", "VN"), ContentCountry("VN"))
            }
            inited = true
        }
    }

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val out = Bundle()
        out.putInt("v", VERSION)
        val caller = try { callingPackage } catch (_: Throwable) { null }
        if (caller != null && caller !in ALLOWED) {
            out.putString("error", "Không được phép")
            return out
        }
        try {
            ensureInit()
            out.putString("json", handle(method, extras ?: Bundle()))
        } catch (e: Throwable) {
            out.putString("error", "${e.javaClass.simpleName}: ${e.message}")
        }
        return out
    }

    private fun handle(method: String, a: Bundle): String {
        val yt = ServiceList.YouTube
        return when (method) {
            "ping" -> JSONObject().put("v", VERSION).toString()
            "search" -> {
                val q = a.getString("query") ?: ""
                val info = SearchInfo.getInfo(yt, yt.searchQHFactory.fromQuery(q, listOf("videos"), ""))
                items(info.relatedItems).toString()
            }
            "suggest" -> {
                val q = a.getString("query") ?: ""
                JSONArray(yt.suggestionExtractor.suggestionList(q)).toString()
            }
            "channel" -> {
                val url = a.getString("url") ?: ""
                val ci = ChannelInfo.getInfo(yt, url)
                val tab = ci.tabs.firstOrNull { it.contentFilters.contains(ChannelTabs.VIDEOS) }
                val o = JSONObject()
                o.put("name", ci.name ?: "")
                o.put("avatar", pickImage(ci.avatars, 240))
                o.put("items", if (tab != null) items(ChannelTabInfo.getInfo(yt, tab).relatedItems) else JSONArray())
                o.toString()
            }
            "stream" -> {
                val url = a.getString("url") ?: ""
                val info = StreamInfo.getInfo(yt, url)
                var best: AudioStream? = null
                for (s in info.audioStreams) {
                    if (!s.isUrl || s.deliveryMethod != DeliveryMethod.PROGRESSIVE_HTTP) continue
                    // Bỏ các bản lồng tiếng tự động, giữ tiếng gốc
                    val tt = s.audioTrackType
                    if (tt != null && tt != AudioTrackType.ORIGINAL) continue
                    if (best == null || better(s, best)) best = s
                }
                var streamUrl = best?.content
                if (streamUrl.isNullOrEmpty()) streamUrl = info.hlsUrl
                if (streamUrl.isNullOrEmpty()) throw IllegalStateException("Không có luồng tiếng phát được")
                val o = JSONObject()
                o.put("url", streamUrl)
                o.put("userAgent", userAgentFor(streamUrl))
                o.put("uploader", info.uploaderName ?: "")
                o.put("uploaderUrl", info.uploaderUrl ?: "")
                o.put("title", info.name ?: "")
                o.put("related", try { items(info.relatedItems) } catch (_: Throwable) { JSONArray() })
                o.toString()
            }
            else -> throw UnsupportedOperationException(method)
        }
    }

    /** Ưu tiên m4a (máy cũ phát ổn), rồi bitrate cao hơn. */
    private fun better(a: AudioStream, b: AudioStream): Boolean {
        val am = a.format == MediaFormat.M4A
        val bm = b.format == MediaFormat.M4A
        if (am != bm) return am
        return a.averageBitrate > b.averageBitrate
    }

    /** User-Agent phải khớp kiểu máy đã xin link, sai là YouTube chặn (403). */
    private fun userAgentFor(url: String): String {
        try {
            if (YoutubeParsingHelper.isVisionOsStreamingUrl(url)) return YoutubeParsingHelper.getVisionOsUserAgent(null)
        } catch (_: Throwable) {
        }
        return DownloaderImpl.USER_AGENT
    }

    private fun items(list: List<InfoItem>?): JSONArray {
        val out = JSONArray()
        if (list == null) return out
        for (it in list) {
            if (it !is StreamInfoItem) continue
            val t = it.streamType
            val o = JSONObject()
            o.put("url", it.url ?: "")
            o.put("title", it.name ?: "")
            o.put("uploader", it.uploaderName ?: "")
            o.put("uploaderUrl", it.uploaderUrl ?: "")
            o.put("thumb", pickImage(it.thumbnails, 360))
            o.put("duration", it.duration)
            o.put("live", t == StreamType.LIVE_STREAM || t == StreamType.AUDIO_LIVE_STREAM)
            out.put(o)
        }
        return out
    }

    /** Chọn ảnh có chiều cao gần [target] nhất. */
    private fun pickImage(imgs: List<Image>?, target: Int): String {
        if (imgs.isNullOrEmpty()) return ""
        return imgs.minByOrNull { i -> if (i.height <= 0) 10000 else kotlin.math.abs(i.height - target) }?.url ?: ""
    }

    override fun query(uri: Uri, p: Array<out String>?, s: String?, sa: Array<out String>?, so: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, sa: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, s: String?, sa: Array<out String>?): Int = 0
}
