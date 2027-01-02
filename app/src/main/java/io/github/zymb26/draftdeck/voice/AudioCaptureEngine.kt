package io.github.zymb26.draftdeck.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

data class LiveCaptureStats(
    val routedDevice: String,
    val audioInitNote: String,
    val nonZeroSamples: Long,
    val totalSamples: Long,
    val elapsedMs: Long,
    val remainingCapMs: Long,
    val liveWindowRms: Double,
    val peakWindowRms: Double,
    val meanWindowRms: Double,
)

data class CaptureStopResult(
    val pcmBytes: ByteArray,
    val routedDevice: String,
    val audioInitNote: String,
    val hitSafetyCap: Boolean,
)

sealed interface StartCaptureOutcome {
    data class Started(val routedDevice: String, val audioInitNote: String) : StartCaptureOutcome
    data class Failed(val reason: String) : StartCaptureOutcome
}

interface AudioRecorderGateway {
    fun startCapture(
        maxDurationMs: Long,
        onProgress: (LiveCaptureStats) -> Unit,
        onAutoCapReached: (CaptureStopResult) -> Unit,
        onCaptureError: (String) -> Unit,
    ): StartCaptureOutcome

    suspend fun stopAndCollect(): CaptureStopResult

    fun cancelAndRelease()
}

