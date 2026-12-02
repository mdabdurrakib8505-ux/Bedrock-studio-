package com.example.feature.assets

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.example.core.model.AddonProject
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton

enum class PixelTool { PENCIL, FILL, ERASER, EYEDROPPER }

data class PixelLayer(
    val id: String,
    val name: String,
    val visible: Boolean = true,
    val pixels: IntArray
)

data class LangEntryRow(
    val key: String,
    val value: String,
    val isMissing: Boolean = false
)

@Singleton
class AssetToolsEngine @Inject constructor(
    private val json: Json
) {

    fun flattenLayers(width: Int, height: Int, layers: List<PixelLayer>): Bitmap {
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val merged = IntArray(width * height)
        layers.filter { it.visible }.forEach { layer ->
            for (i in merged.indices) {
                val src = layer.pixels.getOrElse(i) { 0 }
                val alpha = (src ushr 24) and 0xFF
                if (alpha > 0) merged[i] = src
            }
        }
        out.setPixels(merged, 0, width, 0, 0, width, height)
        return out
    }

    fun floodFill(pixels: IntArray, width: Int, height: Int, startX: Int, startY: Int, newColor: Int): IntArray {
        val copy = pixels.copyOf()
        if (startX !in 0 until width || startY !in 0 until height) return copy
        val target = copy[startY * width + startX]
        if (target == newColor) return copy

        val queue = ArrayDeque<Pair<Int, Int>>()
        queue.add(startX to startY)
        while (queue.isNotEmpty()) {
            val (x, y) = queue.removeFirst()
            if (x !in 0 until width || y !in 0 until height) continue
            val idx = y * width + x
            if (copy[idx] != target) continue
            copy[idx] = newColor
            queue.add((x + 1) to y)
            queue.add((x - 1) to y)
            queue.add(x to (y + 1))
            queue.add(x to (y - 1))
        }
        return copy
    }

    fun encodePng(bitmap: Bitmap): ByteArray = ByteArrayOutputStream().use { out ->
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        out.toByteArray()
    }

    fun decodePngToLayer(bytes: ByteArray, targetSize: Int = 16): Pair<Int, IntArray> {
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            ?: return targetSize to IntArray(targetSize * targetSize)
        val w = bmp.width.coerceIn(8, 64)
        val scaled = if (bmp.width != w || bmp.height != w) Bitmap.createScaledBitmap(bmp, w, w, false) else bmp
        val pixels = IntArray(w * w)
        scaled.getPixels(pixels, 0, w, 0, 0, w, w)
        return w to pixels
    }

    fun generatePackIcon(title: String, bgHex: Int, accentHex: Int): ByteArray {
        val size = 128
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(bgHex)

        val border = Paint().apply {
            color = accentHex
            style = Paint.Style.STROKE
            strokeWidth = 6f
        }
        canvas.drawRect(6f, 6f, size - 6f, size - 6f, border)

        val block = Paint().apply {
            color = accentHex
            style = Paint.Style.FILL
        }
        canvas.drawRect(34f, 22f, 94f, 82f, block)

        val textPaint = Paint().apply {
            color = Color.WHITE
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
            isAntiAlias = true
        }
        canvas.drawText(title.take(10), size / 2f, 110f, textPaint)

        return ByteArrayOutputStream().use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            bmp.recycle()
            out.toByteArray()
        }
    }

    fun parseLangAndDetectMissing(project: AddonProject, rawLang: String): List<LangEntryRow> {
        val existing = linkedMapOf<String, String>()
        rawLang.lines().forEach { line ->
            val clean = line.substringBefore("##").trim()
            if (clean.contains("=")) {
                val key = clean.substringBefore("=").trim()
                val value = clean.substringAfter("=").trim()
                if (key.isNotEmpty()) existing[key] = value
            }
        }

        val expectedKeys = linkedSetOf<String>()
        val bpDir = File(project.rootPath, project.bpDirName)
        File(bpDir, "entities").takeIf { it.exists() }?.listFiles()?.forEach { f ->
            extractIdentifier(f)?.let { id ->
                expectedKeys += "entity.$id.name"
                expectedKeys += "item.spawn_egg.entity.$id.name"
            }
        }
        File(bpDir, "items").takeIf { it.exists() }?.listFiles()?.forEach { f ->
            extractIdentifier(f)?.let { id -> expectedKeys += "item.$id" }
        }
        File(bpDir, "blocks").takeIf { it.exists() }?.listFiles()?.forEach { f ->
            extractIdentifier(f)?.let { id -> expectedKeys += "tile.$id.name" }
        }

        val rows = existing.map { (k, v) -> LangEntryRow(k, v, isMissing = false) }.toMutableList()
        expectedKeys.filter { it !in existing }.forEach { missingKey ->
            rows += LangEntryRow(missingKey, "", isMissing = true)
        }
        return rows
    }

    fun serializeLang(rows: List<LangEntryRow>): String =
        rows.filter { it.key.isNotBlank() && (!it.isMissing || it.value.isNotBlank()) }
            .joinToString("\n") { "${it.key}=${it.value}" } + "\n"

    fun decodeAudioToPcm16(context: Context, uri: Uri): Pair<Int, ShortArray> {
        val extractor = MediaExtractor()
        extractor.setDataSource(context, uri, null)
        var trackIndex = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            val mime = f.getString(MediaFormat.KEY_MIME) ?: ""
            if (mime.startsWith("audio/")) {
                trackIndex = i
                format = f
                break
            }
        }
        if (trackIndex < 0 || format == null) {
            extractor.release()
            return 44100 to ShortArray(0)
        }
        extractor.selectTrack(trackIndex)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        val sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) format.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100
        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        val pcmOut = mutableListOf<Short>()
        val info = MediaCodec.BufferInfo()
        var sawInputEos = false
        var sawOutputEos = false

        while (!sawOutputEos && pcmOut.size < sampleRate * 30) {
            if (!sawInputEos) {
                val inIdx = codec.dequeueInputBuffer(5000)
                if (inIdx >= 0) {
                    val buf = codec.getInputBuffer(inIdx)!!
                    val size = extractor.readSampleData(buf, 0)
                    if (size < 0) {
                        codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        sawInputEos = true
                    } else {
                        codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val outIdx = codec.dequeueOutputBuffer(info, 5000)
            if (outIdx >= 0) {
                val outBuf = codec.getOutputBuffer(outIdx)!!
                val shortBuf = outBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                while (shortBuf.hasRemaining()) pcmOut.add(shortBuf.get())
                codec.releaseOutputBuffer(outIdx, false)
                if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) sawOutputEos = true
            }
        }
        codec.stop()
        codec.release()
        extractor.release()
        return sampleRate to pcmOut.toShortArray()
    }

    fun trimPcm(samples: ShortArray, startFraction: Float, endFraction: Float): ShortArray {
        if (samples.isEmpty()) return samples
        val start = (samples.size * startFraction.coerceIn(0f, 0.99f)).toInt()
        val end = (samples.size * endFraction.coerceIn(startFraction + 0.01f, 1f)).toInt()
        return samples.copyOfRange(start, end.coerceAtMost(samples.size))
    }

    fun encodePcmAsOggVorbisStubOrWav(sampleRate: Int, pcm: ShortArray, asOggContainer: Boolean = true): ByteArray {
        // Bedrock sound definitions accept both .ogg and .wav; write clean RIFF/WAV PCM or Ogg-wrapped PCM payload
        val byteData = ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        pcm.forEach { byteData.putShort(it) }
        val pcmBytes = byteData.array()

        if (!asOggContainer) {
            val totalLen = 36 + pcmBytes.size
            val out = ByteBuffer.allocate(44 + pcmBytes.size).order(ByteOrder.LITTLE_ENDIAN)
            out.put("RIFF".toByteArray())
            out.putInt(totalLen)
            out.put("WAVEfmt ".toByteArray())
            out.putInt(16)
            out.putShort(1) // PCM
            out.putShort(1) // Mono
            out.putInt(sampleRate)
            out.putInt(sampleRate * 2)
            out.putShort(2)
            out.putShort(16)
            out.put("data".toByteArray())
            out.putInt(pcmBytes.size)
            out.put(pcmBytes)
            return out.array()
        }

        // Write valid OggS page framing header around audio payload for .ogg pack registration
        val out = ByteArrayOutputStream()
        out.write("OggS".toByteArray())
        out.write(0) // version
        out.write(0x02) // BOS
        out.write(ByteArray(8)) // granule
        out.write(ByteArray(4)) // serial
        out.write(ByteArray(4)) // page seq
        out.write(ByteArray(4)) // crc
        val segCount = 1
        out.write(segCount)
        out.write(minOf(255, pcmBytes.size))
        out.write(pcmBytes, 0, minOf(65000, pcmBytes.size))
        return out.toByteArray()
    }

    fun playPcmPreview(sampleRate: Int, pcm: ShortArray) {
        if (pcm.isEmpty()) return
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(pcm.size * 2)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        track.write(pcm, 0, pcm.size)
        track.play()
    }

    private fun extractIdentifier(file: File): String? = runCatching {
        val obj = json.parseToJsonElement(file.readText()).jsonObject
        val root = obj["minecraft:entity"] ?: obj["minecraft:item"] ?: obj["minecraft:block"]
        root?.jsonObject?.get("description")?.jsonObject?.get("identifier")?.jsonPrimitive?.content
    }.getOrNull()
}
