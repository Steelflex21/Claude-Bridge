package com.claudebridge

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/** Body reading that NanoHTTPD leaves to us. */
object Http {
    fun readExactly(ins: InputStream, len: Int): ByteArray {
        val buf = ByteArray(len)
        var read = 0
        while (read < len) {
            val r = ins.read(buf, read, len - read)
            if (r < 0) throw IOException("Request ended early")
            read += r
        }
        return buf
    }

    private fun line(ins: InputStream): String {
        val sb = StringBuilder()
        while (true) {
            val c = ins.read()
            if (c < 0) throw IOException("Request ended early")
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            if (sb.length > 8192) throw IOException("Bad chunk")
            sb.append(c.toChar())
        }
    }

    fun readChunked(ins: InputStream, max: Int): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val n = line(ins).substringBefore(';').trim().toIntOrNull(16) ?: throw IOException("Bad chunk")
            if (n < 0 || n > max - out.size()) throw IOException("Request too large")
            if (n == 0) {
                while (line(ins).isNotEmpty()) Unit
                return out.toByteArray()
            }
            out.write(readExactly(ins, n))
            line(ins)
        }
    }
}
