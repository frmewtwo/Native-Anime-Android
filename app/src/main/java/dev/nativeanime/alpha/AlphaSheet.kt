package dev.nativeanime.alpha

import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import java.util.function.Consumer

@Composable
internal fun AlphaSheet(
    onDismiss: () -> Unit,
    blur: Boolean,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val view = LocalView.current
        val density = LocalDensity.current
        val corner = with(density) { 26.dp.toPx() }
        val radius = with(density) { 16.dp.roundToPx() }
        DisposableEffect(view, blur, corner, radius) {
            val window = (view.parent as? DialogWindowProvider)?.window
            val manager = view.context.getSystemService(WindowManager::class.java)
            window?.setGravity(Gravity.BOTTOM)
            window?.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window?.setDimAmount(.44f)

            fun background(available: Boolean) {
                val useBlur = blur && available && Build.VERSION.SDK_INT >= 31
                val surface = GradientDrawable().apply {
                    cornerRadii = floatArrayOf(corner, corner, corner, corner, 0f, 0f, 0f, 0f)
                    setColor(if (useBlur) 0xCE222A2E.toInt() else 0xFF22272A.toInt())
                }
                window?.setBackgroundDrawable(surface)
                if (Build.VERSION.SDK_INT >= 31) window?.setBackgroundBlurRadius(if (useBlur) radius else 0)
            }
            val listener = Consumer<Boolean>(::background)
            if (Build.VERSION.SDK_INT >= 31 && blur && window != null && manager != null) {
                background(manager.isCrossWindowBlurEnabled)
                manager.addCrossWindowBlurEnabledListener(listener)
            } else {
                background(false)
            }
            onDispose {
                if (Build.VERSION.SDK_INT >= 31 && blur && window != null) {
                    manager?.removeCrossWindowBlurEnabledListener(listener)
                    window.setBackgroundBlurRadius(0)
                }
            }
        }

        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
            Column(
                Modifier.widthIn(max = 560.dp).fillMaxWidth().navigationBarsPadding()
                    .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    Modifier.align(Alignment.CenterHorizontally).padding(top = 10.dp, bottom = 4.dp)
                        .width(40.dp).height(4.dp).background(Color(0xFF576367), RoundedCornerShape(2.dp)),
                )
                content()
            }
        }
    }
}
