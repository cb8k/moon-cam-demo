package io.github.mooncam.app

import android.Manifest
import android.app.Activity
import android.app.Instrumentation
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.SystemClock
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/** Optional connected QA instrumentation: supply the licensed test image in androidTest/assets only. */
class MoonPoseIsolationProbe : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }
    override fun onStart() {
        val report = Bundle()
        val app = targetContext
        val connections = ArrayBlockingQueue<Messenger>(1)
        val outcomes = ArrayBlockingQueue<Message>(1)
        val listener = Messenger(Handler(Looper.getMainLooper()) { m ->
            outcomes.offer(Message.obtain(m)); true
        })
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                connections.offer(Messenger(binder))
            }
            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        var bound = false
        try {
            check(app.checkSelfPermission(Manifest.permission.INTERNET) == PackageManager.PERMISSION_GRANTED)
            bound = app.bindService(Intent().setClassName(app.packageName, "io.github.mooncam.app.MoonIsolatedPoseService"),
                connection, Context.BIND_AUTO_CREATE)
            check(bound)
            val remote = checkNotNull(connections.poll(15, TimeUnit.SECONDS))
            fun run(w: Int, h: Int, pixels: IntArray): FloatArray? {
                val stamp = SystemClock.elapsedRealtime()
                remote.send(Message.obtain(null, 1).apply {
                    replyTo = listener
                    data = Bundle().apply {
                        putLong("stamp", stamp)
                        putInt("width",w)
                        putInt("height",h)
                        putIntArray("argb",pixels)
                    }
                })
                val response = checkNotNull(outcomes.poll(15, TimeUnit.SECONDS))
                check(response.what == 2 && response.data.getLong("stamp") == stamp)
                check(response.data.getBoolean("healthy")) { "Service refused inference; inspect MoonIsolatedPose log" }
                return response.data.getFloatArray("points")
            }
            check(run(256,256,IntArray(256*256){ 0xff808080.toInt() }) == null) { "False detection on blank" }
            val source = checkNotNull(context.assets.open("sample_pose.jpg").use { BitmapFactory.decodeStream(it) })
            val scale = 256f / maxOf(source.width, source.height)
            val image = Bitmap.createScaledBitmap(source,(source.width*scale).roundToInt(),(source.height*scale).roundToInt(),true)
            val pixels = IntArray(image.width*image.height)
            image.getPixels(pixels,0,image.width,0,0,image.width,image.height)
            val landmarks = checkNotNull(run(image.width,image.height,pixels))
            check(landmarks.size == 99 && landmarks.all(Float::isFinite))
            check((0 until 33).count { landmarks[it*3+2] >= .45f } >= 15)
            if (image !== source) image.recycle()
            source.recycle()
            report.putString("stream", "PASS: INTERNET available to main app, isolated backend produced 33 landmarks, blank did not trigger.")
            finish(Activity.RESULT_OK,report)
        } catch (t: Throwable) {
            report.putString("stream", "FAIL: ${t.javaClass.simpleName}: ${t.message}")
            finish(Activity.RESULT_CANCELED,report)
        } finally {
            if (bound) app.unbindService(connection)
        }
    }
}
