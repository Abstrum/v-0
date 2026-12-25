package go.visitor.uno

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.*
import android.view.animation.OvershootInterpolator
import android.widget.*
import kotlin.math.abs

/** Keeps the capture alive and draws the floating ball, quick chat and rising messages. */
class LiveService : Service() {
    private val wm by lazy { getSystemService(WindowManager::class.java) }
    private val notes by lazy { getSystemService(NotificationManager::class.java) }
    private val views = ArrayList<View>()
    private var floats: LinearLayout? = null
    private var menu: View? = null
    private var oldFilter = 0

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        notes.createNotificationChannel(NotificationChannel("live", "Live show", NotificationManager.IMPORTANCE_LOW))
        val back = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val note = Notification.Builder(this, "live").setSmallIcon(R.drawable.icon).setContentTitle("Your show is live").setContentIntent(back).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(1, note)
        @Suppress("DEPRECATION") val permission = intent?.getParcelableExtra<Intent>("permission")
        if (permission == null) { stopSelf(); return START_NOT_STICKY }
        Room.startShow(permission)
        if (notes.isNotificationPolicyAccessGranted) {
            oldFilter = notes.currentInterruptionFilter
            notes.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        }
        if (Settings.canDrawOverlays(this)) overlay()
        return START_NOT_STICKY
    }

    private fun window(v: View, gravity: Int, x: Int, y: Int, flags: Int): WindowManager.LayoutParams {
        val p = WindowManager.LayoutParams(-2, -2, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, flags, PixelFormat.TRANSLUCENT)
        p.gravity = gravity; p.x = x; p.y = y
        wm.addView(v, p); views.add(v)
        return p
    }

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    private fun overlay() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; minimumWidth = dp(220) }
        floats = box
        val pass = window(box, Gravity.BOTTOM or Gravity.START, dp(8), dp(90),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        pass.alpha = 0.8f
        wm.updateViewLayout(box, pass)

        val ball = bubble("v", "#B074FF").apply { textSize = 24f; minWidth = dp(54); minHeight = dp(54) }
        val p = window(ball, Gravity.TOP or Gravity.START, 0, dp(200), WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0; var moved = false
        ball.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = p.x; oy = p.y; moved = false }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(e.rawX - sx) + abs(e.rawY - sy) > dp(8)) moved = true
                    if (moved) { p.x = ox + (e.rawX - sx).toInt(); p.y = oy + (e.rawY - sy).toInt(); wm.updateViewLayout(ball, p) }
                }
                MotionEvent.ACTION_UP -> if (!moved) toggle(p.x, p.y + dp(62))
            }
            true
        }
        Room.overlayChat = { rise(it) }
    }

    private fun bubble(label: String, color: String) = TextView(this).apply {
        text = label; typeface = android.graphics.Typeface.createFromAsset(assets, "font.ttf")
        textSize = 15f; gravity = Gravity.CENTER; setTextColor(Color.BLACK)
        setPadding(dp(14), dp(8), dp(14), dp(8))
        background = puff(Color.parseColor(color), resources.displayMetrics.density)
    }

    private fun remove(v: View?) { if (v != null && views.remove(v)) wm.removeView(v) }

    private fun toggle(x: Int, y: Int) {
        if (menu != null) { remove(menu); menu = null; return }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun item(label: String, color: String, act: () -> Unit) = list.addView(bubble(label, color).apply {
            setOnClickListener { toggle(0, 0); act() }
        })
        item("open visitor", "#FFFFFF") { startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        item("quick chat", "#70EB24") { quickChat() }
        item("end stream", "#E84A7A") { Room.stopShow() }
        window(list, Gravity.TOP or Gravity.START, x, y, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        list.scaleY = 0f; list.pivotY = 0f
        list.animate().scaleY(1f).setInterpolator(OvershootInterpolator()).setDuration(220).start()
        menu = list
    }

    private fun quickChat() {
        val row = LinearLayout(this)
        val input = EditText(this).apply {
            hint = "say something"; setTextColor(Color.BLACK); setHintTextColor(Color.GRAY); minWidth = dp(200); maxWidth = dp(200)
            background = puff(Color.WHITE, resources.displayMetrics.density); setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        row.addView(input)
        row.addView(bubble("send", "#B074FF").apply { setOnClickListener { Room.say(input.text.toString()); remove(row) } })
        row.addView(bubble("x", "#FF6660").apply { setOnClickListener { remove(row) } })
        window(row, Gravity.CENTER, 0, 0, WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
        input.requestFocus()
    }

    private fun rise(m: Msg) {
        val box = floats ?: return
        if (box.childCount >= 5) box.removeViewAt(0)
        val v = bubble("${m.name}: ${m.text}", "#FFFFFF").apply { maxWidth = dp(220); maxLines = 3 }
        box.addView(v, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
        v.translationY = dp(40).toFloat(); v.alpha = 0f
        v.animate().translationY(0f).alpha(1f).setDuration(250).withEndAction {
            v.animate().translationY(-dp(60).toFloat()).alpha(0f).setStartDelay(3500).setDuration(700)
                .withEndAction { box.removeView(v) }.start()
        }.start()
    }

    override fun onDestroy() {
        Room.overlayChat = {}
        views.toList().forEach { remove(it) }
        if (oldFilter != 0) notes.setInterruptionFilter(oldFilter)
        super.onDestroy()
    }
}
