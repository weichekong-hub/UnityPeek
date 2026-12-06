package dev.unitypeek.core.unity

import android.graphics.Bitmap
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Unity `TextureFormat` 枚举（依据 Unity 官方纹理格式编号表）。
 * 注意：这些编号是"序列化格式 ID"，与 GraphicsFormat 不同，不要混用。
 */
object TextureFormat {
    const val ALPHA8 = 1
    const val ARGB4444 = 2
    const val RGB24 = 3
    const val RGBA32 = 4
    const val ARGB32 = 5
    const val RGB565 = 7
    const val R16 = 9
    const val DXT1 = 10
    const val DXT5 = 12
    const val RGBA4444 = 13
    const val BGRA32 = 14
    const val RHalf = 15
    const val RGHalf = 16
    const val RGBAHalf = 17
    const val RFloat = 18
    const val RGFloat = 19
    const val RGBAFloat = 20
    const val BC6H = 24
    const val BC7 = 25
    const val BC4 = 26
    const val BC5 = 27
    const val DXT1Crunched = 28
    const val DXT5Crunched = 29
    const val ETC_RGB4 = 34
    const val ETC2_RGB = 45
    const val ETC2_RGBA1 = 46
    const val ETC2_RGBA8 = 47
    const val ASTC_RGB_4x4 = 48
    const val ASTC_RGBA_4x4 = 54
    const val RG16 = 62
    const val R8 = 63

    private val NAMES = mapOf(
        ALPHA8 to "Alpha8",
        ARGB4444 to "ARGB4444",
        RGB24 to "RGB24",
        RGBA32 to "RGBA32",
        ARGB32 to "ARGB32",
        RGB565 to "RGB565",
        R16 to "R16",
        DXT1 to "DXT1",
        DXT5 to "DXT5",
        RGBA4444 to "RGBA4444",
        BGRA32 to "BGRA32",
        RHalf to "RHalf",
        RGHalf to "RGHalf",
        RGBAHalf to "RGBAHalf",
        RFloat to "RFloat",
        RGFloat to "RGFloat",
        RGBAFloat to "RGBAFloat",
        BC6H to "BC6H",
        BC7 to "BC7",
        BC4 to "BC4",
        BC5 to "BC5",
        DXT1Crunched to "DXT1 Crunched",
        DXT5Crunched to "DXT5 Crunched",
        ETC_RGB4 to "ETC_RGB4",
        ETC2_RGB to "ETC2_RGB",
        ETC2_RGBA1 to "ETC2_RGBA1",
        ETC2_RGBA8 to "ETC2_RGBA8",
        ASTC_RGB_4x4 to "ASTC_RGB_4x4",
        49 to "ASTC_RGB_5x5", 50 to "ASTC_RGB_6x6", 51 to "ASTC_RGB_8x8",
        52 to "ASTC_RGB_10x10", 53 to "ASTC_RGB_12x12",
        ASTC_RGBA_4x4 to "ASTC_RGBA_4x4",
        55 to "ASTC_RGBA_5x5", 56 to "ASTC_RGBA_6x6", 57 to "ASTC_RGBA_8x8",
        58 to "ASTC_RGBA_10x10", 59 to "ASTC_RGBA_12x12",
        RG16 to "RG16",
        R8 to "R8",
    )

    fun name(format: Int): String = NAMES[format] ?: "Format#$format"

    /** 该格式是否可由本工具直接解码成位图 */
    fun isDecodable(format: Int): Boolean = when (format) {
        ALPHA8, RGB24, RGBA32, ARGB32, BGRA32, RGB565, RGBA4444, R8,
        DXT1, DXT5, DXT1Crunched, DXT5Crunched -> true
        else -> false
    }
}

/**
 * 纹理解码器。
 *
 * 只实现"纯软件可解"的格式，保证在手机上无需 GPU 也能预览；
 * ETC/ASTC/PVRTC/BC7 这类块压缩需要专用解码器，这里明确返回 null，
 * 让上层提示用户导出原始数据，而不是给出错误图像。
 */
object TextureDecoder {

    fun formatName(format: Int): String = TextureFormat.name(format)

    fun isDecodable(format: Int): Boolean = TextureFormat.isDecodable(format)

