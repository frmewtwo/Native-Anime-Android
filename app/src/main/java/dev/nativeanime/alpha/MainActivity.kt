package dev.nativeanime.alpha

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.native_anime_core.bindingProtocolVersion

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        if (Build.VERSION.SDK_INT >= 29) {
            window.isNavigationBarContrastEnforced = false
        }
        val smokeBuild = packageName.endsWith(".smoke")
        val nativeSmoke = smokeBuild && intent.getBooleanExtra("nativeSmoke", false)
        setContent {
            val appearancePrefs = remember(applicationContext) {
                applicationContext.getSharedPreferences("appearance", Context.MODE_PRIVATE)
            }
            var motion by remember { mutableStateOf(appearancePrefs.getBoolean("motion", true)) }
            DisposableEffect(appearancePrefs) {
                val listener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
                    if (key == "motion") motion = prefs.getBoolean("motion", true)
                }
                appearancePrefs.registerOnSharedPreferenceChangeListener(listener)
                onDispose { appearancePrefs.unregisterOnSharedPreferenceChangeListener(listener) }
            }
            var playbackTest by rememberSaveable {
                mutableStateOf(smokeBuild && intent.getBooleanExtra("playbackSmoke", false))
            }
            StillTheme(motionEnabled = motion) {
                when {
                    nativeSmoke -> FoundationStatus()
                    playbackTest -> PlaybackScreen(TEST_EPISODES) { playbackTest = false }
                    else -> CatalogApp(onPlaybackTest = if (smokeBuild) ({ playbackTest = true }) else null)
                }
            }
        }
    }
}

@Composable
private fun FoundationStatus() {
    var version by remember { mutableStateOf<Int?>(null) }
    var failed by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        try {
            version = withContext(Dispatchers.Default) { bindingProtocolVersion().toInt() }
        } catch (error: LinkageError) {
            Log.e("NativeAnime", "Native binding load failed", error)
            failed = true
        }
    }

    val protocol = version
    val status = when {
        failed -> stringResource(R.string.core_failed)
        protocol != null -> stringResource(R.string.core_ready, protocol)
        else -> stringResource(R.string.checking_core)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(StillColors.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BasicText(
            text = stringResource(R.string.app_name),
            style = TextStyle(color = Color.White, fontSize = 28.sp),
        )
        BasicText(
            text = status,
            style = TextStyle(color = Color(0xFFE0DFE4), fontSize = 16.sp),
        )
    }
}