class AudioCaptureEngine(
    private val context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : AudioRecorderGateway {

    private val lock = Any()
    private var activeCapturing: AtomicBoolean? = null
    private var activeCancelled: AtomicBoolean? = null
    private var audioRecord: AudioRecord? = null
    private var readJob: Job? = null
    private var ramBuffer = ByteArrayOutputStream(WavEncoder.INITIAL_RAM_BUFFER_BYTES)
    private var lastRoutedDevice: String = "none"
    private var lastInitNote: String = "idle"
    private var hitSafetyCap: Boolean = false

    @SuppressLint("MissingPermission")
    override fun startCapture(
        maxDurationMs: Long,
        onProgress: (LiveCaptureStats) -> Unit,
        onAutoCapReached: (CaptureStopResult) -> Unit,
        onCaptureError: (String) -> Unit,
    ): StartCaptureOutcome {
        val hasPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPerm) {
            return StartCaptureOutcome.Failed("RECORD_AUDIO permission missing")
        }

        cancelAndRelease()

        val minBufferSize = AudioRecord.getMinBufferSize(
            WavEncoder.SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBufferSize <= 0) {
            val msg = "getMinBufferSize failed ($minBufferSize)"
            lastInitNote = msg
            return StartCaptureOutcome.Failed(msg)
        }

        val bufferSizeBytes = maxOf(minBufferSize * 2, WavEncoder.WINDOW_BYTES * 8)
        val record = try {
            val format = AudioFormat.Builder()
                .setSampleRate(WavEncoder.SAMPLE_RATE_HZ)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()
            AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferSizeBytes)
                .build()
        } catch (e: Exception) {
            val msg = "AudioRecord build failed: ${e.javaClass.simpleName}: ${e.message}"
            lastInitNote = msg
            return StartCaptureOutcome.Failed(msg)
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            val msg = "AudioRecord uninitialized (state=${record.state})"
            runCatching { record.release() }
            lastInitNote = msg
            return StartCaptureOutcome.Failed(msg)
        }

        try {
            record.startRecording()
        } catch (e: Exception) {
            val msg = "startRecording failed: ${e.javaClass.simpleName}: ${e.message}"
            runCatching { record.release() }
            lastInitNote = msg
            return StartCaptureOutcome.Failed(msg)
        }

        val initialDevice = formatDeviceInfo(record.routedDevice)
        val initNote = "OK (minBuf=$minBufferSize, buf=$bufferSizeBytes)"
        val localBuffer = ByteArrayOutputStream(WavEncoder.INITIAL_RAM_BUFFER_BYTES)
        val sessionCapturing = AtomicBoolean(true)
        val sessionCancelled = AtomicBoolean(false)

        synchronized(lock) {
            audioRecord = record
            ramBuffer = localBuffer
            activeCapturing = sessionCapturing
            activeCancelled = sessionCancelled
            lastRoutedDevice = initialDevice
            lastInitNote = initNote
            hitSafetyCap = false
        }

        val maxBytes = ((maxDurationMs.coerceAtLeast(1_000L) * WavEncoder.BYTES_PER_SECOND) / 1000L)
            .toInt() and 1.inv()
        val startNanos = System.nanoTime()

        // Single owner of record.release(): the Dispatchers.IO read coroutine's finally block.
        val job = CoroutineScope(ioDispatcher).launch {
            val chunk = ByteArray(WavEncoder.WINDOW_BYTES)
            var totalSamples = 0L
            var nonZeroSamples = 0L
            var peakRms = 0.0
            var sumRms = 0.0
            var windows = 0
            var lastUiReportNanos = 0L
            var reachedCap = false
            var captureErrorMsg: String? = null
            var capStopResult: CaptureStopResult? = null

            try {
                while (sessionCapturing.get()) {
                    val read = try {
                        record.read(chunk, 0, chunk.size)
                    } catch (e: Exception) {
                        if (sessionCapturing.compareAndSet(true, false)) {
                            captureErrorMsg = "read() threw ${e.javaClass.simpleName}: ${e.message}"
                        }
                        break
                    }
                    if (read < 0) {
                        if (sessionCapturing.compareAndSet(true, false)) {
                            captureErrorMsg = "read() error code $read"
                        }
                        break
                    }
                    if (read == 0) continue

                    val usable = read and 1.inv()
                    if (usable <= 0) continue

                    val remainingBytes = maxBytes - localBuffer.size()
                    val toWrite = minOf(usable, remainingBytes) and 1.inv()
                    if (toWrite > 0) {
                        synchronized(lock) { localBuffer.write(chunk, 0, toWrite) }
                        val samples = (toWrite / WavEncoder.BYTES_PER_SAMPLE).toLong()
                        totalSamples += samples
                        nonZeroSamples += WavEncoder.countNonZeroSamples(chunk, 0, toWrite)
                        val windowRms = WavEncoder.computeWindowRms(chunk, 0, toWrite)
                        if (windowRms > peakRms) peakRms = windowRms
                        sumRms += windowRms
                        windows++

                        val nowNanos = System.nanoTime()
                        val elapsedMs = (nowNanos - startNanos) / 1_000_000L

                        if (nowNanos - lastUiReportNanos >= 80_000_000L) {
                            lastUiReportNanos = nowNanos
                            val deviceLabel = formatDeviceInfo(record.routedDevice)
                            synchronized(lock) { lastRoutedDevice = deviceLabel }
                            onProgress(
                                LiveCaptureStats(
                                    routedDevice = deviceLabel,
                                    audioInitNote = initNote,
                                    nonZeroSamples = nonZeroSamples,
                                    totalSamples = totalSamples,
                                    elapsedMs = elapsedMs,
                                    remainingCapMs = (maxDurationMs - elapsedMs).coerceAtLeast(0L),
                                    liveWindowRms = windowRms,
                                    peakWindowRms = peakRms,
                                    meanWindowRms = if (windows > 0) sumRms / windows else 0.0,
                                ),
                            )
                        }

                        if (localBuffer.size() >= maxBytes || elapsedMs >= maxDurationMs) {
                            reachedCap = sessionCapturing.compareAndSet(true, false)
                            break
                        }
                    } else {
                        reachedCap = sessionCapturing.compareAndSet(true, false)
                        break
                    }
                }
            } finally {
                val finalDevice = runCatching { formatDeviceInfo(record.routedDevice) }.getOrNull()
                runCatching { record.stop() }
                runCatching { record.release() }

                synchronized(lock) {
                    if (!finalDevice.isNullOrEmpty() && finalDevice != "unresolved") {
                        lastRoutedDevice = finalDevice
                    }
                    if (captureErrorMsg != null) {
                        lastInitNote = captureErrorMsg!!
                    }
                    hitSafetyCap = reachedCap
                    if (reachedCap && !sessionCancelled.get()) {
                        capStopResult = CaptureStopResult(
                            pcmBytes = localBuffer.toByteArray(),
                            routedDevice = lastRoutedDevice,
                            audioInitNote = lastInitNote,
                            hitSafetyCap = true,
                        )
                    }
                    if (audioRecord === record) {
                        audioRecord = null
                        readJob = null
                        activeCapturing = null
                        activeCancelled = null
                        if (sessionCancelled.get() || reachedCap || captureErrorMsg != null) {
                            ramBuffer = ByteArrayOutputStream(0)
                        }
                    }
                }
            }

            if (!sessionCancelled.get()) {
                val err = captureErrorMsg
                val cap = capStopResult
                if (err != null) {
                    onCaptureError(err)
                } else if (cap != null) {
                    onAutoCapReached(cap)
                }
            }
        }

        synchronized(lock) {
            if (audioRecord === record) {
                readJob = job
            }
        }

        return StartCaptureOutcome.Started(routedDevice = initialDevice, audioInitNote = initNote)
    }

    override suspend fun stopAndCollect(): CaptureStopResult = withContext(ioDispatcher) {
        val recordToStop: AudioRecord?
        val jobToJoin: Job?
        val bufferToDrain: ByteArrayOutputStream
        val sessionCapturing: AtomicBoolean?
        synchronized(lock) {
            recordToStop = audioRecord
            jobToJoin = readJob
            bufferToDrain = ramBuffer
            sessionCapturing = activeCapturing
        }
        sessionCapturing?.set(false)
        runCatching { recordToStop?.stop() }
        runCatching { jobToJoin?.join() }

        synchronized(lock) {
            val bytes = bufferToDrain.toByteArray()
            val device = lastRoutedDevice
            val note = lastInitNote
            val capReached = hitSafetyCap
            if (ramBuffer === bufferToDrain) {
                ramBuffer = ByteArrayOutputStream(0)
            }
            CaptureStopResult(
                pcmBytes = bytes,
                routedDevice = device,
                audioInitNote = note,
                hitSafetyCap = capReached,
            )
        }
    }

    override fun cancelAndRelease() {
        val recordToStop: AudioRecord?
        val jobToCancel: Job?
        val sessionCapturing: AtomicBoolean?
        val sessionCancelled: AtomicBoolean?
        synchronized(lock) {
            recordToStop = audioRecord
            jobToCancel = readJob
            sessionCapturing = activeCapturing
            sessionCancelled = activeCancelled
            audioRecord = null
            readJob = null
            activeCapturing = null
            activeCancelled = null
            ramBuffer = ByteArrayOutputStream(0)
        }
        sessionCancelled?.set(true)
        sessionCapturing?.set(false)
        // Only stop() here to unblock native read(); the IO coroutine's finally block owns release().
        if (recordToStop != null) {
            runCatching { recordToStop.stop() }
        }
        jobToCancel?.cancel()
    }

    companion object {
        internal fun formatDeviceInfo(device: AudioDeviceInfo?): String {
            if (device == null) return "unresolved"
            val name = device.productName?.toString()?.trim().orEmpty().ifEmpty { "unnamed" }
            return "$name (${deviceTypeLabel(device.type)} #${device.type})"
        }

        private fun deviceTypeLabel(type: Int): String {
            if (Build.VERSION.SDK_INT >= 31 && type == AudioDeviceInfo.TYPE_BLE_HEADSET) {
                return "BLE_HEADSET"
            }
            return when (type) {
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "BT_SCO"
                AudioDeviceInfo.TYPE_BUILTIN_MIC -> "BUILTIN_MIC"
                AudioDeviceInfo.TYPE_USB_DEVICE -> "USB_DEVICE"
                AudioDeviceInfo.TYPE_USB_HEADSET -> "USB_HEADSET"
                AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB_ACCESSORY"
                AudioDeviceInfo.TYPE_WIRED_HEADSET -> "WIRED_HEADSET"
                AudioDeviceInfo.TYPE_REMOTE_SUBMIX -> "REMOTE_SUBMIX"
                AudioDeviceInfo.TYPE_TELEPHONY -> "TELEPHONY"
                AudioDeviceInfo.TYPE_LINE_ANALOG -> "LINE_ANALOG"
                AudioDeviceInfo.TYPE_LINE_DIGITAL -> "LINE_DIGITAL"
                AudioDeviceInfo.TYPE_HDMI -> "HDMI"
                else -> "TYPE_$type"
            }
        }
    }
}
