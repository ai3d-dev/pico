package dev.ai3d.pico

import android.annotation.SuppressLint
import android.app.Application
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.foundation.dsl.DefaultWindowContainer
import com.pico.spatial.ui.foundation.dsl.SpatialAppScope
import com.pico.spatial.ui.foundation.dsl.launch
import com.pico.spatial.ui.platform.stub.SpatialLaunchActivity

class SpatialApplication : Application() {
    internal lateinit var studio: StudioState
        private set

    override fun onCreate() {
        super.onCreate()
        Documents.clearPreviousGrants(contentResolver)
        studio = StudioState(this)
        launch(::mainApp)
    }

    private fun mainApp(scope: SpatialAppScope) = with(scope) {
        DefaultWindowContainer {
            PicoTheme { Studio(studio, Modifier.windowConstraints(minWidth = 940.dp, minHeight = 620.dp)) }
        }
        registerSpatialPreview(studio)
    }
}

@SuppressLint("CustomSplashScreen")
class LaunchActivity : SpatialLaunchActivity()
