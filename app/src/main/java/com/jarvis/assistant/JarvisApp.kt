package com.jarvis.assistant

import android.app.Application
import android.content.ComponentCallbacks2
import com.jarvis.assistant.assistant.Assistant
import com.jarvis.assistant.llm.LlmEngine
import com.jarvis.assistant.llm.ModelManager

class JarvisApp : Application() {
    lateinit var settings: Settings
        private set
    lateinit var models: ModelManager
        private set
    lateinit var llm: LlmEngine
        private set
    lateinit var assistant: Assistant
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        settings = Settings(this)
        models = ModelManager(this, settings)
        llm = LlmEngine(settings, models)
        assistant = Assistant(this)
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
