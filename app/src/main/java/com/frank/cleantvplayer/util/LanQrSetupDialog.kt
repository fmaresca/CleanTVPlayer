package com.frank.cleantvplayer.util

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * Pure-Kotlin, zero-ZXing Byte-mode QR code renderer (ECC Level L, Versions 1..6)
 * paired with the explicit Start/Stop local-LAN [LanPasteServer].
 * Zero external libraries, zero network permissions beyond LAN socket.
 */
object LanQrSetupDialog {

    fun show(
        activity: Activity,
        title: String,
        fieldLabel: String,
        onValueReceived: (String) -> Unit
    ) {
        val statusTv = TextView(activity).apply {
            text = "Starting temporary LAN setup server..."
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(16, 12, 16, 8)
        }
        val urlTv = TextView(activity).apply {
            text = ""
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#D4AF37"))
            gravity = Gravity.CENTER
            setPadding(16, 4, 16, 12)
        }
        val qrView = ImageView(activity).apply {
            val sizePx = (220 * activity.resources.displayMetrics.density).toInt()
            layoutParams = LinearLayout.LayoutParams(sizePx, sizePx).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(24, 16, 24, 16)
            addView(statusTv)
            addView(urlTv)
            addView(qrView)
        }

        val server = LanPasteServer(fieldLabel = fieldLabel) { submitted ->
            activity.runOnUiThread {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    onValueReceived(submitted)
                    Toast.makeText(activity, "Received from phone!", Toast.LENGTH_SHORT).show()
                }
            }
        }

        val timeoutHandler = android.os.Handler(android.os.Looper.getMainLooper())
        var dlgRef: AlertDialog? = null
        val timeoutRunnable = Runnable {
            server.close()
            val d = dlgRef
            if (d != null && d.isShowing && !activity.isFinishing && !activity.isDestroyed) {
                runCatching { d.dismiss() }
            }
        }

        val dlg = AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(body)
            .setNegativeButton("Stop & Close") { _, _ ->
                timeoutHandler.removeCallbacks(timeoutRunnable)
                server.close()
            }
            .setOnDismissListener {
                timeoutHandler.removeCallbacks(timeoutRunnable)
                server.close()
            }
            .show()
        dlgRef = dlg

        val url = server.start()
        if (url == null) {
            server.close()
            statusTv.text = "Could not start LAN server. Check Wi-Fi / Ethernet connection."
            return
        }
        statusTv.text = "Scan QR or open on your phone (same Wi-Fi).\nStops automatically after send or close."
        urlTv.text = url
        runCatching { renderQrBitmap(url, 440) }.getOrNull()?.let { qrView.setImageBitmap(it) }

