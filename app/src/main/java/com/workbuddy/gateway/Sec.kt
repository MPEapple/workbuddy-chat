package com.workbuddy.gateway

import android.content.Context
import android.content.pm.PackageManager
import android.os.Debug
import android.util.Log
import java.io.File
import java.security.MessageDigest

/**
 * 轻加固的运行时校验：签名完整性 + 调试/注入检测。
 *
 * 签名不符说明包被改过（重新打包必然换证书），直接结束进程；
 * 调试器、frida、xposed 只记录并降级，避免误杀正常用户。
 */
object Sec {

    private const val TAG = "W2API-Sec"

    /** 仓库里那把正式证书的 SHA-256，改包换签就对不上 */
    private const val CERT_SHA256 =
        "bc7e539931106ee83f1f972f51177fda0de53cf6d4cf8d073ed150a9f1da9898"

    fun install(context: Context) {
        if (!signatureMatches(context)) {
            Log.e(TAG, "签名校验不通过，终止进程")
            val pid = android.os.Process.myPid()
            android.os.Process.killProcess(pid)
            kotlin.system.exitProcess(7)
        }
        if (debuggerAttached() || injected()) {
            Log.w(TAG, "检测到调试或注入环境，降级运行")
        }
    }

    private fun signatureMatches(context: Context): Boolean = try {
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
        @Suppress("DEPRECATION")
        val signatures = info.signatures
        if (signatures.isNullOrEmpty()) {
            false
        } else {
            val digest = MessageDigest.getInstance("SHA-256").digest(signatures[0].toByteArray())
            val hex = buildString {
                digest.forEach { byte ->
                    val v = byte.toInt() and 0xFF
                    if (v < 16) append('0')
                    append(Integer.toHexString(v))
                }
            }
            hex.equals(CERT_SHA256, ignoreCase = true)
        }
    } catch (e: Exception) {
        false
    }

    private fun debuggerAttached(): Boolean {
        if (Debug.isDebuggerConnected() || Debug.waitingForDebugger()) return true
        return runCatching {
            File("/proc/self/status").readLines().any { line ->
                line.startsWith("TracerPid:") && line.substringAfter(':').trim() != "0"
            }
        }.getOrDefault(false)
    }

    private fun injected(): Boolean = runCatching {
        File("/proc/self/maps").readLines().any { line ->
            val lower = line.lowercase()
            lower.contains("frida") || lower.contains("gum-js-loop") ||
                lower.contains("xposed") || lower.contains("libsubstrate")
        }
    }.getOrDefault(false)
}
