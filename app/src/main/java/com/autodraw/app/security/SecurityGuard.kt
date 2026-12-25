package com.autodraw.app.security

import android.app.Activity
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import android.os.Debug
import java.security.MessageDigest

/**
 * Kiểm tra app đang chạy có đúng là bản đã ký bằng khoá phát hành chính thức hay không,
 * và có đang bị gắn debugger để can thiệp lúc chạy hay không.
 *
 * Mục đích: nếu ai đó dùng Apktool hay công cụ tương tự để sửa mã rồi đóng gói, ký lại
 * bằng khoá khác, chữ ký của bản đó sẽ khác chữ ký gốc và app tự dừng thay vì chạy tiếp.
 *
 * Chủ động KHÔNG kiểm tra thiết bị có root hay không: app này dùng Shizuku, vốn cần bật gỡ lỗi
 * USB/không dây hoặc root để hoạt động, nên chặn theo root sẽ chặn luôn người dùng hợp lệ.
 *
 * Bản build kiểu "debug" (android:debuggable="true", ví dụ lúc tự build để thử trên máy mình)
 * được bỏ qua kiểm tra chữ ký để không tự khoá máy của người đang phát triển; việc kiểm tra
 * chỉ thật sự có tác dụng trên bản "release" được CI ký bằng khoá cố định.
 */
object SecurityGuard {

    // SHA-256 của CHỨNG CHỈ (certificate) dùng ký bản release, viết thường, không dấu hai chấm.
    // Đây là phần công khai, không phải khoá riêng tư, nên để thẳng trong mã nguồn không sao.
    // Sinh ra từ release.keystore đi kèm hướng dẫn; nếu sau này đổi sang khoá ký khác thì phải
    // tính lại giá trị này (lệnh: keytool -list -v -keystore release.keystore -alias autodraw).
    private const val EXPECTED_CERT_SHA256 =
        "e5ccbf3eba4740c956c2b3a5c110ac920764d7cb7a09fc0fb2cb7a2da5c0b805"

    /** true nếu app được phép chạy tiếp; false nếu phát hiện chữ ký lạ hoặc debugger đang gắn vào. */
    fun verify(activity: Activity): Boolean {
        if (isDebuggableBuild(activity)) return true
        return signatureOk(activity) && !Debug.isDebuggerConnected()
    }

    private fun isDebuggableBuild(context: Context): Boolean =
        (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

    private fun signatureOk(context: Context): Boolean = try {
        currentCertHashes(context).any { it.equals(EXPECTED_CERT_SHA256, ignoreCase = true) }
    } catch (_: Exception) {
        // Đọc chữ ký thất bại thì coi như không an toàn, thà chặn nhầm còn hơn bỏ lọt.
        false
    }

    private fun currentCertHashes(context: Context): List<String> {
        val pm = context.packageManager
        val pkg = context.packageName
        val sigs: Array<Signature> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
            val signingInfo = info.signingInfo
            when {
                signingInfo == null -> emptyArray()
                signingInfo.hasMultipleSigners() -> signingInfo.apkContentsSigners
                else -> signingInfo.signingCertificateHistory ?: emptyArray()
            }
        } else {
            @Suppress("DEPRECATION")
            val info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES)
            @Suppress("DEPRECATION")
            info.signatures ?: emptyArray()
        }
        val md = MessageDigest.getInstance("SHA-256")
        return sigs.map { sig ->
            md.reset()
            md.digest(sig.toByteArray()).joinToString("") { b -> "%02x".format(b) }
        }
    }
}
