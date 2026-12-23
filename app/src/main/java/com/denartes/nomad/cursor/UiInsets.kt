package com.denartes.nomad.cursor

import android.app.Activity
import android.os.Build
import android.view.View
import android.view.WindowInsets

object UiInsets {
    fun apply(activity: Activity, root: View, horizontal: Int, vertical: Int) {
        if (Build.VERSION.SDK_INT >= 30) activity.window.setDecorFitsSystemWindows(false)
        root.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            view.setPadding(horizontal + bars.left, vertical + bars.top, horizontal + bars.right, vertical + bars.bottom)
            insets
        }
        root.requestApplyInsets()
    }
}
