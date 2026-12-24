package com.novex.jarvis

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.net.Uri
import android.os.Bundle
import android.os.Message
import android.webkit.*
import android.app.KeyguardManager
import android.content.DialogInterface
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

const val HOME = "https://navedpathan7456-dotcom.github.io/Novex-jarvis/"
const val HOST = "navedpathan7456-dotcom.github.io"

class MainActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var bridge: PhoneBridge
    private var fileCb: ValueCallback<Array<Uri>>? = null

    // ---- Face lock: the app stays hidden until the phone's own face / biometric check passes ----
    private lateinit var root: FrameLayout
    private lateinit var lockView: LinearLayout
    private var locked = false
    private var authing = false
    private var pausedAt = 0L
    private fun faceLockOn() = getSharedPreferences("novex", Context.MODE_PRIVATE).getBoolean("face_lock", true)

    private fun buildLock(): LinearLayout {
        val l = LinearLayout(this)
        l.orientation = LinearLayout.VERTICAL
        l.gravity = Gravity.CENTER
        l.setBackgroundColor(Color.parseColor("#05080f"))
        l.setPadding(56, 56, 56, 56)
        l.isClickable = true
        fun tv(t: String, sp: Float, c: String) = TextView(this).apply { text = t; textSize = sp; setTextColor(Color.parseColor(c)); gravity = Gravity.CENTER; setPadding(0, 10, 0, 10) }
        fun btn(t: String, bg: String, f: () -> Unit) = Button(this).apply {
            text = t; setTextColor(Color.WHITE); isAllCaps = false; textSize = 15f
            background = GradientDrawable().apply { setColor(Color.parseColor(bg)); cornerRadius = 60f }
            setOnClickListener { f() }
        }
        l.addView(tv("JARVIS LOCKED", 26f, "#00efff"))
        l.addView(tv("Sirf Boss ka chehra is app ko khol sakta hai", 14f, "#9fb4c8"))
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 150).apply { setMargins(0, 28, 0, 0) }
        l.addView(btn("Chehre se kholo", "#0b7285") { authenticate() }, lp)
        l.addView(btn("Phone PIN se kholo", "#37474f") { credential() }, lp)
        l.addView(btn("Band karo", "#5d2a2a") { finishAffinity() }, lp)
        return l
    }

    private fun lock() { locked = true; lockView.visibility = View.VISIBLE; lockView.bringToFront() }
    private fun unlock() { locked = false; authing = false; lockView.visibility = View.GONE }

    private fun authenticate() {
        if (!locked || authing) return
        if (Build.VERSION.SDK_INT < 28) { credential(); return }
        authing = true
        val ex = mainExecutor
        try {
            val b = BiometricPrompt.Builder(this)
                .setTitle("NOVEX JARVIS")
                .setSubtitle("Boss, apna chehra dikhaiye")
                .setNegativeButton("Cancel", ex, DialogInterface.OnClickListener { _, _ -> authing = false })
            if (Build.VERSION.SDK_INT >= 30) b.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK)
            b.build().authenticate(CancellationSignal(), ex, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult?) { unlock() }
                override fun onAuthenticationError(code: Int, msg: CharSequence?) {
                    authing = false
                    // 1 hardware unavailable, 11 nothing enrolled, 12 no hardware: fall back to the phone PIN
                    if (code == 1 || code == 11 || code == 12) credential()
                    else if (msg != null && code != 5 && code != 10 && code != 13) Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                }
            })
        } catch (e: Exception) { authing = false; credential() }
    }

    private fun credential() {
        val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (!km.isDeviceSecure) {
            unlock()
            Toast.makeText(this, "Boss, is phone me face ya screen lock set nahi hai, isliye Face Lock kaam nahi karega.", Toast.LENGTH_LONG).show()
            return
        }
        authing = true
        @Suppress("DEPRECATION")
        val i = km.createConfirmDeviceCredentialIntent("NOVEX JARVIS", "Phone PIN ya pattern daliye")
        try { startActivityForResult(i, 10) } catch (e: Exception) { authing = false }
    }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        web = WebView(this)
        root = FrameLayout(this)
        root.addView(web, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        lockView = buildLock()
        root.addView(lockView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        setContentView(root)
        if (faceLockOn()) lock() else lockView.visibility = View.GONE
        WebView.setWebContentsDebuggingEnabled(false)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            setSupportMultipleWindows(true)
        }
        bridge = PhoneBridge(this, web)
        web.addJavascriptInterface(bridge, "NovexPhone")
        web.webViewClient = object : WebViewClient() {
            override fun onPageStarted(v: WebView, url: String, f: android.graphics.Bitmap?) {
                bridge.trusted = url.startsWith(HOME)
            }
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                if (r.url.host == HOST) return false
                try { startActivity(Intent(Intent.ACTION_VIEW, r.url)) } catch (_: Exception) {}
                return true
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(r: PermissionRequest) {
                runOnUiThread { if (r.origin.host == HOST) r.grant(r.resources) else r.deny() }
            }
            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                val tmp = WebView(this@MainActivity)
                tmp.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                        try { startActivity(Intent(Intent.ACTION_VIEW, r.url)) } catch (_: Exception) {}
                        return true
                    }
                }
                (resultMsg.obj as WebView.WebViewTransport).webView = tmp
                resultMsg.sendToTarget()
                return true
            }
            override fun onGeolocationPermissionsShowPrompt(o: String, cb: GeolocationPermissions.Callback) {
                cb.invoke(o, o.contains(HOST), false)
            }
            override fun onShowFileChooser(w: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean {
                fileCb?.onReceiveValue(null)
                fileCb = cb
                return try { startActivityForResult(p.createIntent(), 9); true } catch (e: Exception) { fileCb = null; false }
            }
        }
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA,
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_PHONE_STATE, Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.READ_CALL_LOG)
        if (PhoneBridge.AUTO_SEND) { perms.add(Manifest.permission.CALL_PHONE); perms.add(Manifest.permission.SEND_SMS) }
        requestPermissions(perms.toTypedArray(), 1)
        startBgIfAllowed()
        web.loadUrl(HOME)
    }

    private fun startBgIfAllowed() {
        val sp = getSharedPreferences("novex", Context.MODE_PRIVATE)
        if (sp.getBoolean("bg_off", false)) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        if (BackgroundService.inst == null) {
            try { startForegroundService(Intent(this, BackgroundService::class.java)) } catch (_: Exception) {}
        }
        // ask once to run without battery restrictions, so the phone does not kill Jarvis (and its accessibility service)
        val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        if (!pm.isIgnoringBatteryOptimizations(packageName) && !sp.getBoolean("batt_asked", false)) {
            sp.edit().putBoolean("batt_asked", true).apply()
            try { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) } catch (_: Exception) {}
        }
        if (!Settings.canDrawOverlays(this) && !sp.getBoolean("ov_asked", false)) {
            sp.edit().putBoolean("ov_asked", true).apply()
            try { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + packageName))) } catch (_: Exception) {}
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        startBgIfAllowed()
    }

    override fun onResume() {
        super.onResume()
        if (faceLockOn() && !locked && !authing && pausedAt > 0 && System.currentTimeMillis() - pausedAt > 20000) lock()
        pausedAt = 0
        if (locked) authenticate()
        BackgroundService.appForeground = true
        BackgroundService.inst?.pause()
    }

    override fun onPause() {
        super.onPause()
        if (!locked && !authing) pausedAt = System.currentTimeMillis()
        BackgroundService.appForeground = false
        BackgroundService.inst?.resumeFromActivity()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        if (req == 10) {
            authing = false
            if (res == RESULT_OK) unlock()
        }
        if (req == 9) {
            fileCb?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data))
            fileCb = null
        }
        super.onActivityResult(req, res, data)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (locked) { moveTaskToBack(true); return }
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }
}
