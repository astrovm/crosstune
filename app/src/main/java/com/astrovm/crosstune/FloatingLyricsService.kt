package com.astrovm.crosstune

import android.Manifest
import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.addCallback
import androidx.annotation.VisibleForTesting
import androidx.activity.setViewTreeOnBackPressedDispatcherOwner
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.ComposeView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.astrovm.crosstune.ui.theme.CrosstuneTheme
import kotlinx.coroutines.launch
import kotlin.math.hypot

/** The screen the words float out of, which keeps them in time and does what they ask. */
internal interface FloatingHost {
    val state: UiState
    val dark: Boolean
    /** The same actions as on Crosstune's screen, including the floating words' settings. */
    val actions: ScreenActions
    fun toggleListening()
    /** Plays or pauses the song in the music app the words follow. */
    fun playPause()
    /** How the words look and where they are, kept when [save]d, e.g. once a drag is done. */
    fun update(options: FloatingOptions, save: Boolean = true)
    /** The words were closed, with Crosstune still out of sight, so nothing listens along any more. */
    fun closed()
}

/**
 * Keeps the words floating over other apps while Crosstune is out of sight, with a notification
 * Android requires for it, which can also unlock or close them. With the microphone allowed, it can
 * keep listening along too.
 */
class FloatingLyricsService : Service(), LifecycleOwner, SavedStateRegistryOwner {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    // The words' window is in sight, and so as live as a screen in front, from when it's shown.
    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry
    private val savedState = SavedStateRegistryController.create(this)
    override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry

    private val windows get() = getSystemService(WindowManager::class.java)
    private var view: FrameLayout? = null
    /** The screen and language the cover window was drawn for, so a new screen or picked language draws it again. */
    private var coverHost: FloatingHost? = null
    private var coverLanguage: String? = null
    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            // Told of a touch anywhere else, which puts the buttons away.
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
            // Hardware drawn, which the visuals behind the words need.
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START }

    /**
     * On a TV, the whole screen, over the app a song plays in, which stops once anything's in front of
     * it, though not under a window. It takes the remote's keys, so it can be moved around in. Opaque, as
     * a TV shows the video on a plane of its own under the window, which any see-through pixel, as the
     * visuals have, would let through.
     */
    private val coverParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.OPAQUE
    )

    /**
     * Locked, the words let every touch through, so a small button of their own, beside them, still
     * takes one: the way out that's always there, notification or not.
     */
    private var unlock: ImageView? = null
    private val unlockParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START }

    /**
     * Shown while the words are dragged, near the bottom: dropped on it, they close. It only marks the
     * spot; touches go through it.
     */
    private var closeTarget: ImageView? = null
    private val closeParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START }

    /** The settings viewport owns its scrolling and slider gestures. */
    private var editor: Rect? = null

    /** Whether the finger dragging the words is over [closeTarget]. */
    private var overClose = false

    /** Whether the words' buttons are out, from a tap on them, until another, or one anywhere else. */
    private val controls = mutableStateOf(false)

    /**
     * Showing over other apps taken back while the words or the cover show, with ADB or another app's shell: Android
     * takes the window away without telling the service, so it closes here and Crosstune is told. Android calls it on
     * its own thread.
     */
    private val overlayAllowed = AppOpsManager.OnOpChangedListener { _, _ ->
        lifecycleScope.launch { if (!Settings.canDrawOverlays(this@FloatingLyricsService)) close() }
    }

    /**
     * Home, or the apps used lately, leaves the app covered for another, and the cover would stay over it, so it goes, as
     * Back from Crosstune's main screen goes. Android tells every app as it closes what it shows over apps.
     */
    private val leftTheApp = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (covering && intent.getStringExtra(CLOSE_REASON) in LEFT_THE_APP) close()
        }
    }

    override fun onCreate() {
        super.onCreate()
        // Restoring attaches the saved state to the service's lifecycle too.
        savedState.performRestore(null)
        registry.currentState = Lifecycle.State.CREATED
        getSystemService(AppOpsManager::class.java).startWatchingMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, packageName, overlayAllowed)
        ContextCompat.registerReceiver(this, leftTheApp, IntentFilter(CLOSE_SYSTEM_DIALOGS), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** Closed from its notification or its own button, or no longer allowed over other apps, rather than by Crosstune coming back in sight. */
    private fun close() {
        host?.closed()
        stopSelf()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val host = host
        when (intent?.action) {
            // Started by Crosstune as it's left: Android wants the notification up before anything
            // else, even when there's nothing to float after all.
            null -> {
                startForeground()
                val cover = intent?.getBooleanExtra(EXTRA_COVER, false) == true
                // Floated from the screen covering an app, the words float over it instead; a new screen or language draws the cover again.
                if (covering && (!cover || coverStale(host))) uncover()
                when {
                    host == null -> stopSelf()
                    view != null -> Unit
                    !cover -> show(host)
                    host.state.coveringApp -> cover(host)
                    // Let go of already, before Android got here, the app it was for comes out from under it as it is, unless
                    // Crosstune was left since and the words float over it instead.
                    stopSelfResult(startId) -> host.closed()
                }
            }
            ACTION_UNLOCK -> host?.let { it.update(it.state.floating.copy(locked = false)) }
            else -> close()
        }
        return START_NOT_STICKY
    }

    private fun startForeground() {
        val microphone = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        var type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        // Started while Crosstune is still in sight, it may go on listening along once it isn't.
        if (microphone && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(locked = false), type)
    }

    private fun notification(locked: Boolean): Notification {
        val words = AppLanguage.words(applicationContext)
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, words.getString(R.string.floating_channel), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, openIntent(), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_lyrics)
            .setContentTitle(words.getString(R.string.floating_notification))
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .apply {
                if (locked) addAction(0, words.getString(R.string.floating_unlock), command(ACTION_UNLOCK))
            }
            .addAction(0, words.getString(R.string.floating_close), command(ACTION_CLOSE))
            .build()
    }

    private fun command(action: String) =
        PendingIntent.getService(this, action.hashCode(), Intent(this, FloatingLyricsService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE)

    private fun openIntent() = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)

    /**
     * Where the words go, as [options] keep them, on the screen as it is now, whichever way it's turned:
     * across it, short of its sides, up to a width that still reads at a glance on a big screen.
     */
    private fun place(options: FloatingOptions) {
        val screen = resources.displayMetrics
        val margin = (MARGIN_DP * screen.density).toInt()
        params.width = minOf(screen.widthPixels - 2 * margin, (WIDEST_DP * screen.density).toInt())
        params.x = options.left.takeIf { it >= 0 }?.coerceAtMost(screen.widthPixels - params.width) ?: ((screen.widthPixels - params.width) / 2)
        params.y = options.top.takeIf { it >= 0 } ?: (screen.heightPixels / 4)
    }

    /** Turned, the words fit the screen's new width, rather than run off its side. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        val view = view?.takeIf { !covering } ?: return
        place(host?.state?.floating ?: return)
        windows.updateViewLayout(view, params)
    }

    private fun show(host: FloatingHost) {
        // Taken back in Android's settings since Crosstune was left, so there's nothing to float on, and Crosstune is told.
        if (!Settings.canDrawOverlays(this)) return close()
        place(host.state.floating)
        val words = AppLanguage.words(applicationContext)
        val content = ComposeView(words).apply {
            setContent {
                val state = host.state
                CrosstuneTheme(darkTheme = host.dark, palette = state.palette, pureBlack = state.pureBlack) {
                    FloatingOverApps(
                        state,
                        FloatingActions(
                            onOpen = { startActivity(openIntent()) },
                            onToggleListening = host::toggleListening,
                            onPlayPause = host::playPause,
                            onLock = { host.update(host.state.floating.copy(locked = true)) },
                            onClose = ::close,
                            onChange = host::update,
                            onSave = { host.update(host.state.floating) },
                            onEditorAt = { editor = it },
                            learning = host.actions
                        ),
                        controls = controls.value,
                        onControls = { controls.value = it }
                    )
                }
            }
        }
        val view = GestureFrame(words, host).apply {
            addView(content)
            setViewTreeLifecycleOwner(this@FloatingLyricsService)
            setViewTreeSavedStateRegistryOwner(this@FloatingLyricsService)
        }
        this.view = view
        registry.currentState = Lifecycle.State.RESUMED
        windows.addView(view, params)
        // Locked, touches pass through to the app below, which Android only allows from a window it can see through.
        lifecycleScope.launch {
            snapshotFlow { host.state.floating.locked }.collect { locked ->
                params.flags = if (locked) params.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                else params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                params.alpha = if (locked) LOCKED_ALPHA else 1f
                windows.updateViewLayout(view, params)
                if (locked) showUnlock(host) else hideUnlock()
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(locked))
            }
        }
    }

    /** Whether the cover window was drawn for another screen or language, and should be drawn again. */
    private fun coverStale(host: FloatingHost?): Boolean =
        host !== coverHost || AppLanguage.current(this) != coverLanguage

    /** All of Crosstune's screen, covering the app playing, until Back leaves Crosstune's main screen, as it would leave Crosstune. */
    private fun cover(host: FloatingHost) {
        // Not allowed any more: Crosstune is told, so it doesn't go on as if it covered the app.
        if (!Settings.canDrawOverlays(this)) return close()
        covering = true
        coverHost = host
        coverLanguage = AppLanguage.current(this)
        val words = AppLanguage.words(applicationContext)
        val content = ComposeView(words).apply {
            setContent {
                val state = host.state
                CrosstuneTheme(darkTheme = host.dark, palette = state.palette, pureBlack = state.pureBlack) {
                    CrosstuneScreen(state, host.actions)
                }
            }
        }
        // Back goes back in the screen covering another app, as it does in Crosstune, and from its main screen closes it. That
        // last step is a callback, always there, rather than the dispatcher's fallback, so Android always has one to ask.
        val back = OnBackPressedDispatcher().apply { addCallback { close() } }
        val owner = object : OnBackPressedDispatcherOwner {
            override val onBackPressedDispatcher = back
            override val lifecycle: Lifecycle = registry
        }
        val view = BackFrame(words, back).apply {
            addView(content)
            // Said to scroll, so Android leaves the keyboard to the screen, which makes room for it itself, as in
            // MainActivity's window. Left to choose for a window with nothing said to scroll, Android slides it up as
            // well, so the keyboard is counted twice (Issue #1530).
            isScrollContainer = true
            setViewTreeLifecycleOwner(this@FloatingLyricsService)
            setViewTreeSavedStateRegistryOwner(this@FloatingLyricsService)
            setViewTreeOnBackPressedDispatcherOwner(owner)
        }
        this.view = view
        registry.currentState = Lifecycle.State.RESUMED
        windows.addView(view, coverParams)
        tieBack(view, back)
    }

    private fun uncover() {
        view?.let(windows::removeView)
        view = null
        coverHost = null
        coverLanguage = null
        covering = false
    }

    /**
     * Takes Back as a key, which no activity is there to, where Android sends it so: before Android 13, and where Crosstune
     * doesn't take Back through its windows' callbacks ([tieBack]). It goes back only when the press started here too, as
     * the keyboard takes a press to hide and leaves its end to come here alone, and only once let go, not canceled.
     *
     * Where Crosstune does take Back through callbacks, as on Android 16 (it aims at 36 and up), Android has already given
     * the press to the window's callback by the time its key gets here, and marks its end canceled on the way (ViewRootImpl's
     * NativePreImeInputStage.doOnBackKeyEvent), so a canceled end is never a Back of its own.
     */
    private class BackFrame(context: Context, private val back: OnBackPressedDispatcher) : FrameLayout(context) {
        private var pressed = false

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event)
            if (event.action == KeyEvent.ACTION_DOWN) {
                pressed = true
            } else if (pressed) {
                pressed = false
                if (!event.isCanceled) back.onBackPressed()
            }
            return true
        }

        /** A press whose end went to another window is over, so a later end alone doesn't finish it. */
        override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
            super.onWindowFocusChanged(hasWindowFocus)
            pressed = false
        }
    }

    private fun showUnlock(host: FloatingHost) {
        if (unlock != null) return
        val words = AppLanguage.words(applicationContext)
        val size = (UNLOCK_DP * resources.displayMetrics.density).toInt()
        val button = ImageView(words).apply {
            setImageResource(R.drawable.ic_lock)
            setColorFilter(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(UNLOCK_BACKGROUND)
            }
            val inset = size / 4
            setPadding(inset, inset, inset, inset)
            contentDescription = words.getString(R.string.floating_unlock)
            setOnClickListener { host.update(host.state.floating.copy(locked = false)) }
        }
        // At the words' top right corner, over them, where it's found without covering a line.
        unlockParams.width = size
        unlockParams.height = size
        unlockParams.x = (params.x + params.width - size).coerceAtLeast(0)
        unlockParams.y = params.y
        unlock = button
        windows.addView(button, unlockParams)
    }

    private fun hideUnlock() {
        unlock?.let(windows::removeView)
        unlock = null
    }

    /**
     * Holds the words and moves their window with them: a finger dragged moves it, onto the close
     * target to close them, and two pinched make the words bigger or smaller. It goes by where fingers
     * are on screen, since the window, and everything in it, moves under them. Taps and gestures inside the
     * settings are left to Compose; a touch anywhere else puts their buttons away.
     */
    private inner class GestureFrame(context: Context, private val host: FloatingHost) : FrameLayout(context) {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var gesture = Gesture.NONE
        private var downX = 0f
        private var downY = 0f
        private var fromX = 0
        private var fromY = 0
        private var pinchFrom = 0f
        private var scaleFrom = 1f

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked != MotionEvent.ACTION_OUTSIDE) return super.dispatchTouchEvent(event)
            controls.value = false
            return true
        }

        override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    fromX = params.x
                    fromY = params.y
                    gesture = if (editor?.contains(event.x.toInt(), event.y.toInt()) == true) Gesture.EDITOR else Gesture.NONE
                }
                MotionEvent.ACTION_POINTER_DOWN -> if (gesture != Gesture.EDITOR) {
                    pinchFrom = spread(event)
                    scaleFrom = host.state.floating.scale
                    gesture = Gesture.PINCH
                    return true
                }
                // Past a tap's wobble it's a drag: the words' own taps are let go, and they move from here.
                MotionEvent.ACTION_MOVE -> if (gesture != Gesture.EDITOR && hypot(event.rawX - downX, event.rawY - downY) > slop) {
                    if (gesture == Gesture.NONE) gesture = Gesture.MOVE
                    drag(event)
                    return true
                }
            }
            return false
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_POINTER_DOWN -> {
                    pinchFrom = spread(event)
                    scaleFrom = host.state.floating.scale
                    gesture = Gesture.PINCH
                }
                MotionEvent.ACTION_MOVE -> drag(event)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dropped = gesture == Gesture.MOVE && overClose && event.actionMasked == MotionEvent.ACTION_UP
                    hideCloseTarget()
                    gesture = Gesture.NONE
                    if (dropped) {
                        close()
                    } else {
                        host.update(host.state.floating.copy(left = params.x, top = params.y))
                    }
                }
            }
            return true
        }

        /**
         * Grown, e.g. with its buttons and their options out, it's moved up as far as it takes to stay
         * on screen; shrunk back, it goes back to where it was left. Android only gives it the room
         * below where it is, so it's measured with the whole screen's to know how tall it would be.
         */
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val screen = resources.displayMetrics.heightPixels
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(screen, MeasureSpec.AT_MOST))
            if (gesture != Gesture.NONE) return
            val left = host.state.floating.top.takeIf { it >= 0 } ?: params.y
            val top = left.coerceAtMost(maxOf(0, screen - measuredHeight))
            if (top == params.y) return
            params.y = top
            unlockParams.y = top
            // Not in the middle of measuring: once it's done.
            post {
                if (isAttachedToWindow) windows.updateViewLayout(this, params)
                unlock?.let { windows.updateViewLayout(it, unlockParams) }
            }
        }

        private fun spread(event: MotionEvent) =
            if (event.pointerCount < 2) 0f else hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))

        private fun drag(event: MotionEvent) {
            val screen = resources.displayMetrics
            val dx = (event.rawX - downX).toInt()
            val dy = (event.rawY - downY).toInt()
            when (gesture) {
                Gesture.PINCH -> {
                    val spread = spread(event)
                    if (pinchFrom <= 0f || spread <= 0f) return
                    val scale = (scaleFrom * spread / pinchFrom).coerceIn(FloatingOptions.MIN_SCALE, FloatingOptions.MAX_SCALE)
                    host.update(host.state.floating.copy(scale = scale), save = false)
                    return
                }
                else -> {
                    params.x = (fromX + dx).coerceIn(0, maxOf(0, screen.widthPixels - params.width))
                    params.y = (fromY + dy).coerceIn(0, maxOf(0, screen.heightPixels - height))
                    showCloseTarget()
                    hover(event.rawX, event.rawY)
                }
            }
            windows.updateViewLayout(this, params)
        }
    }

    private enum class Gesture { NONE, MOVE, PINCH, EDITOR }

    private fun showCloseTarget() {
        if (closeTarget != null) return
        val words = AppLanguage.words(applicationContext)
        val screen = resources.displayMetrics
        val size = (CLOSE_TARGET_DP * screen.density).toInt()
        val target = ImageView(words).apply {
            setImageResource(R.drawable.ic_close)
            setColorFilter(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(UNLOCK_BACKGROUND)
                setStroke((2 * screen.density).toInt(), Color.WHITE)
            }
            val inset = size / 4
            setPadding(inset, inset, inset, inset)
            contentDescription = words.getString(R.string.floating_close)
        }
        closeParams.width = size
        closeParams.height = size
        closeParams.x = (screen.widthPixels - size) / 2
        closeParams.y = screen.heightPixels - size - (CLOSE_TARGET_BOTTOM_DP * screen.density).toInt()
        closeTarget = target
        windows.addView(target, closeParams)
    }

    /**
     * A finger at [x], [y] on screen is over the close target when it's near it, which turns red, with
     * a tick felt, to say so.
     */
    private fun hover(x: Float, y: Float) {
        val target = closeTarget ?: return
        val reach = closeParams.width.toFloat()
        val over = hypot(x - (closeParams.x + closeParams.width / 2f), y - (closeParams.y + closeParams.height / 2f)) <= reach
        if (over == overClose) return
        overClose = over
        (target.background as GradientDrawable).setColor(if (over) CLOSE_TARGET_OVER else UNLOCK_BACKGROUND)
        if (over) target.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    private fun hideCloseTarget() {
        closeTarget?.let(windows::removeView)
        closeTarget = null
        overClose = false
    }

    override fun onDestroy() {
        getSystemService(AppOpsManager::class.java).stopWatchingMode(overlayAllowed)
        unregisterReceiver(leftTheApp)
        hideUnlock()
        hideCloseTarget()
        uncover()
        registry.currentState = Lifecycle.State.DESTROYED
        super.onDestroy()
    }

    internal companion object {
        /**
         * What Android sends as Home or the apps used lately are pressed. Apps may no longer send it, which is why its
         * constant is deprecated, but Android still does, to Crosstune too: measured on a Samsung on Android 16.
         */
        const val CLOSE_SYSTEM_DIALOGS = "android.intent.action.CLOSE_SYSTEM_DIALOGS"

        /** Why Android closes what shows over apps, and the reasons that leave the app in front for another. */
        const val CLOSE_REASON = "reason"
        val LEFT_THE_APP = setOf("homekey", "recentapps")

        /**
         * Ties the Back of the cover's window, `view`'s, to `back`, from Android 13 on, as an activity's is: Android then tells
         * it a Back gesture started, followed, and pulled back, or let go, rather than send keys, so one pulled back goes
         * nowhere. Where Crosstune isn't let take Back so, Android declines the callback and goes on sending keys to [BackFrame].
         */
        @VisibleForTesting
        internal var tieBack: (View, OnBackPressedDispatcher) -> Unit = { view, back ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) view.findOnBackInvokedDispatcher()?.let(back::setOnBackInvokedDispatcher)
        }

        /** Set while there's a screen to float out of; the words close without one. */
        var host: FloatingHost? = null

        /** Whether it covers another app, rather than float the words over it, so Crosstune lets go of a cover only. */
        @Volatile
        var covering = false

        const val ACTION_UNLOCK = "com.astrovm.crosstune.floating.UNLOCK"
        const val ACTION_CLOSE = "com.astrovm.crosstune.floating.CLOSE"
        const val EXTRA_COVER = "com.astrovm.crosstune.floating.COVER"
        private const val CHANNEL = "floating_lyrics"
        private const val NOTIFICATION_ID = 1

        private const val UNLOCK_DP = 48
        private const val UNLOCK_BACKGROUND = 0xCC000000.toInt()

        /** The widest the words get, on a big screen, so a line still reads at a glance. */
        private const val WIDEST_DP = 560
        private const val CLOSE_TARGET_DP = 56
        /** How far up from the screen's bottom the close target is, clear of the gesture bar. */
        private const val CLOSE_TARGET_BOTTOM_DP = 72
        /** The close target with words over it: red, as letting go there closes them. */
        private const val CLOSE_TARGET_OVER = 0xFFD32F2F.toInt()
        /** Room either side of the words, clear of the edges, where a swipe is Android's back gesture. */
        private const val MARGIN_DP = 32

        /** The most Android lets a window be seen while touches pass through it to another app's. */
        private const val LOCKED_ALPHA = 0.8f

        /** Floats the words of [host], or, [whole], covers another app with all of its screen. */
        fun start(context: Context, host: FloatingHost, whole: Boolean = false) {
            this.host = host
            ContextCompat.startForegroundService(context, Intent(context, FloatingLyricsService::class.java).putExtra(EXTRA_COVER, whole))
        }

        /** Draws a running cover again in a language picked inside it, without replacing its host screen. */
        fun refreshCover(context: Context) {
            if (covering) ContextCompat.startForegroundService(context, Intent(context, FloatingLyricsService::class.java).putExtra(EXTRA_COVER, true))
        }

        fun stop(context: Context) {
            host = null
            context.stopService(Intent(context, FloatingLyricsService::class.java))
        }
    }
}