    fun toBitmap(format: Int, width: Int, height: Int, pixels: ByteArray): Bitmap? {
        if (width <= 0 || height <= 0) return null
        if (width.toLong() * height.toLong() > 64L * 1024 * 1024) return null
        val expected = width * height

        return when (format) {
            TextureFormat.RGBA32 -> buildBitmap(width, height, IntArray(expected) { i ->
                val o = i * 4
                if (o + 3 >= pixels.size) 0 else {
                    val r = pixels[o].toInt() and 0xFF
                    val g = pixels[o + 1].toInt() and 0xFF
                    val b = pixels[o + 2].toInt() and 0xFF
                    val a = pixels[o + 3].toInt() and 0xFF
                    argb(a, r, g, b)
                }
            })

            TextureFormat.BGRA32 -> buildBitmap(width, height, IntArray(expected) { i ->
                val o = i * 4
                if (o + 3 >= pixels.size) 0 else {
                    val b = pixels[o].toInt() and 0xFF
                    val g = pixels[o + 1].toInt() and 0xFF
                    val r = pixels[o + 2].toInt() and 0xFF
                    val a = pixels[o + 3].toInt() and 0xFF
                    argb(a, r, g, b)
                }
            })

            TextureFormat.ARGB32 -> buildBitmap(width, height, IntArray(expected) { i ->
                val o = i * 4
                if (o + 3 >= pixels.size) 0 else {
                    val a = pixels[o].toInt() and 0xFF
                    val r = pixels[o + 1].toInt() and 0xFF
                    val g = pixels[o + 2].toInt() and 0xFF
                    val b = pixels[o + 3].toInt() and 0xFF
                    argb(a, r, g, b)
                }
            })

            TextureFormat.RGB24 -> buildBitmap(width, height, IntArray(expected) { i ->
                val o = i * 3
                if (o + 2 >= pixels.size) 0 else {
                    val r = pixels[o].toInt() and 0xFF
                    val g = pixels[o + 1].toInt() and 0xFF
                    val b = pixels[o + 2].toInt() and 0xFF
                    argb(255, r, g, b)
                }
            })

            TextureFormat.ALPHA8 -> buildBitmap(width, height, IntArray(expected) { i ->
                val a = if (i < pixels.size) pixels[i].toInt() and 0xFF else 0
                argb(a, 255, 255, 255)
            })

            TextureFormat.R8 -> buildBitmap(width, height, IntArray(expected) { i ->
                val v = if (i < pixels.size) pixels[i].toInt() and 0xFF else 0
                argb(255, v, v, v)
            })

            TextureFormat.RGB565 -> buildBitmap(width, height, IntArray(expected) { i ->
                val o = i * 2
                if (o + 1 >= pixels.size) 0 else {
                    val v = (pixels[o].toInt() and 0xFF) or ((pixels[o + 1].toInt() and 0xFF) shl 8)
                    argb(255, expand5((v shr 11) and 0x1F), expand6((v shr 5) and 0x3F), expand5(v and 0x1F))
                }
            })

            TextureFormat.RGBA4444 -> buildBitmap(width, height, IntArray(expected) { i ->
                val o = i * 2
                if (o + 1 >= pixels.size) 0 else {
                    val v = (pixels[o].toInt() and 0xFF) or ((pixels[o + 1].toInt() and 0xFF) shl 8)
                    argb(
                        ((v and 0xF) * 17),
                        (((v shr 12) and 0xF) * 17),
                        (((v shr 8) and 0xF) * 17),
                        (((v shr 4) and 0xF) * 17),
                    )
                }
            })

            TextureFormat.DXT1, TextureFormat.DXT1Crunched ->
                decodeDxt(width, height, pixels, alpha = false)

            TextureFormat.DXT5, TextureFormat.DXT5Crunched ->
                decodeDxt(width, height, pixels, alpha = true)

            else -> null
        }
    }

    private fun argb(a: Int, r: Int, g: Int, b: Int): Int =
        ((a and 0xFF) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    private fun expand5(v: Int): Int = (v shl 3) or (v shr 2)

    private fun expand6(v: Int): Int = (v shl 2) or (v shr 4)

    private fun buildBitmap(width: Int, height: Int, argb: IntArray): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.setPixels(argb, 0, width, 0, 0, width, height)
        return bmp
    }

