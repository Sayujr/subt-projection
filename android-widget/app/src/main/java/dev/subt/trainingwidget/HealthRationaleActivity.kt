package dev.subt.trainingwidget

import android.app.Activity
import android.os.Bundle
import android.widget.TextView

/** Why the app asks for heart-rate access in Health Connect (Health Connect's permission screen links here). */
class HealthRationaleActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val t = TextView(this).apply {
            text = "Training Today reads heart-rate samples from Health Connect only for the time of a gym session you logged in Hevy, to show " +
                "the session's heart rate on the Gym page and its average on the gym activity. It never writes to Health Connect and the data " +
                "stays on this phone."
            textSize = 16f; setPadding(48, 96, 48, 48)
        }
        setContentView(t)
    }
}
