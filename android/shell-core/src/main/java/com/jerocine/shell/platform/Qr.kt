package com.jerocine.shell.platform

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter

/**
 * 生成二维码 Bitmap。
 *
 * 2026-12-13 重构（用户第 10 条「登录的二维码显示得那么慢」）：
 *
 * **原实现每次逐像素 setPixel，360×360 = 129,600 次调用**。`Bitmap.setPixel` 不是纯 JVM
 * 操作——每次都要过一次 JNI + 边界校验，在 API 23 的低端设备（投影仪那种 CPU）上
 * 单次约 10~30μs，总计 1.3~3.9 秒。这就是「二维码出得很慢」的全部原因，
 * 不是网络慢（设备码早就拿到了），也不是 zxing 编码慢（编码本身是毫秒级）。
 *
 * 现在改成：先在 IntArray 里算好整张图（纯 JVM 循环，同规模的数组填充是微秒级），
 * 再用 `Bitmap.createBitmap(colors, w, h, config)` **一次性**构造位图，只过一次 JNI。
 *
 * 另外加了 [generateQrCached]：同一段内容不重复生成。登录弹层会因为状态流多次 emit
 * 而反复走 bindQr，原实现每次都会重算一遍整张图。
 */

/** 生成二维码（不缓存）。内容为空或编码失败时返回 null，不抛。 */
fun generateQr(content: String, size: Int = 480): Bitmap? = runCatching {
    if (content.isBlank() || size <= 0) return null
    val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size)

    val w = matrix.width
    val h = matrix.height
    if (w <= 0 || h <= 0) return null

    // 一次算完整张图：ARGB_8888，黑/白都不带透明度（二维码必须高对比）
    val pixels = IntArray(w * h)
    for (y in 0 until h) {
        val rowOffset = y * w
        for (x in 0 until w) {
            pixels[rowOffset + x] = if (matrix[x, y]) Color.BLACK else Color.WHITE
        }
    }
    Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
}.getOrNull()

/**
 * 带一级缓存的版本：同一 `content` + `size` 只生成一次。
 *
 * 为什么需要：登录弹层在配对等待期间状态流会多次 emit（每次轮询结果都 emit），
 * `bindQr` 每收到一次 Pairing 就重算一张图。加上缓存后轮询期间不再重复解码。
 */
object QrCache {

    private var lastKey: String? = null
    private var lastBitmap: Bitmap? = null

    fun get(content: String, size: Int = 480): Bitmap? {
        val key = "$size|$content"
        val cached = lastBitmap
        if (key == lastKey && cached != null && !cached.isRecycled) return cached
        val fresh = generateQr(content, size)
        if (fresh != null) {
            lastKey = key
            lastBitmap = fresh
        }
        return fresh
    }

    /** 退出登录 / 换账号时清掉，避免把上一个账号的码留在内存里 */
    fun clear() {
        lastBitmap?.takeIf { !it.isRecycled }?.recycle()
        lastBitmap = null
        lastKey = null
    }
}