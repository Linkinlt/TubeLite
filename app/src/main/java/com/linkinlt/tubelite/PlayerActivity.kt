package com.linkinlt.tubelite

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.LayoutInflater
import android.view.SurfaceView
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.google.android.exoplayer2.DefaultLoadControl
import com.google.android.exoplayer2.DefaultRenderersFactory
import com.google.android.exoplayer2.ExoPlayer
import com.google.android.exoplayer2.PlaybackException
import com.google.android.exoplayer2.Player
import com.google.android.exoplayer2.trackselection.DefaultTrackSelector
import com.google.android.exoplayer2.video.VideoSize
import org.schabi.newpipe.extractor.stream.StreamInfo

class PlayerActivity : Activity(), PlaybackService.Controller {

    private lateinit var player: ExoPlayer
    private lateinit var selector: DefaultTrackSelector
    private lateinit var bTimer: TextView
    private lateinit var bBg: TextView
    private var inBackground = false
    // Hẹn giờ tắt: thời điểm dừng (ms) hoặc dừng khi hết video đang phát
    private var sleepAt = 0L
    private var sleepEndOfVideo = false
    private val sleepRunnable = Runnable { sleepNow() }
    private lateinit var aspect: AspectFrame
    private lateinit var loadingView: ProgressBar
    private lateinit var msg: TextView
    private lateinit var overlay: View
    private lateinit var vTitle: TextView
    private lateinit var vSub: TextView
    private lateinit var tPos: TextView
    private lateinit var tDur: TextView
    private lateinit var seek: SeekBar
    private lateinit var ctrls: LinearLayout
    private lateinit var bPlay: TextView
    private lateinit var bQuality: TextView
    private lateinit var bSpeed: TextView
    private lateinit var relTitle: TextView
    private lateinit var chanTitle: TextView
    private lateinit var tabs: LinearLayout
    private lateinit var relHeader: TextView
    private lateinit var relScroll: HorizontalScrollView
    private lateinit var relBox: LinearLayout
    private lateinit var chanScroll: HorizontalScrollView
    private lateinit var chanBox: LinearLayout

    private var info: StreamInfo? = null
    private var kids: Kids.Video? = null
    private var related: List<VItem> = emptyList()
    // Thẻ "Kênh": video của kênh đang xem
    private var chanUrl = ""
    private var chanName = ""
    private var chanItems: List<VItem>? = null     // null = chưa tải
    private var chanLoading = false
    private lateinit var gestures: GestureDetector
    private val back = ArrayList<String>()   // video đã xem trước đó (nút Trước)
    private var curUrl = ""
    private var token = 0
    private var curHeight = 0
    private var triedMuxed = false
    private var refetches = 0   // số lần tự lấy lại link khi YouTube từ chối link cũ
    private var speed = 1f
    private var userSeeking = false

    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    private val maxQuality get() = prefs.getInt("quality", Device.defaultQuality).coerceAtMost(Device.maxHeight)

