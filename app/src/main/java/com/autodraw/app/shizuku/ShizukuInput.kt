package com.autodraw.app.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.PointF
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors

/** Kết nối tới Shizuku (hoặc Shizuku Next: cùng API) và gửi nét vẽ qua đó. */
object ShizukuInput {
    private const val REQUEST = 100
    private const val SERVICE_VERSION = 1

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()

    @Volatile
    private var remote: IInputService? = null
    private var args: Shizuku.UserServiceArgs? = null
    private var listening = false
    private var report: ((String) -> Unit)? = null

    val ready: Boolean get() = remote?.asBinder()?.pingBinder() == true

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            remote = IInputService.Stub.asInterface(binder)
            report?.invoke("Shizuku đã sẵn sàng")
        }

        override fun onServiceDisconnected(name: ComponentName) {
            remote = null
        }
    }

    /** Xin quyền (nếu chưa có) rồi mở dịch vụ. Gọi trên main thread. */
    fun connect(ctx: Context, onMessage: (String) -> Unit = {}) {
        report = onMessage
        if (args == null) {
            args = Shizuku.UserServiceArgs(ComponentName(ctx.packageName, InputUserService::class.java.name))
                .daemon(false)
                .processNameSuffix("input")
                .version(SERVICE_VERSION)
        }
        if (!listening) {
            listening = true
            Shizuku.addRequestPermissionResultListener { code, result ->
                if (code != REQUEST) return@addRequestPermissionResultListener
                if (result == PackageManager.PERMISSION_GRANTED) bind()
                else report?.invoke("Chưa được cấp quyền Shizuku: vẫn vẽ bằng Trợ năng")
            }
            // Shizuku được bật sau khi app đã mở thì tự kết nối.
            Shizuku.addBinderReceivedListener { if (granted()) bind() }
        }
        try {
            when {
                !Shizuku.pingBinder() -> onMessage("Shizuku chưa chạy: hãy mở Shizuku và bấm Khởi động")
                Shizuku.isPreV11() -> onMessage("Bản Shizuku quá cũ, hãy cập nhật")
                granted() -> bind()
                else -> Shizuku.requestPermission(REQUEST)
            }
        } catch (e: Throwable) {
            onMessage("Không kết nối được Shizuku: ${e.message}")
        }
    }

    private fun granted(): Boolean = try {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (e: Throwable) {
        false
    }

    private fun bind() {
        val a = args ?: return
        try {
            Shizuku.bindUserService(a, connection)
        } catch (e: Throwable) {
            report?.invoke("Không mở được dịch vụ Shizuku: ${e.message}")
        }
    }

    /** Vẽ một nét ở luồng nền; [done] chạy trên main thread. */
    fun gesture(points: List<PointF>, durationMs: Long, done: (Boolean) -> Unit) {
        val xy = FloatArray(points.size * 2)
        for (i in points.indices) {
            xy[2 * i] = points[i].x
            xy[2 * i + 1] = points[i].y
        }
        worker.execute {
            val ok = try {
                remote?.gesture(xy, durationMs) == true
            } catch (e: Throwable) {
                false
            }
            main.post { done(ok) }
        }
    }

    /** Ngắt nét đang vẽ (khi bấm Dừng). */
    fun cancel() {
        try {
            remote?.cancel()
        } catch (_: Throwable) {
        }
    }
}
