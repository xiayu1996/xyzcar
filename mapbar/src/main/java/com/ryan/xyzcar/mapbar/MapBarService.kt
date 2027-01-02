package com.ryan.xyzcar.mapbar

import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaMetadata
import android.media.browse.MediaBrowser
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.RemoteException
import android.service.media.MediaBrowserService

/** 替真正的播放器登记一个媒体会话：把播放信息给车机看，把车机发来的操作转回去。自己不出声 */
class MapBarService : MediaBrowserService() {
    private var session: MediaSession? = null
    private var host: Messenger? = null
    private var silence: AudioTrack? = null

    private val inbox = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(m: Message) {
            // 任何应用都能连上来，只认同一签名的
            if (m.what != MapBarProtocol.MSG_STATE || packageManager.checkSignatures(Process.myUid(), m.sendingUid) != PackageManager.SIGNATURE_MATCH) return
            host = m.replyTo ?: return
            show(m.data)
        }
    })

    override fun onBind(intent: Intent): IBinder? = if (intent.action == MapBarProtocol.ACTION) inbox.binder else super.onBind(intent)

    override fun onUnbind(intent: Intent): Boolean {
        // 播放器走了就从播放条上撤下来
        if (intent.action == MapBarProtocol.ACTION) clear()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clear()
        super.onDestroy()
    }

    private fun clear() {
        host = null
        silent(false)
        session?.release()
        session = null
    }

    @Suppress("DEPRECATION")
    private fun show(b: Bundle) {
        val s = session ?: MediaSession(this, "xyzcar-mapbar").also {
            it.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS)
            it.setCallback(callback)
            if (sessionToken == null) sessionToken = it.sessionToken
            session = it
        }
        b.getParcelable<PendingIntent>(MapBarProtocol.OPEN)?.let(s::setSessionActivity)
        val artist = b.getString(MapBarProtocol.ARTIST)
        s.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, b.getString(MapBarProtocol.TITLE))
                .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, artist)
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, b.getParcelable<Bitmap>(MapBarProtocol.ART))
                .putLong(MediaMetadata.METADATA_KEY_DURATION, b.getLong(MapBarProtocol.DURATION)).build(),
        )
        val playing = b.getBoolean(MapBarProtocol.PLAYING)
        s.isActive = true
        s.setPlaybackState(
            PlaybackState.Builder().setActions(ACTIONS).setState(
                if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                b.getLong(MapBarProtocol.POSITION), if (playing) b.getFloat(MapBarProtocol.SPEED, 1f) else 0f,
            ).build(),
        )
        silent(playing && b.getBoolean(MapBarProtocol.SILENT))
    }

    private fun silent(on: Boolean) {
        if (on == (silence != null)) return
        silence?.release()
        silence = null
        if (!on) return
        val t = AudioTrack(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build(),
            AudioFormat.Builder().setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build(),
            RATE * 2, AudioTrack.MODE_STATIC, AudioManager.AUDIO_SESSION_ID_GENERATE,
        )
        // 一秒静音循环播放
        if (t.write(ShortArray(RATE), 0, RATE) <= 0) { t.release(); return }
        t.setLoopPoints(0, RATE, -1)
        t.play()
        silence = t
    }

    private fun tell(command: String, position: Long = 0) {
        val from = if (Build.VERSION.SDK_INT >= 28) try { session?.currentControllerInfo?.packageName } catch (_: IllegalStateException) { null } else null
        val m = Message.obtain(null, MapBarProtocol.MSG_COMMAND).apply {
            data = Bundle().apply {
                putString(MapBarProtocol.COMMAND, command)
                putString(MapBarProtocol.FROM, from)
                putLong(MapBarProtocol.POSITION, position)
            }
        }
        try { host?.send(m) } catch (_: RemoteException) { clear() }
    }

    private val callback = object : MediaSession.Callback() {
        override fun onPlay() = tell("play")
        override fun onPause() = tell("pause")
        override fun onStop() = tell("stop")
        override fun onSkipToNext() = tell("next")
        override fun onSkipToPrevious() = tell("prev")
        override fun onFastForward() = tell("forward")
        override fun onRewind() = tell("rewind")
        override fun onSeekTo(pos: Long) = tell("seek", pos)
    }

    /** 不提供任何内容 */
    override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: Bundle?): BrowserRoot? = BrowserRoot("root", null)
    override fun onLoadChildren(parentId: String, result: Result<MutableList<MediaBrowser.MediaItem>>) = result.sendResult(mutableListOf())

    private companion object {
        const val RATE = 8_000
        const val ACTIONS = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or
            PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO
    }
}
