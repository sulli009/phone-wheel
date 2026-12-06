package com.sohail.wheel

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.text.InputType
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.EditText
import kotlin.math.atan2
import kotlin.math.sqrt

class MainActivity : Activity(), SensorEventListener {

    lateinit var prefs: SharedPreferences
    lateinit var net: Net
    private lateinit var wheel: WheelView
    private lateinit var sm: SensorManager
    private var sensor: Sensor? = null
    private var usingGravity = false
    private var vibrator: Vibrator? = null

    // Settings
    var range = 270          // total wheel rotation, degrees (lock to lock)
    var analogPedals = true
    var gameRumble = true

    // Steering state
    private var gx = 0f
    private var gy = 0f
    private var lastAngle = Float.NaN
    private var unwrapped = 0f     // continuous angle, can go past ±180
    private var center = 0f
    private var needCenter = true
    private var smooth = 0f
    var steerDeg = 0f              // current wheel angle in degrees (+ = right)
        private set

    private var lastRumble = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        prefs = getSharedPreferences("wheel", Context.MODE_PRIVATE)
        range = prefs.getInt("range", 270)
        analogPedals = prefs.getBoolean("analog", true)
        gameRumble = prefs.getBoolean("rumble", true)

        vibrator = if (Build.VERSION.SDK_INT >= 31) {
            (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }

        net = Net(this)
        net.manualIp = prefs.getString("ip", "") ?: ""
        net.onRumble = { big, small -> rumble(big, small) }

        sm = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        sensor = sm.getDefaultSensor(Sensor.TYPE_GRAVITY)
        usingGravity = sensor != null
        if (sensor == null) sensor = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

        wheel = WheelView(this)
        setContentView(wheel)
        hideBars()
    }

    override fun onResume() {
        super.onResume()
        hideBars()
        sensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        net.start()
        wheel.startTicking()
    }

    override fun onPause() {
        super.onPause()
        sm.unregisterListener(this)
        net.steer = 0f; net.gas = 0f; net.brake = 0f; net.buttons = 0
        try { Thread.sleep(30) } catch (_: InterruptedException) {}
        net.stop()
        wheel.stopTicking()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideBars()
    }

    private fun hideBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
        }
    }

    // ---------- Steering from the phone's tilt ----------

    override fun onSensorChanged(e: SensorEvent) {
        if (usingGravity) {
            gx = e.values[0]; gy = e.values[1]
        } else {
            // simple low-pass so the raw accelerometer acts like gravity
            gx += 0.2f * (e.values[0] - gx)
            gy += 0.2f * (e.values[1] - gy)
        }
        // Phone lying flat: the wheel angle can't be read, keep the last value.
        if (sqrt(gx * gx + gy * gy) < 2.5f) return

        // Rotation of the phone in its own screen plane (like turning a wheel).
        val angle = Math.toDegrees(atan2(gx.toDouble(), gy.toDouble())).toFloat()
        if (lastAngle.isNaN()) {
            lastAngle = angle
            unwrapped = angle
        }
        var d = angle - lastAngle
        while (d > 180f) d -= 360f
        while (d < -180f) d += 360f
        lastAngle = angle
        unwrapped += d

        if (needCenter) {
            center = unwrapped
            needCenter = false
        }
        // Turning clockwise makes atan2 go down, so flip: + = right.
        val raw = -(unwrapped - center)
        smooth += 0.5f * (raw - smooth)
        steerDeg = smooth

        val half = range / 2f
        var v = steerDeg / half
        if (kotlin.math.abs(steerDeg) < 0.8f) v = 0f      // tiny dead zone at centre
        net.steer = v.coerceIn(-1f, 1f)
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}

    fun recenter() {
        needCenter = true
        smooth = 0f
        tap(60)
    }

    // ---------- Vibration ----------

    fun tap(ms: Long = 18) {
        try {
            vibrator?.vibrate(VibrationEffect.createOneShot(ms, 140))
        } catch (_: Exception) {}
    }

    private fun rumble(big: Int, small: Int) {
        if (!gameRumble) return
        val now = System.currentTimeMillis()
        if (now - lastRumble < 70) return
        val amp = maxOf(big, small)
        if (amp < 12) return
        lastRumble = now
        try {
            vibrator?.vibrate(VibrationEffect.createOneShot(80, amp.coerceIn(1, 255)))
        } catch (_: Exception) {}
    }

    // ---------- Settings ----------

    fun openSettings() {
        val items = arrayOf(
            "Wheel range: ${range}° (kitna ghumane pe full turn)",
            "Pedal: " + if (analogPedals) "Analog (ungli jitni oopar, utna zyada)" else "Full (dabao = 100%)",
            "Game ki vibration: " + if (gameRumble) "On" else "Off",
            "PC ka IP: " + (net.manualIp.ifBlank { "Auto (khud dhoondega)" }),
            "Wheel ko seedha (center) karo"
        )
        AlertDialog.Builder(this)
            .setTitle("Settings")
            .setItems(items) { _, i ->
                when (i) {
                    0 -> chooseRange()
                    1 -> { analogPedals = !analogPedals; save(); openSettings() }
                    2 -> { gameRumble = !gameRumble; save(); openSettings() }
                    3 -> askIp()
                    4 -> recenter()
                }
            }
            .setOnDismissListener { hideBars() }
            .show()
    }

    private fun chooseRange() {
        val values = intArrayOf(90, 180, 270, 360, 540, 900)
        val labels = values.map { "$it°" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Wheel range")
            .setSingleChoiceItems(labels, values.indexOf(range).coerceAtLeast(0)) { d, i ->
                range = values[i]; save(); d.dismiss()
            }
            .setOnDismissListener { hideBars() }
            .show()
    }

    private fun askIp() {
        val et = EditText(this)
        et.inputType = InputType.TYPE_CLASS_PHONE
        et.hint = "Khali chhoro = Auto, warna e.g. 192.168.42.10"
        et.setText(net.manualIp)
        AlertDialog.Builder(this)
            .setTitle("PC ka IP")
            .setMessage("Aam tor pe khali chhoro. Agar PC na mile to PC wale receiver pe jo IP likha hai wo yahan daal do.")
            .setView(et)
            .setPositiveButton("Save") { _, _ ->
                net.manualIp = et.text.toString().trim()
                save()
            }
            .setNegativeButton("Cancel", null)
            .setOnDismissListener { hideBars() }
            .show()
    }

    private fun save() {
        prefs.edit()
            .putInt("range", range)
            .putBoolean("analog", analogPedals)
            .putBoolean("rumble", gameRumble)
            .putString("ip", net.manualIp)
            .apply()
    }
}