        // Lifecycle-safe 5-minute auto-stop on main Handler (fires even if Activity closes)
        timeoutHandler.postDelayed(timeoutRunnable, 5L * 60L * 1000L)
    }

    /**
     * Minimal pure-Kotlin QR Code generator (Byte mode, ECC Level L, Version 1–5).
     * Handles URLs up to 106 UTF-8 bytes cleanly with zero third-party dependencies.
     */
    internal fun renderQrBitmap(text: String, pixelSize: Int): Bitmap? {
        val dataBytes = text.toByteArray(Charsets.UTF_8)
        // Version table: (version, size, totalDataCodewords, ecCodewordsPerBlock)
        val specs = arrayOf(
            intArrayOf(1, 21, 19, 7),
            intArrayOf(2, 25, 34, 10),
            intArrayOf(3, 29, 55, 15),
            intArrayOf(4, 33, 80, 20),
            intArrayOf(5, 37, 108, 26)
        )
        val spec = specs.firstOrNull { dataBytes.size + 2 <= it[2] } ?: return null
        val ver = spec[0]
        val dim = spec[1]
        val dataCap = spec[2]
        val ecCount = spec[3]

        // 1. Build bit stream: Byte mode (0100) + 8-bit length + bytes + terminator + padding
        val bits = ArrayList<Boolean>(dataCap * 8)
        fun pushBits(value: Int, count: Int) {
            for (i in count - 1 downTo 0) bits.add(((value ushr i) and 1) != 0)
        }
        pushBits(0b0100, 4)
        pushBits(dataBytes.size, 8)
        for (b in dataBytes) pushBits(b.toInt() and 0xFF, 8)
        repeat(minOf(4, dataCap * 8 - bits.size)) { bits.add(false) }
        while (bits.size % 8 != 0) bits.add(false)
        val codewords = IntArray(dataCap)
        val byteLen = bits.size / 8
        for (i in 0 until byteLen) {
            var v = 0
            for (j in 0 until 8) v = (v shl 1) or if (bits[i * 8 + j]) 1 else 0
            codewords[i] = v
        }
        var padIdx = 0
        for (i in byteLen until dataCap) {
            codewords[i] = if (padIdx % 2 == 0) 0xEC else 0x11
            padIdx++
        }

        // 2. Reed-Solomon ECC over GF(256) (poly 0x11D)
        val ec = computeRsEcc(codewords, ecCount)
        val full = IntArray(dataCap + ecCount)
        System.arraycopy(codewords, 0, full, 0, dataCap)
        System.arraycopy(ec, 0, full, dataCap, ecCount)

        // 3. Matrix setup + function patterns
        val modules = Array(dim) { BooleanArray(dim) }
        val reserved = Array(dim) { BooleanArray(dim) }
        fun setMod(x: Int, y: Int, black: Boolean, isFunc: Boolean = true) {
            if (x in 0 until dim && y in 0 until dim) {
                modules[y][x] = black
                if (isFunc) reserved[y][x] = true
            }
        }
        fun drawFinder(cx: Int, cy: Int) {
            for (dy in -4..4) for (dx in -4..4) {
                val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                val black = dist != 2 && dist != 4
                setMod(cx + dx, cy + dy, black, true)
            }
        }
        drawFinder(3, 3)
        drawFinder(dim - 4, 3)
        drawFinder(3, dim - 4)
        for (i in 0 until dim) {
            setMod(i, 6, i % 2 == 0, true)
            setMod(6, i, i % 2 == 0, true)
        }
        if (ver >= 2) {
            val alignPos = dim - 7
            for (dy in -2..2) for (dx in -2..2) {
                val dist = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                setMod(alignPos + dx, alignPos + dy, dist != 1, true)
            }
        }
        setMod(8, dim - 8, true, true)
        // Reserve format info strips
        for (i in 0..8) {
            if (!reserved[8][i]) setMod(i, 8, false, true)
            if (!reserved[i][8]) setMod(8, i, false, true)
        }
        for (i in 0..7) {
            setMod(dim - 1 - i, 8, false, true)
            setMod(8, dim - 1 - i, false, true)
        }

        // 4. Zig-zag data placement with mask 0 ((x + y) % 2 == 0)
        var bitIdx = 0
        val totalBits = full.size * 8
        var up = true
        var right = dim - 1
        while (right >= 1) {
            if (right == 6) right--
            for (step in 0 until dim) {
                val y = if (up) dim - 1 - step else step
                for (j in 0..1) {
                    val x = right - j
                    if (!reserved[y][x]) {
                        val rawBit = if (bitIdx < totalBits) {
                            ((full[bitIdx ushr 3] ushr (7 - (bitIdx and 7))) and 1) != 0
                        } else false
                        bitIdx++
                        val masked = rawBit xor ((x + y) % 2 == 0)
                        modules[y][x] = masked
                    }
                }
            }
            up = !up
            right -= 2
        }

        // 5. Write precomputed format bits for ECC Level L (01) + Mask 0 (000) -> 0x77C4
        val fmt = 0x77C4
        for (i in 0..5) setMod(8, i, ((fmt ushr i) and 1) != 0, true)
        setMod(8, 7, ((fmt ushr 6) and 1) != 0, true)
        setMod(8, 8, ((fmt ushr 7) and 1) != 0, true)
        setMod(7, 8, ((fmt ushr 8) and 1) != 0, true)
        for (i in 9..14) setMod(14 - i, 8, ((fmt ushr i) and 1) != 0, true)
        for (i in 0..7) setMod(dim - 1 - i, 8, ((fmt ushr i) and 1) != 0, true)
        for (i in 8..14) setMod(8, dim - 15 + i, ((fmt ushr i) and 1) != 0, true)

        // 6. Render with 4-module quiet zone
        val quiet = 4
        val totalDim = dim + quiet * 2
        val scale = (pixelSize / totalDim).coerceAtLeast(1)
        val outPx = totalDim * scale
        val bmp = Bitmap.createBitmap(outPx, outPx, Bitmap.Config.RGB_565)
        bmp.eraseColor(Color.WHITE)
        for (y in 0 until dim) {
            for (x in 0 until dim) {
                if (modules[y][x]) {
                    val sx = (x + quiet) * scale
                    val sy = (y + quiet) * scale
                    for (py in sy until sy + scale) {
                        for (px in sx until sx + scale) {
                            bmp.setPixel(px, py, Color.BLACK)
                        }
                    }
                }
            }
        }
        return bmp
    }

    private fun gfMul(a: Int, b: Int): Int {
        var r = 0
        var x = a
        var y = b
        while (y != 0) {
            if ((y and 1) != 0) r = r xor x
            x = x shl 1
            if ((x and 0x100) != 0) x = x xor 0x11D
            y = y ushr 1
        }
        return r
    }

    private fun computeRsEcc(data: IntArray, degree: Int): IntArray {
        val gen = IntArray(degree)
        gen[degree - 1] = 1
        var root = 1
        for (i in 0 until degree) {
            for (j in 0 until degree) {
                gen[j] = gfMul(gen[j], root)
                if (j + 1 < degree) gen[j] = gen[j] xor gen[j + 1]
            }
            root = gfMul(root, 2)
        }
        val rem = IntArray(degree)
        for (b in data) {
            val factor = b xor rem[0]
            System.arraycopy(rem, 1, rem, 0, degree - 1)
            rem[degree - 1] = 0
            for (i in 0 until degree) {
                rem[i] = rem[i] xor gfMul(gen[i], factor)
            }
        }
        return rem
    }
}
