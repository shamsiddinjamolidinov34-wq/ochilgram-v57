package uz.ochilgram.app.audio

import android.content.Context
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes as Media3AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

class VoicePlayerAndRecorder(private val context: Context) {
    private var exoPlayer: ExoPlayer? = null
    private var pausedMessageId: Long? = null
    private var pausedPositionMs: Long = 0L
    private var currentCompletionCb: (() -> Unit)? = null
    private var recorder: MediaRecorder? = null
    private var recordFile: File? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val progressRunnable = object : Runnable {
        override fun run() {
            val p = exoPlayer
            if (p != null && _isActivelyPlaying.value) {
                val pos = p.currentPosition.coerceAtLeast(0L)
                val dur = p.duration.takeIf { it > 0L } ?: _durationMs.value
                _currentPositionMs.value = pos
                if (dur > 0L) _durationMs.value = dur
                mainHandler.postDelayed(this, 300L)
            }
        }
    }

    private val _playingMessageId = MutableStateFlow<Long?>(null)
    val playingMessageId: StateFlow<Long?> = _playingMessageId.asStateFlow()

    private val _activeMediaMessageId = MutableStateFlow<Long?>(null)
    val activeMediaMessageId: StateFlow<Long?> = _activeMediaMessageId.asStateFlow()

    private val _playingChatId = MutableStateFlow<Long?>(null)
    val playingChatId: StateFlow<Long?> = _playingChatId.asStateFlow()

    private val _playingTitle = MutableStateFlow<String?>(null)
    val playingTitle: StateFlow<String?> = _playingTitle.asStateFlow()

    private val _isActivelyPlaying = MutableStateFlow(false)
    val isActivelyPlaying: StateFlow<Boolean> = _isActivelyPlaying.asStateFlow()

    private val _currentPositionMs = MutableStateFlow(0L)
    val currentPositionMs: StateFlow<Long> = _currentPositionMs.asStateFlow()

    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs.asStateFlow()

    private val _playbackSpeed = MutableStateFlow(1.0f)
    val playbackSpeed: StateFlow<Float> = _playbackSpeed.asStateFlow()

    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    fun playStreamUrl(
        messageId: Long,
        url: String,
        chatId: Long = 0L,
        title: String = "Musiqa ijro qilinmoqda",
        onCompleted: () -> Unit = {}
    ) {
        toggleOrStartExo(messageId, Uri.parse(url), chatId, title, onCompleted)
    }

    fun togglePlay(
        messageId: Long,
        filePath: String,
        chatId: Long = 0L,
        title: String = "Ovozli xabar ijro qilinmoqda",
        onCompleted: () -> Unit = {}
    ) {
        val uri = if (filePath.startsWith("http://") || filePath.startsWith("https://")) {
            Uri.parse(filePath)
        } else {
            Uri.fromFile(File(filePath))
        }
        toggleOrStartExo(messageId, uri, chatId, title, onCompleted)
    }

