package go.visitor.uno

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.*
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.text.InputFilter
import android.text.InputType
import android.view.*
import android.view.animation.OvershootInterpolator
import android.webkit.WebView
import android.widget.*
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack

/** Hand-drawn style rounded box. */
fun puff(fill: Int, density: Float): Drawable = GradientDrawable().apply {
    setColor(fill); setStroke((2.5f * density).toInt(), Color.BLACK)
    val r = 18 * density
    cornerRadii = floatArrayOf(r, r, r * 1.3f, r * 1.1f, r * .9f, r, r * 1.2f, r * 1.2f)
}

/** Screens are laid out on the 1080x1920 grid of the sketches and scaled to the phone. */
class MainActivity : Activity() {
    private lateinit var root: FrameLayout
    private lateinit var page: FrameLayout
    private lateinit var font: Typeface
    private val prefs by lazy { getSharedPreferences("v", MODE_PRIVATE) }
    private var screen = "home"
    private var video: SurfaceViewRenderer? = null
    private var shown: VideoTrack? = null
    private var chatList: LinearLayout? = null
    private var chatPanel: View? = null
    private var dark = false
    private val ink get() = if (dark) Color.WHITE else Color.BLACK
    private val paper get() = if (dark) Color.parseColor("#141414") else Color.WHITE
    private val name get() = prefs.getString("name", null) ?: "Guest"
    private val pfps by lazy { assets.list("pfps")!!.filter { it.endsWith(".png") } }
    private val pfp get() = prefs.getString("pfp", null) ?: pfps.firstOrNull() ?: ""

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Room.app = applicationContext
        font = Typeface.createFromAsset(assets, "font.ttf")
        root = FrameLayout(this)
        setContentView(root)
        Room.onChange = { refresh() }
        Room.onChat = { line(it) }
        Room.onClosed = { toast(it); Room.close(); Room.code = ""; go("home") }
        root.addOnLayoutChangeListener { _, l, t, r, btm, ol, ot, or, ob -> if (r - l != or - ol || btm - t != ob - ot) root.post { fit() } }
        go(if (Room.code.isEmpty()) "home" else if (Room.isHost) "host" else "wait")
        if (b == null) intro()
    }

    private fun intro() {
        val web = WebView(this)
        web.loadUrl("file:///android_asset/intro.html")
        root.addView(web, -1, -1)
        web.postDelayed({ web.animate().alpha(0f).setDuration(300).withEndAction { root.removeView(web); web.destroy() }.start() }, 2200)
    }

    override fun onDestroy() {
        Room.onChange = {}; Room.onChat = {}; Room.onClosed = {}
        dropVideo()
        super.onDestroy()
    }

    // ---- building blocks ----
    private fun fit() {
        val s = minOf(root.width / 1080f, root.height / 1920f)
        if (s <= 0) return
        page.pivotX = 0f; page.pivotY = 0f; page.scaleX = s; page.scaleY = s
        page.translationX = (root.width - 1080 * s) / 2; page.translationY = (root.height - 1920 * s) / 2
    }

    private fun <T : View> put(v: T, x: Int, y: Int, w: Int = -2, h: Int = -2, into: FrameLayout = page): T {
        into.addView(v, FrameLayout.LayoutParams(w, h).apply { leftMargin = x; topMargin = y })
        return v
    }

    private fun art(n: String, x: Int, y: Int, w: Int, h: Int, colored: Boolean = false, into: FrameLayout = page, tap: (() -> Unit)? = null): ImageView {
        val v = ImageView(this)
        v.setImageBitmap(assets.open("art/$n.png").use { BitmapFactory.decodeStream(it) })
        v.scaleType = ImageView.ScaleType.FIT_XY
        if (dark && !colored) v.colorFilter = ColorMatrixColorFilter(floatArrayOf(
            -1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f))
        if (tap != null) squish(v, tap)
        return put(v, x, y, w, h, into)
    }

    private fun squish(v: View, tap: () -> Unit) = v.setOnClickListener {
        v.animate().scaleX(.88f).scaleY(.84f).setDuration(70).withEndAction {
            v.animate().scaleX(1f).scaleY(1f).setInterpolator(OvershootInterpolator(4f)).setDuration(200).withEndAction { tap() }.start()
        }.start()
    }

    private fun label(t: String, size: Int, color: Int = ink) = TextView(this).apply {
        text = t; typeface = font; setTextColor(color); includeFontPadding = false
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, size.toFloat())
    }

    private fun words(t: String, y: Int, size: Int, color: Int = ink) =
        put(label(t, size, color).apply { gravity = Gravity.CENTER; maxLines = 1 }, 0, y, 1080)

    private fun pill(t: String, fill: String, x: Int, y: Int, w: Int, h: Int, into: FrameLayout = page, tap: () -> Unit): TextView {
        val v = label(t, (h * .42f).toInt(), Color.BLACK)
        v.gravity = Gravity.CENTER; v.background = puff(Color.parseColor(fill), 3f); squish(v, tap)
        return put(v, x, y, w, h, into)
    }

    private fun face(file: String, x: Int, y: Int, size: Int, into: FrameLayout = page): ImageView {
        val v = ImageView(this)
        if (file in pfps) v.setImageBitmap(assets.open("pfps/$file").use { BitmapFactory.decodeStream(it) })
        v.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.LTGRAY) }
        v.clipToOutline = true; v.scaleType = ImageView.ScaleType.CENTER_CROP
        return put(v, x, y, size, size, into)
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    // ---- screens ----
    private fun go(to: String) {
        screen = to
        dropVideo()
        val mode = prefs.getInt("theme", 2)
        dark = mode == 1 || mode == 2 && resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        root.removeAllViews(); chatPanel = null; chatList = null
        root.setBackgroundColor(paper)
        page = FrameLayout(this)
        root.addView(page, FrameLayout.LayoutParams(1080, 1920))
        root.post { fit() }
        if (to != "home") art("back", 10, 10, 50, 72) { leave() }
        when (to) {
            "home" -> home()
            "settings" -> settings()
            "visit" -> visit()
            "wait" -> waiting()
            "host" -> hosting()
        }
        page.alpha = 0f; page.animate().alpha(1f).setDuration(180).start()
    }

    private fun home() {
        art("logo", 70, 150, 940, 740)
        art("visit", 295, 980, 520, 175) { go("visit") }
        art("host", 322, 1188, 493, 188) {
            Room.open(Room.newCode(), true, name, pfp); go("host")
        }
        words("v${BuildConfig.VERSION_NAME}", 1835, 50, Color.GRAY)
        art("gear", 960, 1810, 97, 97) { go("settings") }
    }

    private fun settings() {
        put(label("Settings", 56), 80, 15)
        put(View(this).apply { background = puff(Color.TRANSPARENT, 3f).also { if (dark) (it as GradientDrawable).setStroke(8, Color.WHITE) } }, 25, 130, 1030, 480)
        face(pfp, 70, 225, 190).setOnClickListener { picker() }
        pill("change", "#FFFFFF", 90, 430, 150, 55) { picker() }
        put(label("✎ $name", 100), 290, 270, 720).apply { maxLines = 1; setOnClickListener { rename() } }
        put(label("Theme", 48), 55, 700)
        listOf("Light", "Dark", "System").forEachIndexed { i, t ->
            pill(t, if (prefs.getInt("theme", 2) == i) "#B074FF" else "#FFFFFF", 60 + i * 325, 770, 290, 85) {
                prefs.edit().putInt("theme", i).apply(); go("settings")
            }
        }
        put(label("About\nVisitor 2026\nv${BuildConfig.VERSION_NAME}\nMIT Licensed", 44, Color.GRAY), 60, 940)
    }

    private fun rename() {
        val input = EditText(this).apply { setText(name); filters = arrayOf(InputFilter.LengthFilter(16)) }
        AlertDialog.Builder(this).setTitle("Your name").setView(input)
            .setPositiveButton("Save") { _, _ -> input.text.toString().trim().let { if (it.isNotEmpty()) prefs.edit().putString("name", it).apply() }; go("settings") }
            .setNegativeButton("Exit", null).show()
    }

    private fun sheet(): FrameLayout {
        val veil = FrameLayout(this).apply { setBackgroundColor(if (dark) 0xCC000000.toInt() else 0xCCFFFFFF.toInt()); isClickable = true }
        put(veil, 0, 0, 1080, 1920)
        return veil
    }

    private fun picker() {
        val veil = sheet()
        var chosen = pfp
        put(View(this).apply { background = puff(Color.WHITE, 3f) }, 80, 540, 920, 660, veil)
        val scroll = ScrollView(this)
        val grid = GridLayout(this).apply { columnCount = 3 }
        val cells = ArrayList<Pair<String, View>>()
        pfps.forEach { file ->
            val cell = FrameLayout(this)
            face(file, 25, 25, 220, cell)
            cells.add(file to cell)
            cell.alpha = if (file == chosen) 1f else .4f
            cell.setOnClickListener { chosen = file; cells.forEach { it.second.alpha = if (it.first == chosen) 1f else .4f } }
            grid.addView(cell, ViewGroup.LayoutParams(280, 270))
        }
        scroll.addView(grid)
        put(scroll, 120, 570, 840, 600, veil)
        pill("Exit", "#FFFFFF", 110, 1200, 430, 100, veil) { go("settings") }
        pill("Save", "#FFFFFF", 540, 1200, 430, 100, veil) { prefs.edit().putString("pfp", chosen).apply(); go("settings") }
    }

    private fun visit() {
        art("frame", 50, 370, 980, 1488)
        art("codebox", 250, 140, 540, 138)
        val input = put(EditText(this).apply {
            typeface = font; hint = "Enter CODE"; setTextColor(ink); setHintTextColor(Color.GRAY); background = null
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 62f)
            inputType = InputType.TYPE_CLASS_NUMBER; filters = arrayOf(InputFilter.LengthFilter(9))
        }, 285, 155, 480, 110)
        art("go", 398, 298, 252, 90, true) {
            val code = input.text.toString()
            if (code.length != 9) toast("The code has 9 digits.") else { Room.open(code, false, name, pfp); go("wait") }
        }
    }

    private fun chatButton() {
        art("chat", 662, 1605, 318, 175) { chat() }
        if (Room.unread > 0) pill("${Room.unread}", "#70EB24", 665, 1600, 75, 70) { chat() }
    }

    private fun rows(people: List<Person>, y: Int, kick: Boolean) {
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        people.forEachIndexed { i, p ->
            val row = FrameLayout(this)
            face(p.pfp, 0, 15, 90, row)
            put(label("${i + 1}. ${p.name}", 64), 110, 30, 600, -2, row).maxLines = 1
            if (kick) {
                art("bye", 710, 10, 130, 100, true, row) { farewell(p) }
            }
            put(View(this).apply { setBackgroundColor(Color.LTGRAY) }, 0, 122, 860, 4, row)
            list.addView(row, LinearLayout.LayoutParams(860, 130))
        }
        put(ScrollView(this).apply { addView(list) }, 110, y, 860, 1590 - y)
    }

    private fun waiting() {
        words(if (Room.hostName.isEmpty()) "knocking on the door..." else "waiting at", 160, 52, Color.GRAY)
        if (Room.hostName.isNotEmpty()) words("${Room.hostName}'s Place", 235, 108)
        art("frame", 50, 370, 980, 1488)
        if (Room.guests.size <= 1) words("Alone", 1070, 180, Color.GRAY)
        else {
            words("with", 450, 46)
            rows(Room.guests.values.filter { it.name != name || it.pfp != pfp }, 540, false)
        }
        chatButton()
        showVideo()
    }

    private fun hosting() {
        art("hostframe", 50, 95, 980, 1740)
        art("share", 285, 245, 495, 95)
        put(label(Room.code, 110, Color.GRAY), 215, 355)
        art("icons", 790, 365, 140, 63)
        put(View(this), 780, 340, 75, 110).setOnClickListener {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("code", Room.code)); toast("Code copied")
        }
        put(View(this), 860, 340, 90, 110).setOnClickListener {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Visit me on visitor. Code: ${Room.code}"), "Share code"))
        }
        if (Room.live) pill("End the show", "#E84A7A", 278, 505, 512, 93) { Room.stopShow() }
        else art("begin", 278, 505, 512, 93, true) { begin() }
        words(if (Room.live) "GUESTS\nWATCHIN'" else "GUESTS\nWAITIN'", 650, 54).maxLines = 2
        if (Room.guests.isEmpty()) words("Nobody yet !!!", 1180, 100, Color.GRAY) else rows(Room.guests.values.toList(), 800, true)
        chatButton()
    }

    private fun refresh() {
        if (screen != "wait" && screen != "host") return
        if (screen == "wait" && Room.track != null && shown === Room.track) return
        if (screen == "host" && chatPanel != null) return // don't wipe what is being typed
        if (screen == "wait" && chatPanel != null && Room.track == null && shown == null) return
        val open = chatPanel
        go(screen)
        if (open != null) chat()
    }

    private fun farewell(p: Person) {
        val veil = sheet()
        put(View(this).apply { background = puff(Color.WHITE, 3f) }, 225, 855, 660, 260, veil)
        put(label("Bid Farewell to -", 40, Color.BLACK), 260, 875, -2, -2, veil)
        put(label(p.name, 80, Color.BLACK), 285, 930, 580, -2, veil)
        pill("my bad ✕", "#FF6660", 290, 1030, 235, 60, veil) { go("host") }
        pill("with Pleasure ✓", "#70EB24", 575, 1035, 280, 60, veil) { Room.kick(p.id) }
    }

    // ---- video ----
    private fun showVideo() {
        val track = Room.track ?: return
        val view = SurfaceViewRenderer(this)
        view.init(Room.egl.eglBaseContext, null)
        view.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
        root.addView(view, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        track.addSink(view)
        video = view; shown = track
        val d = resources.displayMetrics.density
        val button = label("chat", (18 * d).toInt(), Color.BLACK).apply {
            background = puff(Color.WHITE, d); setPadding((16 * d).toInt(), (10 * d).toInt(), (16 * d).toInt(), (10 * d).toInt())
            alpha = .85f; setOnClickListener { chat() }
        }
        root.addView(button, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, (16 * d).toInt(), (24 * d).toInt()) })
    }

    private fun dropVideo() {
        video?.let { shown?.removeSink(it); it.release() }
        video = null; shown = null
    }

    // ---- chat ----
    private fun chat() {
        if (chatPanel != null) return
        Room.unread = 0
        val d = resources.displayMetrics.density
        fun dp(n: Int) = (n * d).toInt()
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = puff(paper, d); isClickable = true
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(list) }
        val input = EditText(this).apply { hint = "say something"; setTextColor(ink); setHintTextColor(Color.GRAY); typeface = font; maxLines = 3 }
        val row = LinearLayout(this)
        row.addView(input, LinearLayout.LayoutParams(0, -2, 1f))
        fun button(t: String, act: () -> Unit) = row.addView(label(t, dp(17), Color.BLACK).apply {
            background = puff(Color.parseColor("#B074FF"), d); setPadding(dp(12), dp(8), dp(12), dp(8)); setOnClickListener { act() }
        })
        button("send") { val t = input.text.toString(); input.setText(""); Room.say(t) }
        button("close") { chatPanel = null; chatList = null; root.removeView(panel); if (video == null) go(screen) }
        panel.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        panel.addView(row)
        root.addView(panel, FrameLayout.LayoutParams(-1, (root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels) * 6 / 10, Gravity.BOTTOM))
        panel.translationY = dp(500).toFloat()
        panel.animate().translationY(0f).setDuration(220).start()
        chatPanel = panel; chatList = list
        Room.chat.forEach { line(it) }
    }

    private fun line(m: Msg) {
        val list = chatList ?: return
        Room.unread = 0
        list.addView(label("${m.name}: ${m.text}", (17 * resources.displayMetrics.density).toInt()).apply { setPadding(8, 14, 8, 14) })
        (list.parent as ScrollView).let { s -> s.post { s.fullScroll(View.FOCUS_DOWN) } }
    }

    // ---- permissions and going live ----
    private fun begin() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED && !prefs.getBoolean("askedNotes", false)) {
            prefs.edit().putBoolean("askedNotes", true).apply()
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
            return
        }
        if (!Settings.canDrawOverlays(this) && ask("askedOverlay", "Floating ball", "Allow \"display over other apps\" to get the ball and rising chat.",
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))) return
        if (!getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted && ask("askedDnd", "Hide pop-ups",
                "Allow Do Not Disturb access so notifications don't pop up in your show.", Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))) return
        @Suppress("DEPRECATION")
        startActivityForResult(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), 2)
    }

    private fun ask(key: String, title: String, why: String, open: Intent): Boolean {
        if (prefs.getBoolean(key, false)) return false
        prefs.edit().putBoolean(key, true).apply()
        AlertDialog.Builder(this).setTitle(title).setMessage(why)
            .setPositiveButton("Allow") { _, _ -> startActivity(open) }
            .setNegativeButton("Skip") { _, _ -> begin() }.show()
        return true
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) { if (code == 1) begin() }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        if (code == 2 && result == RESULT_OK && data != null && Room.isHost && Room.code.isNotEmpty())
            startForegroundService(Intent(this, LiveService::class.java).putExtra("permission", data))
    }

    private fun leave() {
        if (screen == "host" || screen == "wait") AlertDialog.Builder(this).setTitle("Leave the room?")
            .setPositiveButton("Leave") { _, _ -> Room.close(); Room.code = ""; go("home") }
            .setNegativeButton("Stay", null).show()
        else go("home")
    }

    @SuppressLint("GestureBackNavigation")
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        @Suppress("DEPRECATION")
        if (screen == "home") super.onBackPressed() else leave()
    }
}
