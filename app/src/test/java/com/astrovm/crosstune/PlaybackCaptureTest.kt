package com.astrovm.crosstune

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.Application
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Binder
import android.os.Bundle
import android.os.IInterface
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAudioRecord
import org.robolectric.shadows.ShadowContextImpl
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowLooper
import org.robolectric.util.ReflectionHelpers
import java.lang.reflect.Proxy
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Clean hearing is a Shizuku or root extra: without their grant, Android's never asked, so it never asks the user. */
@RunWith(RobolectricTestRunner::class)
class PlaybackCaptureTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    /** A no another test left is gone, as the tests share it. */
    @Before
    fun withNoNoYet() = PlaybackCapture.forget()

    /** The grant is back as a phone has it, and a no is forgotten, whatever a test left, as the tests share them. */
    @After
    fun withoutTheGrant() {
        PhoneAppOps.projectMedia = AppOpsManager.MODE_DEFAULT
        ShadowAudioRecord.clearSource()
        PlaybackCapture.forget()
    }

    @Test
    fun withoutShizukuOrRootsGrantNothingIsCapturedOrAsked() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        assertFalse(PlaybackCapture.allowed(app))
        // What lyrics hear through by default.
        val clean = MainActivity.cleanSoundFactory(app) as PlaybackCapture
        assertNull(clean.open())
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun itsAllowedOnlyWithTheGrantAndTheMicrophoneBoth() {
        PhoneAppOps.projectMedia = AppOpsManager.MODE_ALLOWED
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        assertTrue(PlaybackCapture.allowed(app))
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        assertFalse(PlaybackCapture.allowed(app))
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        PhoneAppOps.projectMedia = AppOpsManager.MODE_IGNORED
        assertFalse(PlaybackCapture.allowed(app))
    }

    @Test
    fun aProjectionAndroidWontGiveIsntAskedForAgainOnEachListen() {
        PhoneAppOps.projectMedia = AppOpsManager.MODE_ALLOWED
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val capture = PlaybackCapture(app)
        val listening = Executors.newSingleThreadExecutor()
        try {
            val heard = listening.submit<Recording?> { capture.open() }
            // Allowed, it asks Android, through a screen that shows nothing.
            val asked = waitFor { shadowOf(app).nextStartedActivity }
            assertEquals(CaptureAsk::class.java.name, asked.component?.className)
            val ask = Robolectric.buildActivity(CaptureAsk::class.java, asked).create().get()
            val request = shadowOf(ask).nextStartedActivityForResult
            // Android says no, and the listen goes on without it, without waiting out the ask.
            shadowOf(ask).receiveResult(request.intent, Activity.RESULT_CANCELED, null)
            assertNull(heard.get(1, TimeUnit.SECONDS))
            assertTrue(ask.isFinishing)
            // The next listen hears through the visuals' tap at once, asking nothing.
            shadowOf(app).clearNextStartedActivities()
            assertNull(capture.open())
            assertNull(shadowOf(app).nextStartedActivity)

            // One millisecond before ten minutes it still remembers the refusal.
            ShadowLooper.idleMainLooper(599_999, TimeUnit.MILLISECONDS)
            assertNull(capture.open())
            assertNull(shadowOf(app).nextStartedActivity)
            ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS)
            val retry = listening.submit<Recording?> { capture.open() }
            val requestAgain = waitFor { shadowOf(app).nextStartedActivity }
            val retryActivity = Robolectric.buildActivity(CaptureAsk::class.java, requestAgain).create().get()
            val permission = shadowOf(retryActivity).nextStartedActivityForResult
            shadowOf(retryActivity).receiveResult(permission.intent, Activity.RESULT_CANCELED, null)
            assertNull(retry.get(1, TimeUnit.SECONDS))
        } finally {
            listening.shutdownNow()
        }
    }

    @Test
    @Config(sdk = [29])
    fun android10StartsTheCaptureServiceWithItsNoticeAndStopsOnAMissingProjection() {
        PhoneAppOps.projectMedia = AppOpsManager.MODE_ALLOWED
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val listening = Executors.newSingleThreadExecutor()
        val service = Robolectric.buildService(CaptureService::class.java).create()
        try {
            val pending = listening.submit<Recording?> { PlaybackCapture(app).open() }
            val asked = waitFor { shadowOf(app).nextStartedActivity }
            assertEquals(CaptureAsk::class.java.name, asked.component?.className)
            // Android starts the service, but there is no usable projection in its reply.
            val capture = service.get()
            assertEquals(Service.START_NOT_STICKY, capture.onStartCommand(Intent(), 0, 1))
            assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION, capture.foregroundServiceType)
            val notice = shadowOf(capture).lastForegroundNotification
            assertEquals("hearing", checkNotNull(notice).channelId)
            val channel = capture.getSystemService(NotificationManager::class.java).getNotificationChannel("hearing")
            assertEquals(NotificationManager.IMPORTANCE_LOW, checkNotNull(channel).importance)
            assertTrue(shadowOf(capture).isStoppedBySelf)
            assertNull(pending.get(1, TimeUnit.SECONDS))
        } finally {
            service.destroy()
            listening.shutdownNow()
        }
    }

    @Test
    fun withoutAndroidsProjectionManagerThePermissionScreenClosesAndTheWaitEnds() {
        PhoneAppOps.projectMedia = AppOpsManager.MODE_ALLOWED
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val listening = Executors.newSingleThreadExecutor()
        try {
            val pending = listening.submit<Recording?> { PlaybackCapture(app).open() }
            val asked = waitFor { shadowOf(app).nextStartedActivity }
            val permission = Robolectric.buildActivity(CaptureAsk::class.java, asked)
            Shadow.extract<ShadowContextImpl>(permission.get().baseContext).removeSystemService(Context.MEDIA_PROJECTION_SERVICE)
            // Robolectric also queues the ordinary Activity launch, with no result requested.
            shadowOf(permission.get()).nextStartedActivityForResult?.let { assertEquals(-1, it.requestCode) }
            permission.create()
            try {
                assertTrue(permission.get().isFinishing)
                assertNull(shadowOf(permission.get()).nextStartedActivityForResult)
                assertNull(pending.get(1, TimeUnit.SECONDS))
            } finally {
                permission.destroy()
            }
        } finally {
            listening.shutdownNow()
        }
    }

    @Test
    fun androidRestoresThePermissionScreenWithoutAskingAgain() {
        val restored = mutableListOf<Activity>()
        val events = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, state: Bundle?) {
                if (state != null) restored += activity
            }

            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        app.registerActivityLifecycleCallbacks(events)
        try {
            Robolectric.buildActivity(CaptureAsk::class.java).create(Bundle()).use { permission ->
                val screen = permission.get()
                assertEquals(listOf(screen), restored)
                assertNull(shadowOf(screen).nextStartedActivityForResult)
                assertFalse(screen.isFinishing)
            }
        } finally {
            app.unregisterActivityLifecycleCallbacks(events)
        }
    }

    @Test
    fun whenAndroidDoesNotAnswerInTimeTheNextReadDoesNotAskAgain() {
        PhoneAppOps.projectMedia = AppOpsManager.MODE_ALLOWED
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val listening = Executors.newSingleThreadExecutor()
        try {
            val pending = listening.submit<Recording?> { PlaybackCapture(app).open() }
            val asked = waitFor { shadowOf(app).nextStartedActivity }
            assertEquals(CaptureAsk::class.java.name, asked.component?.className)
            // Android has not answered by the deadline. A second read must not wait on the same request again.
            assertNull(pending.get(6, TimeUnit.SECONDS))
            assertNull(listening.submit<Recording?> { PlaybackCapture(app).open() }.get(1, TimeUnit.SECONDS))
            assertNull(shadowOf(app).nextStartedActivity)

            val activity = Robolectric.buildActivity(CaptureAsk::class.java, asked).create()
            try {
                // If Android grants it late, no one is listening. The foreground service must still go away.
                grantFromAndroid(activity.get(), givenAudioProjection())
                val holds = checkNotNull(shadowOf(app).nextStartedService)
                val service = Robolectric.buildService(CaptureService::class.java, holds).create().startCommand(0, 1)
                try {
                    ShadowLooper.idleMainLooper(59, TimeUnit.SECONDS)
                    assertNull(shadowOf(app).nextStoppedService)
                    ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
                    assertEquals(CaptureService::class.java.name, shadowOf(app).nextStoppedService?.component?.className)
                } finally {
                    service.destroy()
                }
            } finally {
                activity.destroy()
            }
        } finally {
            listening.shutdownNow()
        }
    }

    @Test
    fun revokingTheMicrophoneWhileAndroidAsksLetsGoOfTheGrantedProjection() {
        PhoneAppOps.projectMedia = AppOpsManager.MODE_ALLOWED
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val listening = Executors.newSingleThreadExecutor()
        try {
            val pending = listening.submit<Recording?> { PlaybackCapture(app).open() }
            val asked = waitFor { shadowOf(app).nextStartedActivity }
            val activity = Robolectric.buildActivity(CaptureAsk::class.java, asked).create().get()
            val reply = givenAudioProjection()
            shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
            shadowOf(activity).receiveResult(shadowOf(activity).nextStartedActivityForResult.intent, Activity.RESULT_OK, reply.intent)
            val holds = shadowOf(app).nextStartedService
            val service = Robolectric.buildService(CaptureService::class.java, holds).create().startCommand(0, 1)
            try {
                assertNull(pending.get(1, TimeUnit.SECONDS))
                ShadowLooper.idleMainLooper(59, TimeUnit.SECONDS)
                assertNull(shadowOf(app).nextStoppedService)
                ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
                assertEquals(CaptureService::class.java.name, shadowOf(app).nextStoppedService?.component?.className)
            } finally {
                ShadowLooper.idleMainLooper(60, TimeUnit.SECONDS)
                service.destroy()
            }
        } finally {
            shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
            listening.shutdownNow()
        }
    }

    @Test
    @Config(shadows = [PlaybackCaptureTest.ProjectionAudioBuilder::class])
    fun grantedCaptureReturnsTheSamplesAndLetsTheProjectionGoWhenDone() {
        PhoneAppOps.projectMedia = AppOpsManager.MODE_ALLOWED
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        ShadowLog.setLoggable(TIMING_LOG, Log.DEBUG)
        ProjectionAudioBuilder.usages = null
        var record: AudioRecord? = null
        var chunk = 0
        ShadowAudioRecord.setSourceProvider { made ->
            record = made
            object : ShadowAudioRecord.AudioRecordSource {
                override fun readInShortArray(audioData: ShortArray, offsetInShorts: Int, sizeInShorts: Int, isBlocking: Boolean): Int = when (chunk++) {
                    0 -> {
                        audioData[offsetInShorts] = 17
                        audioData[offsetInShorts + 1] = Short.MIN_VALUE
                        2
                    }
                    1 -> 0
                    2 -> AudioRecord.ERROR_INVALID_OPERATION
                    else -> {
                        audioData[offsetInShorts] = 19
                        1
                    }
                }
            }
        }

        val listening = Executors.newSingleThreadExecutor()
        try {
            val pending = listening.submit<Recording?> { PlaybackCapture(app).open() }
            val asked = waitFor { shadowOf(app).nextStartedActivity }
            val activity = Robolectric.buildActivity(CaptureAsk::class.java, asked).create().get()
            grantFromAndroid(activity, givenAudioProjection())
            val holds = shadowOf(app).nextStartedService
            val service = Robolectric.buildService(CaptureService::class.java, holds).create().startCommand(0, 1)
            try {
                val heard = checkNotNull(pending.get(2, TimeUnit.SECONDS)) {
                    "No capture recorder was opened for ${ProjectionAudioBuilder.usages?.toList()}"
                }
                try {
                    shadowOf(app).clearNextStartedActivities()
                    val second = checkNotNull(PlaybackCapture(app).open())
                    try {
                        assertNull(shadowOf(app).nextStartedActivity)
                    } finally {
                        second.close()
                    }
                    ShadowLooper.idleMainLooper(60, TimeUnit.SECONDS)
                    assertNull(shadowOf(app).nextStoppedService)

                    val buffer = ShortArray(4)
                    assertEquals(2, heard.read(buffer, 1, 2))
                    assertArrayEquals(shortArrayOf(0, 17, Short.MIN_VALUE, 0), buffer)
                    val made = checkNotNull(record)
                    assertEquals(16_000, made.sampleRate)
                    assertEquals(AudioFormat.CHANNEL_IN_MONO, made.channelConfiguration)
                    assertEquals(AudioFormat.ENCODING_PCM_16BIT, made.audioFormat)
                    assertEquals(AudioRecord.RECORDSTATE_RECORDING, made.recordingState)
                    assertEquals(
                        setOf(AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_GAME, AudioAttributes.USAGE_UNKNOWN),
                        checkNotNull(ProjectionAudioBuilder.usages).toSet()
                    )
                    assertEquals(0, heard.read(buffer, 1, 2))
                    assertThrows(IllegalStateException::class.java) { heard.read(buffer, 1, 2) }
                } finally {
                    heard.close()
                }
                assertEquals(AudioRecord.STATE_UNINITIALIZED, checkNotNull(record).state)
                assertTrue(ShadowLog.getLogsForTag(TIMING_LOG).any { it.msg == "captured 2 samples, loudest 32768" })
                // Another listen during the minute gets the same grant and a fresh minute when it closes.
                ShadowLooper.idleMainLooper(20, TimeUnit.SECONDS)
                val next = checkNotNull(PlaybackCapture(app).open())
                try {
                    val buffer = shortArrayOf(Short.MIN_VALUE, 0, Short.MIN_VALUE)
                    assertEquals(1, next.read(buffer, 1, 2))
                    assertArrayEquals(shortArrayOf(Short.MIN_VALUE, 19, Short.MIN_VALUE), buffer)
                } finally {
                    // A recorder that went away while listening can no longer stop. Closing still gives the projection back.
                    checkNotNull(record).release()
                    assertThrows(IllegalStateException::class.java) { next.close() }
                }
                assertTrue(ShadowLog.getLogsForTag(TIMING_LOG).any { it.msg == "captured 1 samples, loudest 19" })
                ShadowLooper.idleMainLooper(59, TimeUnit.SECONDS)
                assertNull(shadowOf(app).nextStoppedService)
                ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
                assertEquals(CaptureService::class.java.name, shadowOf(app).nextStoppedService?.component?.className)
            } finally {
                ShadowLooper.idleMainLooper(60, TimeUnit.SECONDS)
                service.destroy()
            }
        } finally {
            listening.shutdownNow()
        }
    }

    @Test
    fun aProjectionThatAndroidEndsIsNotOfferedToTheNextListener() {
        PhoneAppOps.projectMedia = AppOpsManager.MODE_ALLOWED
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val listening = Executors.newSingleThreadExecutor()
        try {
            val kept = listening.submit { PlaybackCapture.keep(app) }
            val asked = waitFor { shadowOf(app).nextStartedActivity }
            val permission = Robolectric.buildActivity(CaptureAsk::class.java, asked).create().get()
            val granted = givenAudioProjection()
            shadowOf(permission).receiveResult(shadowOf(permission).nextStartedActivityForResult.intent, Activity.RESULT_OK, granted.intent)
            val holds = shadowOf(app).nextStartedService
            val service = Robolectric.buildService(CaptureService::class.java, holds).create().startCommand(0, 1)
            try {
                kept.get(1, TimeUnit.SECONDS)
                granted.stopFromAndroid()
                ShadowLooper.idleMainLooper()
                assertEquals(CaptureService::class.java.name, shadowOf(app).nextStoppedService?.component?.className)

                PlaybackCapture.letGo()
                shadowOf(app).clearNextStartedActivities()
                val next = listening.submit { PlaybackCapture.keep(app) }
                val askedAgain = waitFor { shadowOf(app).nextStartedActivity }
                assertEquals(CaptureAsk::class.java.name, askedAgain.component?.className)
                val retry = Robolectric.buildActivity(CaptureAsk::class.java, askedAgain).create().get()
                shadowOf(retry).receiveResult(shadowOf(retry).nextStartedActivityForResult.intent, Activity.RESULT_CANCELED, null)
                next.get(1, TimeUnit.SECONDS)
            } finally {
                PlaybackCapture.letGo()
                ShadowLooper.idleMainLooper(60, TimeUnit.SECONDS)
                service.destroy()
            }
        } finally {
            listening.shutdownNow()
        }
    }

    private class GrantedProjection(val intent: Intent, val stopFromAndroid: () -> Unit)

    private fun grantFromAndroid(activity: CaptureAsk, projection: GrantedProjection) {
        val screen = shadowOf(activity)
        val consent = checkNotNull(generateSequence { screen.nextStartedActivityForResult }.firstOrNull { it.requestCode >= 0 }) {
            "Android was not asked for capture consent"
        }
        screen.receiveResult(consent.intent, Activity.RESULT_OK, projection.intent)
    }

    /** The projection service says this granted projection can capture audio. A bare Binder cannot answer that. */
    private fun givenAudioProjection(stopped: () -> Unit = {}): GrantedProjection {
        val binder = Binder()
        val type = Class.forName("android.media.projection.IMediaProjection")
        var callbacks: Any? = null
        val projection = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, arguments ->
            when (method.name) {
                "asBinder" -> binder
                "canProjectAudio" -> true
                "getDisplayId" -> 0 // Android’s primary display in the test.
                "start" -> {
                    callbacks = arguments.first()
                    null
                }
                "stop" -> {
                    stopped()
                    null
                }
                "registerCallback", "unregisterCallback" -> null
                else -> error("Unexpected projection call ${method.name}")
            }
        }
        binder.attachInterface(checkNotNull(IInterface::class.java.cast(projection)), type.name)
        val reply = Intent().putExtras(Bundle().apply { putBinder("android.media.projection.extra.EXTRA_MEDIA_PROJECTION", binder) })
        return GrantedProjection(reply) { ReflectionHelpers.callInstanceMethod<Any?>(checkNotNull(callbacks), "onStop") }
    }

    /** The sandbox has no Android audio policy service, but its recorder can still supply fake samples. */
    @Implements(AudioRecord.Builder::class)
    class ProjectionAudioBuilder {
        @RealObject
        lateinit var builder: AudioRecord.Builder
        private lateinit var format: AudioFormat
        private var bytes = 0

        @Implementation
        fun setAudioFormat(value: AudioFormat): AudioRecord.Builder {
            format = value
            return builder
        }

        @Implementation
        fun setAudioPlaybackCaptureConfig(config: AudioPlaybackCaptureConfiguration): AudioRecord.Builder {
            usages = config.matchingUsages
            return builder
        }

        @Implementation
        fun setBufferSizeInBytes(value: Int): AudioRecord.Builder {
            bytes = value
            return builder
        }

        @Implementation
        fun build(): AudioRecord = AudioRecord(MediaRecorder.AudioSource.MIC, format.sampleRate, format.channelMask, format.encoding, bytes)

        companion object {
            @Volatile
            var usages: IntArray? = null
        }
    }

    @Test
    fun coveringAnAppThatOnlyPlaysInFrontItAsksNothingAsTheAskWouldStopIt() {
        PhoneAppOps.projectMedia = AppOpsManager.MODE_ALLOWED
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val capture = PlaybackCapture(app)
        val listening = Executors.newSingleThreadExecutor()
        FloatingLyricsService.covering = true
        try {
            assertNull(capture.open())
            assertNull(shadowOf(app).nextStartedActivity)
            // The cover gone, the next listen asks again: under it, that wasn't taken as a no.
            FloatingLyricsService.covering = false
            val heard = listening.submit<Recording?> { capture.open() }
            val asked = waitFor { shadowOf(app).nextStartedActivity }
            assertEquals(CaptureAsk::class.java.name, asked.component?.className)
            val ask = Robolectric.buildActivity(CaptureAsk::class.java, asked).create().get()
            shadowOf(ask).receiveResult(shadowOf(ask).nextStartedActivityForResult.intent, Activity.RESULT_CANCELED, null)
            assertNull(heard.get(1, TimeUnit.SECONDS))
        } finally {
            FloatingLyricsService.covering = false
            listening.shutdownNow()
        }
    }

    @Test
    fun keptFromInFrontItAsksAndOutOfSightOrWithoutTheGrantItAsksNothing() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val inFront = PlaybackCapture.inFront
        val listening = Executors.newSingleThreadExecutor()
        try {
            // In a test, as in front, Android says the process is in front.
            assertTrue(inFront())
            // Without Shizuku's or root's grant, Android would ask the user.
            PlaybackCapture.keep(app)
            assertNull(shadowOf(app).nextStartedActivity)
            // Out of sight, the ask would open over whatever app is in front.
            PhoneAppOps.projectMedia = AppOpsManager.MODE_ALLOWED
            PlaybackCapture.inFront = { false }
            PlaybackCapture.keep(app)
            assertNull(shadowOf(app).nextStartedActivity)
            // In front with the grant, it asks, through the screen that shows nothing.
            PlaybackCapture.inFront = { true }
            val kept = listening.submit { PlaybackCapture.keep(app) }
            val asked = waitFor { shadowOf(app).nextStartedActivity }
            assertEquals(CaptureAsk::class.java.name, asked.component?.className)
            val ask = Robolectric.buildActivity(CaptureAsk::class.java, asked).create().get()
            shadowOf(ask).receiveResult(shadowOf(ask).nextStartedActivityForResult.intent, Activity.RESULT_CANCELED, null)
            kept.get(1, TimeUnit.SECONDS)
            // Nothing was given, so there's nothing to let go of.
            PlaybackCapture.letGo()
        } finally {
            PlaybackCapture.inFront = inFront
            listening.shutdownNow()
        }
    }

    @Test
    @Config(sdk = [29])
    fun android10KeepsTheProjectionForAMinuteFromWhenTheCoverGoes() {
        var stops = 0
        withKeptProjection(givenAudioProjection { stops++ }) {
            ShadowLooper.idleMainLooper(20, TimeUnit.SECONDS)
            PlaybackCapture.letGo()
            // A minute from the grant would only leave 40 seconds for the next listen.
            ShadowLooper.idleMainLooper(59_999, TimeUnit.MILLISECONDS)
            assertEquals(0, stops)
            assertNull(shadowOf(app).nextStoppedService)
            ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS)
            assertEquals(1, stops)
            assertEquals(CaptureService::class.java.name, shadowOf(app).nextStoppedService?.component?.className)
        }
    }

    @Test
    fun keptItStaysWhileNothingListensAndGoesAMinuteAfterItsLetGoOf() {
        withKeptProjection(givenAudioProjection()) {
            // Kept again, as under the same cover, it asks nothing more.
            shadowOf(app).clearNextStartedActivities()
            PlaybackCapture.keep(app)
            assertNull(shadowOf(app).nextStartedActivity)
            // Long after a listen would have let it go, it's still held.
            ShadowLooper.idleMainLooper(5, TimeUnit.MINUTES)
            assertNull(shadowOf(app).nextStoppedService)
            // Let go of, it goes as after any last listen: a minute on.
            PlaybackCapture.letGo()
            ShadowLooper.idleMainLooper(59, TimeUnit.SECONDS)
            assertNull(shadowOf(app).nextStoppedService)
            ShadowLooper.idleMainLooper(2, TimeUnit.SECONDS)
            assertEquals(CaptureService::class.java.name, shadowOf(app).nextStoppedService.component?.className)
        }
    }

    private fun withKeptProjection(grant: GrantedProjection, check: () -> Unit) {
        PhoneAppOps.projectMedia = AppOpsManager.MODE_ALLOWED
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val listening = Executors.newSingleThreadExecutor()
        try {
            val kept = listening.submit { PlaybackCapture.keep(app) }
            val asked = waitFor { shadowOf(app).nextStartedActivity }
            Robolectric.buildActivity(CaptureAsk::class.java, asked).create().use { grantFromAndroid(it.get(), grant) }
            val holds = checkNotNull(shadowOf(app).nextStartedService)
            assertEquals(CaptureService::class.java.name, holds.component?.className)
            val service = Robolectric.buildService(CaptureService::class.java, holds).create().startCommand(0, 1)
            try {
                kept.get(1, TimeUnit.SECONDS)
                check()
            } finally {
                PlaybackCapture.letGo()
                ShadowLooper.idleMainLooper(60, TimeUnit.SECONDS)
                service.destroy()
            }
        } finally {
            listening.shutdownNow()
        }
    }

    @Test
    fun letGoOfWhileAndroidIsStillAskedItsNotKeptForACoverThatsGone() {
        PhoneAppOps.projectMedia = AppOpsManager.MODE_ALLOWED
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val listening = Executors.newSingleThreadExecutor()
        try {
            val kept = listening.submit { PlaybackCapture.keep(app) }
            val asked = waitFor { shadowOf(app).nextStartedActivity }
            // The cover goes before Android answers.
            PlaybackCapture.letGo()
            val ask = Robolectric.buildActivity(CaptureAsk::class.java, asked).create().get()
            val given = Intent().putExtras(Bundle().apply { putBinder("android.media.projection.extra.EXTRA_MEDIA_PROJECTION", Binder()) })
            shadowOf(ask).receiveResult(shadowOf(ask).nextStartedActivityForResult.intent, Activity.RESULT_OK, given)
            Robolectric.buildService(CaptureService::class.java, shadowOf(app).nextStartedService).create().startCommand(0, 1)
            kept.get(1, TimeUnit.SECONDS)
            // Nothing holds it, so it goes a minute on, with nobody left to let go of it.
            ShadowLooper.idleMainLooper(59, TimeUnit.SECONDS)
            assertNull(shadowOf(app).nextStoppedService)
            ShadowLooper.idleMainLooper(2, TimeUnit.SECONDS)
            assertEquals(CaptureService::class.java.name, shadowOf(app).nextStoppedService.component?.className)
        } finally {
            listening.shutdownNow()
        }
    }

    /** What [find] finds, once it does, while the main thread runs. */
    private fun <T : Any> waitFor(find: () -> T?): T {
        repeat(200) {
            ShadowLooper.idleMainLooper()
            find()?.let { return it }
            Thread.sleep(10)
        }
        throw AssertionError("Never found")
    }
}
