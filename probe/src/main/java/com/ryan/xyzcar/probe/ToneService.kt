package com.ryan.xyzcar.probe

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaDescription
import android.media.MediaMetadata
import android.media.browse.MediaBrowser
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.service.media.MediaBrowserService
import android.view.KeyEvent
import kotlin.math.PI
import kotlin.math.sin

/** 放一段轻的提示音，并像正常播放器一样登记到系统，用来看方向盘、播放条能不能控制它 */
class ToneService : MediaBrowserService() {
    private lateinit var session: MediaSession
    private var tone: Tone? = null

    override fun onCreate() {
        super.onCreate()
        session = newSession(this)
        session.setCallback(callback)
        sessionToken = session.sessionToken
        session.isActive = true
        current = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            else startForeground(1, notification())
        } catch (e: RuntimeException) {
            Probe.report.put("err.fgs", AutoCheck.describe(e), 0)
        }
        if (intent?.getBooleanExtra(EXTRA_PLAY, false) == true) setPlaying(true)
        else if (intent?.getBooleanExtra(EXTRA_SELF, false) != true) {
            // 不是本工具启动的，说明语音助手按旧方式来唤醒了
            Probe.report.put("voice.wake", intent?.action ?: "start", 0)
            Probe.emit(Event("wake", "start"))
        }
        return START_NOT_STICKY
    }

    fun setPlaying(on: Boolean) {
        val playing = if (on) {
            if (tone == null) {
                val focused = requestFocus(this)
                if (!focused) Probe.note("focus:refused")
                tone = if (focused) Tone().also { it.start() } else null
            }
            tone != null
        } else {
            tone?.let { played += it.frames; it.stop() }
            tone = null
            false
        }
        session.setPlaybackState(state(playing))
        onState?.invoke()
    }

    /** 播放条组件代为登记时，试试本工具自己的会话关掉会不会更好 */
    fun exposed(on: Boolean) { session.isActive = on }

    val playing: Boolean get() = tone != null

    /** 累计放出的声音帧数，暂停后再放也接着加 */
    private var played = 0L
    val progress: Long get() = played + (tone?.frames ?: 0)

    private fun source(): String? = if (Build.VERSION.SDK_INT >= 28) try { session.currentControllerInfo.packageName } catch (_: IllegalStateException) { null } else null

    private fun got(action: String) {
        val from = source()
        Probe.emit(Event("media", action, from))
    }

    private val callback = object : MediaSession.Callback() {
        override fun onMediaButtonEvent(i: Intent): Boolean {
            @Suppress("DEPRECATION") val key = i.getParcelableExtra<KeyEvent>(Intent.EXTRA_KEY_EVENT)
            if (key?.action == KeyEvent.ACTION_DOWN && key.repeatCount == 0) Probe.note("key:${key.keyCode}")
            return super.onMediaButtonEvent(i)
        }
        override fun onPlay() { setPlaying(true); got("play") }
        override fun onPause() { setPlaying(false); got("pause") }
        override fun onStop() { setPlaying(false); got("stop") }
        override fun onSkipToNext() = got("next")
        override fun onSkipToPrevious() = got("prev")
        override fun onFastForward() = got("forward")
        override fun onRewind() = got("rewind")
        override fun onSeekTo(pos: Long) = got("seek")
        override fun onPlayFromSearch(query: String?, extras: Bundle?) {
            Probe.report.put("voice.session", "playFromSearch", 0)
            Probe.emit(Event("voice", "playFromSearch", source(), BydVoice.named(query.orEmpty())))
        }
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        val b = if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("test", "测试声音", NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(this, "test")
        } else @Suppress("DEPRECATION") Notification.Builder(this)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return b.setSmallIcon(R.drawable.ic_stat).setContentTitle(TITLE).setContentText(ARTIST).setContentIntent(open)
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken)).build()
    }

    override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: Bundle?): BrowserRoot {
        if (clientPackageName != packageName) {
            Probe.report.put("browse", clientPackageName, 1)
            Probe.note("browse:$clientPackageName")
        }
        return BrowserRoot("root", null)
    }

    override fun onLoadChildren(parentId: String, result: Result<MutableList<MediaBrowser.MediaItem>>) = result.sendResult(mutableListOf())

    override fun onDestroy() {
        if (current === this) current = null
        tone?.stop()
        abandonFocus(this)
        session.release()
        super.onDestroy()
    }

    data class SelfTest(val session: String, val focus: Boolean, val sound: Boolean)

    companion object {
        const val TITLE = "测试声音"
        const val ARTIST = "XYZCar 适配检测"
        private const val EXTRA_PLAY = "play"
        private const val EXTRA_SELF = "self"
        @Volatile var current: ToneService? = null
            private set
        /** 播放状态变化时通知播放条组件 */
        @Volatile var onState: (() -> Unit)? = null

        /** 界面在前台时直接启动；不用 startForegroundService，否则刚启动就停止会被系统判为崩溃 */
        fun start(ctx: Context, play: Boolean) {
            ctx.startService(Intent(ctx, ToneService::class.java).putExtra(EXTRA_PLAY, play).putExtra(EXTRA_SELF, true))
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, ToneService::class.java))
        }

        private fun newSession(ctx: Context) = MediaSession(ctx, "xyzcar-probe").apply {
            @Suppress("DEPRECATION") setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS)
            setSessionActivity(PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            setMetadata(
                MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, TITLE).putString(MediaMetadata.METADATA_KEY_ARTIST, ARTIST)
                    .putString(MediaMetadata.METADATA_KEY_ALBUM, ARTIST).putString(MediaMetadata.METADATA_KEY_MEDIA_ID, "probe-1")
                    .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, cover()).putLong(MediaMetadata.METADATA_KEY_DURATION, 600_000).build(),
            )
            setQueue(listOf(1L, 2L).map { MediaSession.QueueItem(MediaDescription.Builder().setMediaId("probe-$it").setTitle(TITLE).setSubtitle(ARTIST).build(), it) })
            setPlaybackState(state(false))
        }

        /** 有的播放条没有封面就不显示 */
        internal fun cover(): Bitmap = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF17719F.toInt()) }

        private fun state(playing: Boolean): PlaybackState = PlaybackState.Builder()
            .setActions(
                PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or
                    PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO or
                    PlaybackState.ACTION_PLAY_FROM_SEARCH,
            )
            .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, 0, if (playing) 1f else 0f).build()

        private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        private val onFocus = AudioManager.OnAudioFocusChangeListener { change ->
            // loss 说明有别的应用开始放了，short / duck 多半是语音助手或导航在说话
            Probe.note("focus:" + when (change) { 1 -> "gain"; -1 -> "loss"; -2 -> "short"; -3 -> "duck"; else -> change.toString() })
            if (change == AudioManager.AUDIOFOCUS_LOSS) current?.setPlaying(false)
        }
        private val focus by lazy { if (Build.VERSION.SDK_INT >= 26) AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attributes).setOnAudioFocusChangeListener(onFocus).build() else null }

        private fun requestFocus(ctx: Context): Boolean {
            val am = ctx.getSystemService(AudioManager::class.java)
            val f = focus
            val r = if (Build.VERSION.SDK_INT >= 26 && f != null) am.requestAudioFocus(f)
            else @Suppress("DEPRECATION") am.requestAudioFocus(onFocus, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
            return r == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }

        private fun abandonFocus(ctx: Context) {
            val am = ctx.getSystemService(AudioManager::class.java)
            val f = focus
            if (Build.VERSION.SDK_INT >= 26 && f != null) am.abandonAudioFocusRequest(f) else @Suppress("DEPRECATION") am.abandonAudioFocus(onFocus)
        }

        /** 放约 1 秒静音，确认会话、音频焦点和声音输出都正常 */
        fun selfTest(ctx: Context): SelfTest {
            val session = try {
                newSession(ctx).run { isActive = true; release() }
                "ok"
            } catch (e: RuntimeException) {
                AutoCheck.describe(e)
            }
            // 语音助手或导航正在说话时会暂时抢不到，等一下再试一次
            val focused = requestFocus(ctx) || run { SystemClock.sleep(2000); requestFocus(ctx) }
            val tone = Tone(silent = true)
            return try {
                val ok = tone.start()
                SystemClock.sleep(1000)
                SelfTest(session, focused, ok && tone.frames > 0)
            } finally {
                tone.stop()
                abandonFocus(ctx)
            }
        }

        private const val RATE = 44_100
    }

    /** 每 2 秒响一下的轻音 */
    private class Tone(private val silent: Boolean = false) {
        private val size = maxOf(AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), RATE / 2)
        private val track = AudioTrack(
            attributes,
            AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build(),
            size, AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE,
        )
        @Volatile private var running = false
        private var thread: Thread? = null

        val frames: Int get() = if (running) track.playbackHeadPosition else 0

        fun start(): Boolean {
            if (track.state != AudioTrack.STATE_INITIALIZED) return false
            running = true
            track.play()
            thread = Thread({
                val buf = ShortArray(RATE / 10)
                var n = 0L
                while (running) {
                    for (i in buf.indices) {
                        val t = (n++ % (RATE * 2)) / RATE.toDouble()
                        val env = if (silent || t > 0.5) 0.0 else sin(PI * t / 0.5)
                        buf[i] = (sin(2 * PI * 523.25 * t) * env * 0.18 * Short.MAX_VALUE).toInt().toShort()
                    }
                    if (track.write(buf, 0, buf.size) < 0) break
                }
            }, "tone").apply { isDaemon = true; start() }
            return true
        }

        fun stop() {
            running = false
            if (track.state == AudioTrack.STATE_INITIALIZED) {
                track.pause()
                track.flush()
            }
            thread?.join(300)
            track.release()
        }
    }
}