    private fun toggleOrStartExo(
        messageId: Long,
        uri: Uri,
        chatId: Long,
        title: String,
        onCompleted: () -> Unit
    ) {
        val current = exoPlayer
        if (_playingMessageId.value == messageId && current != null && _isActivelyPlaying.value) {
            pausePlaying()
            return
        }
        if (pausedMessageId == messageId && current != null) {
            runCatching {
                current.playbackParameters = PlaybackParameters(_playbackSpeed.value)
                current.play()
                _playingMessageId.value = messageId
                _activeMediaMessageId.value = messageId
                _isActivelyPlaying.value = true
                pausedMessageId = null
                mainHandler.removeCallbacks(progressRunnable)
                mainHandler.post(progressRunnable)
                return
            }
        }
        stopPlaying()
        currentCompletionCb = onCompleted
        val audioAttrs = Media3AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .build()
        val player = ExoPlayer.Builder(context)
            .setAudioAttributes(audioAttrs, true)
            .build()
        exoPlayer = player
        _playingMessageId.value = messageId
        _activeMediaMessageId.value = messageId
        _playingChatId.value = chatId
        _playingTitle.value = title
        _isActivelyPlaying.value = true
        _currentPositionMs.value = 0L
        _durationMs.value = 0L

        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    val dur = player.duration
                    if (dur > 0L) _durationMs.value = dur
                } else if (playbackState == Player.STATE_ENDED) {
                    val cb = currentCompletionCb
                    stopPlaying()
                    cb?.invoke()
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (exoPlayer === player && isPlaying) {
                    mainHandler.removeCallbacks(progressRunnable)
                    mainHandler.post(progressRunnable)
                }
            }
        })

        player.playbackParameters = PlaybackParameters(_playbackSpeed.value)
        player.setMediaItem(MediaItem.fromUri(uri))
        player.prepare()
        player.playWhenReady = true
        mainHandler.removeCallbacks(progressRunnable)
        mainHandler.post(progressRunnable)
    }

    fun pausePlaying() {
        val current = exoPlayer ?: return
        val msgId = _playingMessageId.value ?: _activeMediaMessageId.value
        runCatching {
            pausedPositionMs = current.currentPosition.coerceAtLeast(0L)
            pausedMessageId = msgId
            current.pause()
        }
        _playingMessageId.value = null
        _isActivelyPlaying.value = false
        mainHandler.removeCallbacks(progressRunnable)
    }

    fun cycleSpeed(): Float {
        val next = when (_playbackSpeed.value) {
            1.0f -> 1.5f
            1.5f -> 2.0f
            2.0f -> 0.5f
            else -> 1.0f
        }
        _playbackSpeed.value = next
        runCatching {
            exoPlayer?.playbackParameters = PlaybackParameters(next)
        }
        return next
    }

    fun seekToMs(targetMs: Long) {
        val p = exoPlayer ?: return
        runCatching {
            val dur = p.duration.takeIf { it > 0L } ?: _durationMs.value.takeIf { it > 0L } ?: Long.MAX_VALUE
            val clamped = targetMs.coerceIn(0L, dur)
            p.seekTo(clamped)
            _currentPositionMs.value = clamped
        }
    }

    fun seekRelative(deltaMs: Int) {
        val p = exoPlayer ?: return
        seekToMs(p.currentPosition + deltaMs.toLong())
    }

    fun stopPlaying() {
        mainHandler.removeCallbacks(progressRunnable)
        runCatching {
            exoPlayer?.stop()
            exoPlayer?.release()
        }
        exoPlayer = null
        currentCompletionCb = null
        pausedMessageId = null
        pausedPositionMs = 0L
        _playingMessageId.value = null
        _activeMediaMessageId.value = null
        _playingChatId.value = null
        _playingTitle.value = null
        _isActivelyPlaying.value = false
        _currentPositionMs.value = 0L
        _durationMs.value = 0L
    }

    fun startRecording(): Boolean {
        if (_isRecording.value) return false
        return runCatching {
            val outFile = File(context.cacheDir, "voice_${System.currentTimeMillis()}.m4a")
            recordFile = outFile
            val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            rec.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioSamplingRate(44100)
                setAudioEncodingBitRate(96000)
                setOutputFile(outFile.absolutePath)
                prepare()
                start()
            }
            recorder = rec
            _isRecording.value = true
            true
        }.getOrDefault(false)
    }

    fun stopRecording(): File? {
        if (!_isRecording.value) return null
        return runCatching {
            recorder?.stop()
            recorder?.release()
            recorder = null
            _isRecording.value = false
            recordFile
        }.getOrElse {
            recorder = null
            _isRecording.value = false
            null
        }
    }

    fun cancelRecording() {
        if (!_isRecording.value) return
        runCatching {
            recorder?.stop()
            recorder?.release()
        }
        recorder = null
        _isRecording.value = false
        runCatching { recordFile?.delete() }
        recordFile = null
    }

    fun startVideoRecording(): Boolean {
        if (_isRecording.value) return false
        return runCatching {
            val outFile = File(context.cacheDir, "videonote_${System.currentTimeMillis()}.mp4")
            recordFile = outFile
            val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            rec.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioSamplingRate(44100)
                setAudioEncodingBitRate(96000)
                setOutputFile(outFile.absolutePath)
                prepare()
                start()
            }
            recorder = rec
            _isRecording.value = true
            true
        }.getOrDefault(false)
    }
}

data class StreamMeta(
    val fileId: Int,
    val totalSize: Long,
    val mimeType: String,
    val pathProvider: (Int) -> String?,
    val downloadedBytesProvider: (Int) -> Long,
    val downloadedPrefixProvider: (Int, Long) -> Long,
    val isCompletedProvider: (Int) -> Boolean,
    val requestDownloadAt: (Int, Long) -> Unit
)

