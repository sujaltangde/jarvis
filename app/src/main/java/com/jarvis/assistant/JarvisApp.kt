package com.jarvis.assistant

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.os.Bundle
import com.jarvis.assistant.assistant.Assistant
import com.jarvis.assistant.llm.LlmEngine
import com.jarvis.assistant.llm.ModelManager
import com.jarvis.assistant.util.CrashReporter

class JarvisApp : Application() {
    lateinit var settings: Settings
        private set
    lateinit var models: ModelManager
        private set
    lateinit var llm: LlmEngine
        private set
    lateinit var assistant: Assistant
        private set

    private var startedActivities = 0

    /** True while one of our activities is visible (Android lets visible apps launch activities freely). */
    val isInForeground: Boolean get() = startedActivities > 0

    override fun onCreate() {
        super.onCreate()
        instance = this
        CrashReporter.install(this)
        settings = Settings(this)
        models = ModelManager(this, settings)
        llm = LlmEngine(this, settings, models)
        assistant = Assistant(this)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) { startedActivities++ }
            override fun onActivityStopped(activity: Activity) { startedActivities = (startedActivities - 1).coerceAtLeast(0) }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Free the model under real memory pressure when it isn't being used.
        if (level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE &&
            assistant.state == Assistant.State.IDLE
        ) {
            llm.onLowMemory()
        }
    }

    companion object {
        lateinit var instance: JarvisApp
            private set
    }
}
