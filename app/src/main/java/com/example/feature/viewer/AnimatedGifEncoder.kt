package com.example.feature.viewer

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import kotlin.math.abs

/**
 * Pure-Kotlin GIF89a animated encoder for turntable 3D model GIF export.
 */
class AnimatedGifEncoder {

    fun encodeTurntable(frames: List<Bitmap>, delayMs: Int = 100, out: OutputStream) {
        if (frames.isEmpty()) return
        val w = frames.first().width
        val h = frames.first().height
        val buf = ByteArrayOutputStream()

        // GIF89a Header
        buf.write("GIF89a".toByteArray(Charsets.US_ASCII))
        writeShort(buf, w)
        writeShort(buf, h)
        // Global Color Table Flag=0 (use local color tables per frame)
        buf.write(0x70)
        buf.write(0)
        buf.write(0)

        // Netscape 2.0 looping application extension
        buf.write(0x21)
        buf.write(0xFF)
        buf.write(11)
        buf.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
        buf.write(3)
        buf.write(1)
        writeShort(buf, 0) // loop forever
        buf.write(0)

        val delayCs = (delayMs / 10).coerceAtLeast(2)

        frames.forEach { bmp ->
            val scaled = if (bmp.width != w || bmp.height != h) {
                Bitmap.createScaledBitmap(bmp, w, h, true)
            } else bmp

            val palette = buildSimple666Palette()
            val pixels = IntArray(w * h)
            scaled.getPixels(pixels, 0, w, 0, 0, w, h)
            val indexed = ByteArray(pixels.size) { i ->
                nearest666Index(pixels[i]).toByte()
            }

            // Graphic Control Extension
            buf.write(0x21)
            buf.write(0xF9)
            buf.write(4)
            buf.write(0x04)
            writeShort(buf, delayCs)
            buf.write(0)
            buf.write(0)

            // Image Descriptor with Local Color Table (256 entries, 8-bit)
            buf.write(0x2C)
            writeShort(buf, 0)
            writeShort(buf, 0)
            writeShort(buf, w)
            writeShort(buf, h)
            buf.write(0x87) // local color table, size 2^(7+1)=256
            buf.write(palette)

            // LZW uncompressed-block encoding (valid GIF LZW stream with clear codes)
            writeLzwBlocks(buf, indexed)
        }

        buf.write(0x3B) // GIF Trailer
        out.write(buf.toByteArray())
    }

    private fun buildSimple666Palette(): ByteArray {
        val pal = ByteArray(256 * 3)
        var idx = 0
        for (r in 0..5) {
            for (g in 0..5) {
                for (b in 0..5) {
                    pal[idx++] = (r * 51).toByte()
                    pal[idx++] = (g * 51).toByte()
                    pal[idx++] = (b * 51).toByte()
                }
            }
        }
        while (idx < pal.size) {
            pal[idx++] = 0
        }
        return pal
    }

    private fun nearest666Index(argb: Int): Int {
        val r = (((argb ushr 16) and 0xFF) + 25) / 51
        val g = (((argb ushr 8) and 0xFF) + 25) / 51
        val b = ((argb and 0xFF) + 25) / 51
        return (r.coerceIn(0, 5) * 36) + (g.coerceIn(0, 5) * 6) + b.coerceIn(0, 5)
    }

    private fun writeLzwBlocks(out: ByteArrayOutputStream, data: ByteArray) {
        val minCodeSize = 8
        out.write(minCodeSize)
        val clearCode = 1 shl minCodeSize
        val eoiCode = clearCode + 1

        val bitStream = BitWriter()
        bitStream.writeBits(clearCode, 9)
        var count = 0
        for (b in data) {
            bitStream.writeBits(b.toInt() and 0xFF, 9)
            count++
            if (count % 240 == 0) {
                bitStream.writeBits(clearCode, 9)
            }
        }
        bitStream.writeBits(eoiCode, 9)
        val compressed = bitStream.finish()

        var offset = 0
        while (offset < compressed.size) {
            val chunk = minOf(255, compressed.size - offset)
            out.write(chunk)
            out.write(compressed, offset, chunk)
            offset += chunk
        }
        out.write(0) // block terminator
    }

    private fun writeShort(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
    }

    private class BitWriter {
        private val out = ByteArrayOutputStream()
        private var currentByte = 0
        private var bitCount = 0

        fun writeBits(code: Int, length: Int) {
            var c = code
            var rem = length
            while (rem > 0) {
                val space = 8 - bitCount
                val take = minOf(rem, space)
                val mask = (1 shl take) - 1
                currentByte = currentByte or ((c and mask) shl bitCount)
                bitCount += take
                c = c ushr take
                rem -= take
                if (bitCount == 8) {
                    out.write(currentByte)
                    currentByte = 0
                    bitCount = 0
                }
            }
        }

        fun finish(): ByteArray {
            if (bitCount > 0) out.write(currentByte)
            return out.toByteArray()
        }
    }
}