object LocalStreamProxy {
    private var serverSocket: ServerSocket? = null
    private var port: Int = 0
    private val streams = ConcurrentHashMap<Int, StreamMeta>()

    @Synchronized
    private fun ensureStarted(): Int {
        if (serverSocket != null && port > 0) return port
        val ss = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        serverSocket = ss
        port = ss.localPort
        thread(isDaemon = true, name = "OchilgramStreamProxy") {
            while (!ss.isClosed) {
                val client = runCatching { ss.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { handleClient(client) }
            }
        }
        return port
    }

    fun registerStream(meta: StreamMeta): String {
        val p = ensureStarted()
        streams[meta.fileId] = meta
        return "http://127.0.0.1:$p/stream/${meta.fileId}"
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            runCatching {
                val input = s.getInputStream().bufferedReader()
                val reqLine = input.readLine() ?: return
                val parts = reqLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0].uppercase()
                val path = parts[1]
                val fileId = path.substringAfterLast("/").toIntOrNull() ?: return
                val meta = streams[fileId] ?: return

                var rangeStart = 0L
                var rangeEnd = -1L
                var hasRange = false
                while (true) {
                    val line = input.readLine() ?: break
                    if (line.isBlank()) break
                    if (line.startsWith("Range:", ignoreCase = true)) {
                        val spec = line.substringAfter("bytes=").trim()
                        val bounds = spec.split("-")
                        rangeStart = bounds.getOrNull(0)?.toLongOrNull() ?: 0L
                        rangeEnd = bounds.getOrNull(1)?.toLongOrNull() ?: -1L
                        hasRange = true
                    }
                }

                meta.requestDownloadAt(fileId, rangeStart)

                var localPath: String? = null
                var waited = 0
                while (localPath.isNullOrBlank() && waited < 20000) {
                    localPath = meta.pathProvider(fileId)
                    if (!localPath.isNullOrBlank() && File(localPath).exists()) break
                    Thread.sleep(40)
                    waited += 40
                }
                val file = localPath?.let { File(it) } ?: return
                if (!file.exists()) return

                val total = meta.totalSize.takeIf { it > 0 } ?: file.length().coerceAtLeast(1L)
                val end = if (rangeEnd in rangeStart until total) rangeEnd else total - 1L
                val contentLength = (end - rangeStart + 1L).coerceAtLeast(0L)

                val out = s.getOutputStream()
                val crlf = String(byteArrayOf(13, 10))
                val header = buildString {
                    if (hasRange) {
                        append("HTTP/1.1 206 Partial Content").append(crlf)
                        append("Content-Range: bytes $rangeStart-$end/$total").append(crlf)
                    } else {
                        append("HTTP/1.1 200 OK").append(crlf)
                    }
                    append("Content-Type: ${meta.mimeType}").append(crlf)
                    append("Accept-Ranges: bytes").append(crlf)
                    append("Content-Length: $contentLength").append(crlf)
                    append("Connection: close").append(crlf).append(crlf)
                }
                out.write(header.toByteArray())
                out.flush()
                if (method == "HEAD") return

                RandomAccessFile(file, "r").use { raf ->
                    var pos = rangeStart
                    val buf = ByteArray(32768)
                    var stallMs = 0
                    while (pos <= end) {
                        val isCompleted = meta.isCompletedProvider(fileId)
                        val prefix = if (isCompleted) {
                            (file.length() - pos).coerceAtLeast(0L)
                        } else {
                            meta.downloadedPrefixProvider(fileId, pos)
                        }
                        if (prefix > 0L) {
                            raf.seek(pos)
                            val toRead = minOf(buf.size.toLong(), end - pos + 1L, prefix).toInt()
                            val n = raf.read(buf, 0, toRead)
                            if (n > 0) {
                                out.write(buf, 0, n)
                                pos += n
                                stallMs = 0
                                continue
                            }
                        }
                        if (isCompleted && pos >= file.length()) break
                        if (stallMs == 0 || stallMs % 1500 == 0) {
                            meta.requestDownloadAt(fileId, pos)
                        }
                        Thread.sleep(50)
                        stallMs += 50
                        if (stallMs > 60000) break
                    }
                    out.flush()
                }
            }
        }
    }
}