    /**
     * DXT1 / DXT5（BC1 / BC3）软件解码。
     *
     * 布局：每个 4x4 块
     *   DXT1: color0(u16) color1(u16) indices(u32)              = 8 字节
     *   DXT5: alpha0(u8) alpha1(u8) alphaIdx(6 bytes) + 上面的 8 字节 = 16 字节
     */
    fun decodeDxt(width: Int, height: Int, src: ByteArray, alpha: Boolean): Bitmap? {
        val blockBytes = if (alpha) 16 else 8
        val bw = (width + 3) / 4
        val bh = (height + 3) / 4
        if (src.size < bw * bh * blockBytes) return null

        val pixels = IntArray(width * height)
        val buf = ByteBuffer.wrap(src).order(ByteOrder.LITTLE_ENDIAN)
        val colors = IntArray(4)
        var srcIndex = 0

        for (by in 0 until bh) {
            for (bx in 0 until bw) {
                var alphaPalette: IntArray? = null
                var alphaBits = 0L

                if (alpha) {
                    // BC3 alpha 块
                    val a0 = src[srcIndex].toInt() and 0xFF
                    val a1 = src[srcIndex + 1].toInt() and 0xFF
                    val pal = IntArray(8)
                    pal[0] = a0
                    pal[1] = a1
                    if (a0 > a1) {
                        for (i in 2..7) pal[i] = ((8 - i) * a0 + (i - 1) * a1) / 7
                    } else {
                        for (i in 2..5) pal[i] = ((6 - i) * a0 + (i - 1) * a1) / 5
                        pal[6] = 0
                        pal[7] = 255
                    }
                    for (i in 0 until 6) {
                        alphaBits = alphaBits or ((src[srcIndex + 2 + i].toLong() and 0xFF) shl (8 * i))
                    }
                    alphaPalette = pal
                    srcIndex += 8
                }

                // 颜色块
                val c0 = buf.getShort(srcIndex).toInt() and 0xFFFF
                val c1 = buf.getShort(srcIndex + 2).toInt() and 0xFFFF
                val indices = buf.getInt(srcIndex + 4)
                srcIndex += 8

                colors[0] = argb(255, expand5((c0 shr 11) and 0x1F), expand6((c0 shr 5) and 0x3F), expand5(c0 and 0x1F))
                colors[1] = argb(255, expand5((c1 shr 11) and 0x1F), expand6((c1 shr 5) and 0x3F), expand5(c1 and 0x1F))

                val fourColor = alpha || c0 > c1
                if (fourColor) {
                    colors[2] = blend(colors[0], colors[1], 2, 1, 3)
                    colors[3] = blend(colors[0], colors[1], 1, 2, 3)
                } else {
                    // 三色模式：index 3 为透明黑
                    colors[2] = blend(colors[0], colors[1], 1, 1, 2)
                    colors[3] = 0x00000000
                }

                for (py in 0 until 4) {
                    for (px in 0 until 4) {
                        val x = bx * 4 + px
                        val y = by * 4 + py
                        if (x >= width || y >= height) continue
                        val bitIndex = py * 4 + px
                        val colorIdx = (indices shr (2 * bitIndex)) and 0x3
                        var color = colors[colorIdx]
                        if (alphaPalette != null) {
                            val ai = ((alphaBits shr (3 * bitIndex)) and 0x7).toInt()
                            val a = alphaPalette[ai]
                            color = (a shl 24) or (color and 0x00FFFFFF)
                        }
                        pixels[y * width + x] = color
                    }
                }
            }
        }
        return buildBitmap(width, height, pixels)
    }

    private fun blend(c0: Int, c1: Int, w0: Int, w1: Int, div: Int): Int {
        val r = (((c0 shr 16) and 0xFF) * w0 + ((c1 shr 16) and 0xFF) * w1) / div
        val g = (((c0 shr 8) and 0xFF) * w0 + ((c1 shr 8) and 0xFF) * w1) / div
        val b = ((c0 and 0xFF) * w0 + (c1 and 0xFF) * w1) / div
        return argb(255, r, g, b)
    }
}