    private val hideRunnable = Runnable { hideOverlay() }
    private val tick = object : Runnable {
        override fun run() {
            updateTime()
            Bg.main.postDelayed(this, 1000)
        }
    }
    private var saveCounter = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)
        aspect = findViewById(R.id.aspect)
        loadingView = findViewById(R.id.loading)
        msg = findViewById(R.id.msg)
        overlay = findViewById(R.id.overlay)
        vTitle = findViewById(R.id.vTitle)
        vSub = findViewById(R.id.vSub)
        tPos = findViewById(R.id.tPos)
        tDur = findViewById(R.id.tDur)
        seek = findViewById(R.id.seek)
        ctrls = findViewById(R.id.ctrls)
        bPlay = findViewById(R.id.bPlay)
        bQuality = findViewById(R.id.bQuality)
        bSpeed = findViewById(R.id.bSpeed)
        bTimer = findViewById(R.id.bTimer)
        bBg = findViewById(R.id.bBg)
        relTitle = findViewById(R.id.relTitle)
        chanTitle = findViewById(R.id.chanTitle)
        tabs = findViewById(R.id.tabs)
        relHeader = findViewById(R.id.relHeader)
        relScroll = findViewById(R.id.relScroll)
        relBox = findViewById(R.id.related)
        chanScroll = findViewById(R.id.chanScroll)
        chanBox = findViewById(R.id.chanBox)

        // Bộ đệm nhỏ cho máy RAM 1GB
        val load = DefaultLoadControl.Builder()
            .setBufferDurationsMs(10_000, 25_000, 1_500, 3_000)
            .setTargetBufferBytes(Device.bufferBytes)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
        selector = DefaultTrackSelector(this).apply {
            setParameters(buildUponParameters().setMaxVideoSize(Device.maxWidth(Device.maxHeight), Device.maxHeight))
        }
        player = ExoPlayer.Builder(this, DefaultRenderersFactory(this).setEnableDecoderFallback(true))
            .setTrackSelector(selector)
            .setLoadControl(load)
            .build()
        player.setVideoSurfaceView(findViewById<SurfaceView>(R.id.surface))
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                loadingView.visibility = if (state == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
                if (state == Player.STATE_READY) {
                    // Đường IPv4 chạy được trên máy này -> lần sau dùng luôn, khỏi chờ lỗi rồi mới thử lại
                    if (kids?.v4 == true && !prefs.getBoolean("v4", false)) prefs.edit().putBoolean("v4", true).apply()
                    val d = player.duration
                    if (d > 0) { seek.max = (d / 1000).toInt(); tDur.text = fmtTime(d / 1000) }
                }
                if (state == Player.STATE_ENDED) {
                    History.setPosition(curUrl, 0)
                    if (sleepEndOfVideo) sleepNow() else playNext(auto = true)
                }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) { updatePlayButton(); refreshBg() }
            override fun onVideoSizeChanged(size: VideoSize) {
                if (size.height > 0) aspect.ratio = size.width * size.pixelWidthHeightRatio / size.height
            }
            override fun onPlayerError(error: PlaybackException) = onError(error)
        })

        seek.keyProgressIncrement = 10
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                if (fromUser) { player.seekTo(p * 1000L); tPos.text = fmtTime(p.toLong()).ifEmpty { "0:00" }; showOverlay(null) }
            }
            override fun onStartTrackingTouch(sb: SeekBar) { userSeeking = true }
            override fun onStopTrackingTouch(sb: SeekBar) { userSeeking = false }
        })

        findViewById<View>(R.id.bPrev).setOnClickListener { playPrev() }
        findViewById<View>(R.id.bRew).setOnClickListener { seekBy(-10_000) }
        bPlay.setOnClickListener { togglePlay() }
        findViewById<View>(R.id.bFwd).setOnClickListener { seekBy(10_000) }
        findViewById<View>(R.id.bNext).setOnClickListener { playNext(auto = false) }
        bQuality.setOnClickListener { chooseQuality() }
        bSpeed.setOnClickListener { chooseSpeed() }
        bTimer.setOnClickListener { chooseSleep() }
        // Nghe nền luôn bật: không cần nút nữa
        bBg.visibility = View.GONE
        PlaybackService.Ctl.controller = this
        askNotifyPermission()
        relTitle.setOnClickListener { if (panelOpen()) { closeRelated(); scheduleHide() } else showPanel(focusRow = false) }
        relHeader.setOnClickListener { closeRelated(); scheduleHide() }

        // ---- Cảm ứng ----
        //  chạm 1 lần: hiện / ẩn thanh điều khiển
        //  chạm 2 lần nửa trái / nửa phải: lùi / tới 10 giây
        //  vuốt lên: mở danh sách video ; vuốt xuống: đóng danh sách / ẩn thanh điều khiển
        gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (overlay.visibility == View.VISIBLE) hideOverlay() else showOverlay(null, touch = true)
                return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                val w = findViewById<View>(R.id.root).width
                seekBy(if (e.x < w / 2f) -10_000 else 10_000)
                Toast.makeText(this@PlayerActivity, if (e.x < w / 2f) "« 10 giây" else "10 giây »", Toast.LENGTH_SHORT).show()
                if (overlay.visibility == View.VISIBLE) scheduleHide()
                return true
            }
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                val dy = e2.y - (e1?.y ?: e2.y)
                val dx = e2.x - (e1?.x ?: e2.x)
                if (kotlin.math.abs(dy) < dp(40) || kotlin.math.abs(dy) < kotlin.math.abs(dx)) return false
                if (dy < 0) {
                    showOverlay(null, touch = true)
                    if (!panelOpen()) showPanel(focusRow = false)
                } else {
                    if (panelOpen()) { closeRelated(); scheduleHide() } else hideOverlay()
                }
                return true
            }
        })
        findViewById<View>(R.id.root).setOnTouchListener { _, ev -> gestures.onTouchEvent(ev) }

        val url = intent.getStringExtra(EXTRA_URL)
        if (url == null) { finish(); return }
        play(url, remember = false)
        Bg.main.post(tick)
    }

    // ---------------- Phát video ----------------
    private fun play(url: String, remember: Boolean) {
        if (remember && curUrl.isNotEmpty()) { savePosition(); back.add(curUrl) }
        curUrl = url
        triedMuxed = false
        refetches = 0
        val my = ++token
        player.stop()
        msg.visibility = View.GONE
        loadingView.visibility = View.VISIBLE
        if (panelOpen()) closeRelated()
        relBox.removeAllViews(); chanBox.removeAllViews(); related = emptyList()
        chanUrl = ""; chanName = ""; chanItems = null; chanLoading = false
        vTitle.text = ""; vSub.text = ""
        tPos.text = "0:00"; tDur.text = "0:00"; seek.progress = 0
        info = null; kids = null
        if (prefs.getBoolean("v4", false)) {
            // Máy này cần đường IPv4 (đã thử thành công trước đây)
            playKids(url, my, IllegalStateException("Video không xem được"), v4 = true)
            return
        }
        Bg.run({ Yt.stream(url) }) { res ->
            if (my != token || isFinishing) return@run
            res.onSuccess { i ->
                info = i
                vTitle.text = i.name
                vSub.text = i.uploaderName
                refreshBg()
                val item = Yt.toItem(i)
                val resume = History.position(i.url)
                History.add(item)
                related = Yt.related(i)
                chanUrl = i.uploaderUrl ?: ""
                chanName = i.uploaderName ?: ""
                buildRelated()
                start(i, if (resume > 30_000 && (i.duration <= 0 || resume < i.duration * 1000 - 30_000)) resume else 0L, false)
                showOverlay(bPlay)
            }.onFailure { t ->
                if (t is org.schabi.newpipe.extractor.exceptions.ReCaptchaException) {
                    loadingView.visibility = View.GONE
                    showMsg(Errors.message(t))
                } else playKids(url, my, t)
            }
        }
    }

    /** Video "dành cho trẻ em": thử lấy luồng theo kiểu trình phát nhúng. */
    private fun playKids(url: String, my: Int, first: Throwable, v4: Boolean = false) {
        Bg.run({
            val v = Kids.fetch(url, 0, v4)
            val rel = try {
                Yt.search(Yt.searchHandler(v.author.ifEmpty { v.title })).items.filter { Yt.videoId(it.url) != v.id }.take(20)
            } catch (_: Exception) { emptyList() }
            v to rel
        }) { res ->
            if (my != token || isFinishing) return@run
            res.onSuccess { (v, rel) ->
                kids = v
                vTitle.text = v.title
                vSub.text = v.author
                val item = v.item()
                val resume = History.position(item.url)
                History.add(item)
                related = rel
                buildRelated()
                startKids(v, if (resume > 30_000 && (v.duration <= 0 || resume < v.duration * 1000 - 30_000)) resume else 0L, false)
                showOverlay(bPlay)
            }.onFailure { second ->
                loadingView.visibility = View.GONE
                // Kèm chi tiết lỗi (chữ nhỏ) để dễ tìm nguyên nhân
                showMsg(Errors.message(first) + "\n\n" + detail("1", first) + "\n" + detail("2", second))
            }
        }
    }

    private fun detail(tag: String, t: Throwable): String {
        var e: Throwable? = t
        val parts = ArrayList<String>()
        while (e != null && parts.size < 3) {
            parts.add(e.javaClass.simpleName + ": " + (e.message ?: "").take(120))
            e = e.cause
        }
        return "[$tag] " + parts.joinToString(" <- ")
    }

    private fun startKids(v: Kids.Video, posMs: Long, muxedOnly: Boolean) {
        try {
            val b = Kids.build(v, maxQuality, muxedOnly)
            curHeight = b.height
            bQuality.text = if (b.height > 0) "${b.height}p" else "Chất lượng"
            player.setMediaSource(b.source, posMs)
            player.setPlaybackSpeed(speed)
            player.prepare()
            player.playWhenReady = true
        } catch (t: Throwable) {
            loadingView.visibility = View.GONE
            showMsg(Errors.message(t))
        }
    }

    private fun start(i: StreamInfo, posMs: Long, muxedOnly: Boolean) {
        try {
            val b = Media.build(i, maxQuality, muxedOnly)
            curHeight = b.height
            bQuality.text = if (b.height > 0) "${b.height}p" else "Chất lượng"
            player.setMediaSource(b.source, posMs)
            player.setPlaybackSpeed(speed)
            player.prepare()
            player.playWhenReady = true
        } catch (t: Throwable) {
            loadingView.visibility = View.GONE
            showMsg(Errors.message(t))
        }
    }

    private fun onError(e: PlaybackException) {
        // Link video bị YouTube từ chối (hết hạn khi tạm dừng lâu / nghe nền lâu, đổi mạng...) hoặc rớt mạng:
        // tự lấy link mới và phát tiếp đúng chỗ đang xem, thử tối đa 3 lần
        val net = e.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
            e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            e.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
            e.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED
        if (net && refetches < 4 && curUrl.isNotEmpty()) {
            refetches++
            reload(player.currentPosition.coerceAtLeast(0))
            return
        }
        kids?.let { v ->
            if (!triedMuxed && v.muxed.isNotEmpty()) {
                triedMuxed = true
                startKids(v, player.currentPosition.coerceAtLeast(0), true)
                return
            }
            loadingView.visibility = View.GONE
            showMsg("Không phát được video này (${e.errorCodeName}${httpCode(e)})")
            return
        }
        val i = info ?: return
        if (!triedMuxed) {
            // Thử lại bằng luồng gộp sẵn (nhẹ hơn, ít lỗi hơn)
            triedMuxed = true
            start(i, player.currentPosition.coerceAtLeast(0), true)
            return
        }
        loadingView.visibility = View.GONE
        showMsg("Không phát được video này (${e.errorCodeName}${httpCode(e)})")
    }

    /** Mã lỗi máy chủ (403, 404...) để dễ tìm nguyên nhân. */
    private fun httpCode(e: PlaybackException): String {
        var c: Throwable? = e
        while (c != null) {
            if (c is com.google.android.exoplayer2.upstream.HttpDataSource.InvalidResponseCodeException) return " " + c.responseCode
            c = c.cause
        }
        return ""
    }

    /** Lấy lại link mới cho video đang xem rồi phát tiếp từ posMs. */
    private fun reload(posMs: Long) {
        val url = curUrl
        val my = ++token
        val n = refetches
        val wasKids = kids != null
        loadingView.visibility = View.VISIBLE
        msg.visibility = View.GONE
        Bg.run({
            // Lần 1: lấy lại như cũ. Lần 2: đường dự phòng, đổi client. Lần 3-4: đi hẳn IPv4 (link YouTube
            // gắn với địa chỉ mạng; TV lấy link qua IPv6 mà tải qua IPv4 thì bị từ chối)
            val v4Now = kids?.v4 == true
            when {
                v4Now -> Kids.fetch(url, n, v4 = true)
                !wasKids && n == 1 -> try { Yt.stream(url) } catch (t: Throwable) { Kids.fetch(url, 0) }
                n == 2 -> Kids.fetch(url, if (wasKids) 1 else 0)
                else -> Kids.fetch(url, n - 3, v4 = true)
            }
        }) { res ->
            if (my != token || isFinishing) return@run
            res.onSuccess { r ->
                triedMuxed = false
                when (r) {
                    is StreamInfo -> { info = r; kids = null; start(r, posMs, false) }
                    is Kids.Video -> { kids = r; info = null; startKids(r, posMs, false) }
                }
            }.onFailure { t ->
                loadingView.visibility = View.GONE
                showMsg(Errors.message(t))
            }
        }
    }

    private fun showMsg(text: String) {
        msg.text = text
        msg.visibility = View.VISIBLE
        showOverlay(bPlay)
    }

    private fun playNext(auto: Boolean) {
        val next = related.firstOrNull { it.url != curUrl }
        if (next == null) { if (!auto) Toast.makeText(this, "Không có video tiếp theo", Toast.LENGTH_SHORT).show(); return }
        if (auto) Toast.makeText(this, "Phát tiếp: ${next.title}", Toast.LENGTH_SHORT).show()
        play(next.url, remember = true)
    }

    private fun playPrev() {
        if (back.isEmpty()) { Toast.makeText(this, "Không có video trước", Toast.LENGTH_SHORT).show(); return }
        savePosition()
        val url = back.removeAt(back.size - 1)
        play(url, remember = false)
    }

    override fun togglePlay() {
        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
        player.playWhenReady = !player.playWhenReady
        if (!player.playWhenReady) savePosition()
        updatePlayButton()
    }

    private fun seekBy(ms: Long) {
        val d = player.duration
        var p = player.currentPosition + ms
        if (p < 0) p = 0
        if (d > 0 && p > d - 1000) p = d - 1000
        player.seekTo(p)
        updateTime()
    }

    private fun updatePlayButton() {
        val playing = player.playWhenReady
        bPlay.setCompoundDrawablesWithIntrinsicBounds(0, if (playing) R.drawable.ic_pause else R.drawable.ic_play, 0, 0)
        bPlay.text = if (playing) "Tạm dừng" else "Phát"
        if (!playing) Bg.main.removeCallbacks(hideRunnable) else scheduleHide()
    }

    private fun updateTime() {
        if (isFinishing) return
        if (sleepAt > 0 && overlay.visibility == View.VISIBLE) updateTimerButton()
        val pos = player.currentPosition
        if (overlay.visibility == View.VISIBLE && !userSeeking && !seek.isFocused) {
            seek.progress = (pos / 1000).toInt()
            seek.secondaryProgress = (player.bufferedPosition / 1000).toInt()
        }
        if (overlay.visibility == View.VISIBLE) tPos.text = fmtTime(pos / 1000).ifEmpty { "0:00" }
        if (player.isPlaying && ++saveCounter >= 15) { saveCounter = 0; savePosition() }
    }

    private fun savePosition() {
        if (curUrl.isEmpty() || player.duration <= 0) return
        val url = info?.url ?: kids?.item()?.url ?: curUrl
        val pos = player.currentPosition
        Bg.exec { History.setPosition(url, pos) }
    }

    // ---------------- Chất lượng / tốc độ ----------------
    private fun chooseQuality() {
        kids?.let { v ->
            val hs = v.heights().ifEmpty { listOf(360) }
            val labels = hs.map { if (it == curHeight) "✓  ${it}p" else "    ${it}p" }.toTypedArray()
            AlertDialog.Builder(this).setTitle("Chất lượng (máy này tối đa ${Device.maxHeight}p)")
                .setItems(labels) { _, w ->
                    prefs.edit().putInt("quality", hs[w]).apply()
                    triedMuxed = false
                    startKids(v, player.currentPosition, false)
                }.show()
            showOverlay(bQuality)
            return
        }
        val i = info ?: return
        val hs = Media.heights(i).ifEmpty { listOf(360) }
        val labels = hs.map { if (it == curHeight) "✓  ${it}p" else "    ${it}p" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Chất lượng (máy này tối đa ${Device.maxHeight}p)")
            .setItems(labels) { _, w ->
                prefs.edit().putInt("quality", hs[w]).apply()
                triedMuxed = false
                start(i, player.currentPosition, false)
            }.show()
        showOverlay(bQuality)
    }

    private fun chooseSpeed() {
        val sp = floatArrayOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
        val labels = sp.map { (if (it == speed) "✓  " else "    ") + fmtSpeed(it) }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Tốc độ phát")
            .setItems(labels) { _, w ->
                speed = sp[w]
                player.setPlaybackSpeed(speed)
                bSpeed.text = "Tốc độ ${fmtSpeed(speed)}"
            }.show()
        showOverlay(bSpeed)
    }

    private fun fmtSpeed(f: Float) = (if (f == f.toInt().toFloat()) f.toInt().toString() else f.toString()) + "x"

    // ---------------- Video liên quan / Video của kênh (2 hàng) ----------------
    private fun buildRelated() {
        tabs.visibility = if (related.isEmpty() && chanUrl.isEmpty()) View.GONE else View.VISIBLE
        relTitle.text = "Video liên quan  ▼"
        fillRow(relBox, related)
    }

    /** Thẻ video nhỏ gọn: 2 hàng vừa màn hình điện thoại nằm ngang, kéo bằng tay dễ. */
    private fun fillRow(box: LinearLayout, list: List<VItem>) {
        box.removeAllViews()
        val inf = LayoutInflater.from(this)
        val w = dp(160)
        for (r in list) {
            val v = inf.inflate(R.layout.item_video, box, false)
            v.layoutParams = LinearLayout.LayoutParams(w, LinearLayout.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(8) }
            v.findViewById<View>(R.id.thumbBox).layoutParams.height = dp(90)   // đúng tỉ lệ 16:9, không cắt ảnh
            v.setBackgroundResource(R.drawable.card_focus)
            v.isFocusable = true
            v.findViewById<TextView>(R.id.title).apply { setLines(1); text = r.title }
            v.findViewById<TextView>(R.id.sub).visibility = View.GONE
            val d = fmtTime(r.duration)
            v.findViewById<TextView>(R.id.duration).apply { text = d; visibility = if (d.isEmpty()) View.GONE else View.VISIBLE }
            v.findViewById<View>(R.id.watched).visibility = View.GONE
            v.tag = r.url
            v.setOnClickListener { play(r.url, remember = true) }
            box.addView(v)
        }
    }

    private fun loadThumbs(box: LinearLayout, list: List<VItem>) {
        for (k in 0 until box.childCount) {
            val r = list.getOrNull(k) ?: continue
            ImageLoader.load(box.getChildAt(k).findViewById<ImageView>(R.id.thumb), r.thumb)
        }
    }

    private fun clearThumbs(box: LinearLayout) {
        for (k in 0 until box.childCount) box.getChildAt(k).findViewById<ImageView>(R.id.thumb).setImageDrawable(null)
    }

    private fun panelOpen() = relScroll.visibility == View.VISIBLE || chanScroll.visibility == View.VISIBLE

    /** Gọn thanh điều khiển khi mở danh sách (ẩn nút, chỉ còn tên + thanh tua) để đủ chỗ cho 2 hàng. */
    private fun setCompact(on: Boolean) {
        ctrls.visibility = if (on) View.GONE else View.VISIBLE
        vSub.visibility = if (on) View.GONE else View.VISIBLE
        tabs.visibility = if (on || (related.isEmpty() && chanUrl.isEmpty())) View.GONE else View.VISIBLE
        overlay.setPadding(overlay.paddingLeft, dp(if (on) 12 else 60), overlay.paddingRight, dp(if (on) 6 else 16))
    }

    /** Mở 2 hàng: Video liên quan + Video của kênh. */
    private fun showPanel(focusRow: Boolean) {
        if (related.isEmpty() && chanUrl.isEmpty()) return
        setCompact(true)
        if (related.isNotEmpty()) {
            relHeader.text = "Video liên quan  ▲"
            relHeader.visibility = View.VISIBLE
            relScroll.visibility = View.VISIBLE
            relScroll.scrollTo(0, 0)
            loadThumbs(relBox, related)     // chỉ tải ảnh khi mở ra, đỡ RAM
        }
        if (chanUrl.isNotEmpty()) {
            chanTitle.visibility = View.VISIBLE
            chanScroll.visibility = View.VISIBLE
            chanScroll.scrollTo(0, 0)
            val items = chanItems
            if (items == null) loadChannel() else {
                chanTitle.text = "Kênh: $chanName"
                if (chanBox.childCount == 0) fillRow(chanBox, items)
                loadThumbs(chanBox, items)
            }
        }
        if (focusRow) firstRowBox()?.getChildAt(0)?.requestFocus()
        scheduleHide()
    }

    private fun firstRowBox(): LinearLayout? = when {
        relScroll.visibility == View.VISIBLE && relBox.childCount > 0 -> relBox
        chanScroll.visibility == View.VISIBLE && chanBox.childCount > 0 -> chanBox
        else -> null
    }

    private fun loadChannel() {
        if (chanLoading) return
        chanLoading = true
        val my = token
        val url = chanUrl
        chanTitle.text = "Kênh: $chanName  (đang tải…)"
        Bg.run({ Yt.channelVideos(url) }) { res ->
            chanLoading = false
            if (my != token || isFinishing) return@run
            val items = res.getOrNull()?.filter { it.url != curUrl } ?: emptyList()
            chanItems = items
            chanTitle.text = if (res.isFailure) "Kênh: $chanName  (không tải được)" else "Kênh: $chanName"
            fillRow(chanBox, items)
            if (panelOpen()) loadThumbs(chanBox, items)
        }
    }

    private fun openRelated() = showPanel(focusRow = true)

    private fun closeRelated() {
        relHeader.visibility = View.GONE
        relScroll.visibility = View.GONE
        chanTitle.visibility = View.GONE
        chanScroll.visibility = View.GONE
        setCompact(false)
        // Giải phóng ảnh khi đóng
        clearThumbs(relBox); clearThumbs(chanBox)
        if (!overlay.isInTouchMode) bPlay.requestFocus()
    }

    // ---------------- Hiện/ẩn thanh điều khiển ----------------
    private fun showOverlay(focus: View?, touch: Boolean = false) {
        val wasHidden = overlay.visibility != View.VISIBLE
        overlay.visibility = View.VISIBLE
        if (wasHidden) updateTime()
        if (!touch) {
            if (focus != null) focus.requestFocus()
            else if (wasHidden || currentFocus == null) bPlay.requestFocus()
        }
        scheduleHide()
    }

    // Đang chạm / kéo danh sách thì chưa ẩn; thả tay ra mới đếm lại giờ ẩn
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (overlay.visibility == View.VISIBLE) {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) Bg.main.removeCallbacks(hideRunnable)
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) scheduleHide()
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun scheduleHide() {
        Bg.main.removeCallbacks(hideRunnable)
        if (player.playWhenReady && msg.visibility != View.VISIBLE)
            Bg.main.postDelayed(hideRunnable, if (panelOpen()) 10_000 else 5_000)
    }

    private fun hideOverlay() {
        if (panelOpen()) closeRelated()
        overlay.visibility = View.GONE
        findViewById<View>(R.id.root).requestFocus()
    }

    private fun inRelated() = relScroll.visibility == View.VISIBLE && relBox.findFocus() != null
    private fun inChan() = chanScroll.visibility == View.VISIBLE && chanBox.findFocus() != null
    private fun inCtrls() = ctrls.findFocus() != null

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val code = e.keyCode
        // Phím media luôn hoạt động
        if (e.action == KeyEvent.ACTION_DOWN) {
            when (code) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> { togglePlay(); showOverlay(bPlay); return true }
                KeyEvent.KEYCODE_MEDIA_PLAY -> { if (!player.playWhenReady) togglePlay(); return true }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> { if (player.playWhenReady) togglePlay(); showOverlay(bPlay); return true }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { seekBy(10_000); showOverlay(null); return true }
                KeyEvent.KEYCODE_MEDIA_REWIND -> { seekBy(-10_000); showOverlay(null); return true }
                KeyEvent.KEYCODE_MEDIA_NEXT -> { playNext(false); return true }
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { playPrev(); return true }
            }
        }
        if (code == KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(e)

        val hidden = overlay.visibility != View.VISIBLE
        if (hidden) {
            if (e.action != KeyEvent.ACTION_DOWN) return true
            when (code) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> { togglePlay(); showOverlay(bPlay) }
                KeyEvent.KEYCODE_DPAD_LEFT -> { seekBy(-10_000); showOverlay(seek) }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { seekBy(10_000); showOverlay(seek) }
                else -> showOverlay(bPlay)
            }
            return true
        }

        scheduleHide()
        if (e.action == KeyEvent.ACTION_DOWN) {
            if (code == KeyEvent.KEYCODE_DPAD_DOWN && inCtrls()) { openRelated(); return true }
            // Hàng 1 (liên quan): xuống = sang hàng kênh, lên = đóng. Hàng 2 (kênh): lên = về hàng 1
            if (code == KeyEvent.KEYCODE_DPAD_DOWN && inRelated() && chanBox.childCount > 0) {
                chanBox.getChildAt(0).requestFocus(); return true
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP && inChan()) {
                if (relBox.childCount > 0 && relScroll.visibility == View.VISIBLE) relBox.getChildAt(0).requestFocus() else closeRelated()
                return true
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP && inRelated()) { closeRelated(); return true }
            if (code == KeyEvent.KEYCODE_DPAD_DOWN && inChan()) return true
            if (code == KeyEvent.KEYCODE_DPAD_DOWN && inRelated()) return true
        }
        return super.dispatchKeyEvent(e)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            panelOpen() -> closeRelated()
            overlay.visibility == View.VISIBLE && player.playWhenReady && msg.visibility != View.VISIBLE -> hideOverlay()
            else -> {
                savePosition()
                if (player.playWhenReady && msg.visibility != View.VISIBLE) {
                    // Đang phát: về trang chủ nhưng vẫn phát tiếp, điều khiển ở thanh "đang phát"
                    startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                } else finish()
            }
        }
    }

    /** Mở video khác khi trình phát đang chạy nền (từ trang chủ). */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val url = intent.getStringExtra(EXTRA_URL) ?: return
        setIntent(intent)
        if (url != curUrl) play(url, remember = true)
    }

    override fun onPause() {
        super.onPause()
        savePosition()
        // Nghe nền luôn bật: thoát ra ngoài vẫn phát tiếp (chỉ dừng khi đóng hẳn trình phát)
        if (isFinishing) player.playWhenReady = false
    }

    override fun onStop() {
        super.onStop()
        if (!isFinishing) {
            inBackground = true
            // Không có màn hình -> tắt phần hình cho nhẹ máy, chỉ còn tiếng
            selector.setParameters(selector.buildUponParameters().setTrackTypeDisabled(com.google.android.exoplayer2.C.TRACK_TYPE_VIDEO, true))
            PlaybackService.show(this)
        }
    }

    override fun onStart() {
        super.onStart()
        if (inBackground) {
            inBackground = false
            selector.setParameters(selector.buildUponParameters().setTrackTypeDisabled(com.google.android.exoplayer2.C.TRACK_TYPE_VIDEO, false))
        }
        // Bật dịch vụ nghe nền ngay khi trình phát đang hiện trên màn hình
        // (Android mới không cho bật lúc app đã ở nền) -> ra màn hình chính là nghe tiếp luôn
        PlaybackService.show(this)
    }

    // ---------------- Nghe nền / Hẹn giờ ----------------

    private fun askNotifyPermission() {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission("android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            try { requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 11) } catch (_: Exception) {}
        }
    }

    private fun refreshBg() { if (!isFinishing) PlaybackService.show(this) }

    // PlaybackService.Controller (nút trên thông báo / tai nghe)
    override val npTitle: String get() = vTitle.text?.toString().orEmpty()
    override val npSub: String get() = vSub.text?.toString().orEmpty()
    override val npPlaying: Boolean get() = player.playWhenReady
    override fun next() = playNext(auto = false)
    override fun prev() = playPrev()
    override fun stopAll() {
        savePosition()
        player.playWhenReady = false
        finish()
    }

    private fun chooseSleep() {
        val mins = intArrayOf(15, 30, 45, 60, 90, 120)
        val labels = ArrayList<String>()
        labels.add(if (sleepAt == 0L && !sleepEndOfVideo) "✓  Không hẹn giờ" else "    Tắt hẹn giờ")
        labels.add((if (sleepEndOfVideo) "✓  " else "    ") + "Hết video đang phát")
        for (m in mins) labels.add("    Sau $m phút")
        AlertDialog.Builder(this).setTitle("Hẹn giờ tắt").setItems(labels.toTypedArray()) { _, w ->
            Bg.main.removeCallbacks(sleepRunnable)
            sleepAt = 0L; sleepEndOfVideo = false
            when (w) {
                0 -> Toast.makeText(this, "Đã tắt hẹn giờ", Toast.LENGTH_SHORT).show()
                1 -> { sleepEndOfVideo = true; Toast.makeText(this, "Sẽ dừng khi hết video này", Toast.LENGTH_SHORT).show() }
                else -> {
                    val m = mins[w - 2]
                    sleepAt = System.currentTimeMillis() + m * 60_000L
                    Bg.main.postDelayed(sleepRunnable, m * 60_000L)
                    Toast.makeText(this, "Sẽ dừng sau $m phút", Toast.LENGTH_SHORT).show()
                }
            }
            updateTimerButton()
        }.show()
        showOverlay(bTimer)
    }

    private fun updateTimerButton() {
        bTimer.text = when {
            sleepEndOfVideo -> "Hết video"
            sleepAt > 0 -> "Còn ${((sleepAt - System.currentTimeMillis()) / 60_000 + 1).coerceAtLeast(1)} phút"
            else -> "Hẹn giờ"
        }
    }

    private fun sleepNow() {
        sleepAt = 0L; sleepEndOfVideo = false
        Bg.main.removeCallbacks(sleepRunnable)
        savePosition()
        player.playWhenReady = false
        updateTimerButton()
        refreshBg()
        Toast.makeText(this, "Hết giờ hẹn - đã tạm dừng", Toast.LENGTH_LONG).show()
    }

    override fun onDestroy() {
        super.onDestroy()
        Bg.main.removeCallbacks(sleepRunnable)
        if (PlaybackService.Ctl.controller === this) PlaybackService.Ctl.controller = null
        PlaybackService.hide(this)
        token++
        Bg.main.removeCallbacks(tick)
        Bg.main.removeCallbacks(hideRunnable)
        player.release()
        ImageLoader.clear()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object { const val EXTRA_URL = "url" }
}
