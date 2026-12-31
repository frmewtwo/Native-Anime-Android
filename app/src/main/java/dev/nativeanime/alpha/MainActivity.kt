package dev.nativeanime.alpha

import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.animation.PathInterpolator
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.ViewModelProvider
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.native_anime_core.bindingProtocolVersion

@OptIn(ExperimentalSharedTransitionApi::class)
internal val LocalSharedTransitionScope = compositionLocalOf<SharedTransitionScope?> { null }
internal val LocalNavAnimatedContentScope = compositionLocalOf<AnimatedContentScope?> { null }

class MainActivity : ComponentActivity() {
    private lateinit var playback: PlaybackSessionModel

    override fun onSaveInstanceState(outState: Bundle) {
        playback.session?.persist()
        super.onSaveInstanceState(outState)
    }

    @OptIn(ExperimentalSharedTransitionApi::class)
    override fun onStart() {
        super.onStart()
        StillExtensionController.onAppForeground(applicationContext)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        StillPreferencesStore.warmAsync(this)
        splashScreen.setKeepOnScreenCondition { !StillPreferencesStore.isReady }
        super.onCreate(savedInstanceState)

        val animationsEnabled = systemAnimationsEnabled(this)
        splashScreen.setOnExitAnimationListener { splashProvider ->
            if (!animationsEnabled) {
                splashProvider.remove()
                return@setOnExitAnimationListener
            }
            val splashView = splashProvider.view
            val iconView = runCatching { splashProvider.iconView }.getOrNull()
            val exitDuration = 210L
            val interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
            splashView.animate()
                .alpha(0f)
                .setDuration(exitDuration)
                .setInterpolator(interpolator)
                .withEndAction { splashProvider.remove() }
                .start()
            iconView?.animate()
                ?.scaleX(1.08f)
                ?.scaleY(1.08f)
                ?.alpha(0f)
                ?.setDuration(exitDuration)
                ?.setInterpolator(interpolator)
                ?.start()
        }

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        if (Build.VERSION.SDK_INT >= 29) {
            window.isNavigationBarContrastEnforced = false
        }

        val smokeBuild = packageName.endsWith(".smoke")
        val nativeSmoke = smokeBuild && intent.getBooleanExtra("nativeSmoke", false)

        playback = ViewModelProvider(this)[PlaybackSessionModel::class.java]
        playback.restore(this)
        if (savedInstanceState == null && smokeBuild && intent.getBooleanExtra("playbackSmoke", false)) {
            playback.open(this, smokePlaybackRequest(intent.getStringExtra("playbackTransport")))
        }

        setContent {
            StillTheme {
                val palette = LocalStillPalette.current
                val view = LocalView.current
                if (!view.isInEditMode) {
                    val isDark = palette.isDark
                    val bgArgb = palette.background.toArgb()
                    val isLandscape = androidx.compose.ui.platform.LocalConfiguration.current.orientation ==
                        android.content.res.Configuration.ORIENTATION_LANDSCAPE
                    val playerCovering = playback.session != null && playback.miniPlayer.ownsFullScreen
                    val immersivePlayback = playerCovering && isLandscape
                    androidx.compose.runtime.LaunchedEffect(playerCovering) {
                        dev.nativeanime.alpha.ui.motion.StillMotionGate.setPlayerCoveringScreen(playerCovering)
                    }
                    androidx.compose.runtime.LaunchedEffect(isDark, bgArgb, immersivePlayback) {
                        if (!immersivePlayback) {
                            val barStyle = if (isDark) {
                                SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                            } else {
                                SystemBarStyle.light(
                                    android.graphics.Color.TRANSPARENT,
                                    android.graphics.Color.TRANSPARENT,
                                )
                            }
                            enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
                            if (Build.VERSION.SDK_INT >= 29) {
                                window.isNavigationBarContrastEnforced = false
                            }
                        }
                        window.setBackgroundDrawable(ColorDrawable(bgArgb))
                    }
                }

                CompositionLocalProvider(LocalSharedTransitionScope provides null) {
                    when {
                        nativeSmoke -> FoundationStatus()
                        smokeBuild && playback.session?.request?.animeId == 0L -> {
                            playback.session?.let { session ->
                                PlaybackScreen(session, close = { playback.close(this@MainActivity) })
                            }
                        }
                        else -> CatalogApp(playback)
                    }
                }
            }
        }
    }
}

@Composable
private fun FoundationStatus() {
    val palette = LocalStillPalette.current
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
            .background(palette.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BasicText(
            text = stringResource(R.string.app_name),
            style = TextStyle(color = palette.ink, fontFamily = StillTitleFont, fontSize = 28.sp),
        )
        BasicText(
            text = status,
            style = TextStyle(color = palette.muted, fontSize = 16.sp),
        )
    }
}
