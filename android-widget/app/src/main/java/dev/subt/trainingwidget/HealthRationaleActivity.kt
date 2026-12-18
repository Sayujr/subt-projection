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
                "the session's heart rate on the Gym page and its average on the gym activity. It reads daily steps for the steps check. " +
                "Nutrition: it writes the food of each day you close and send from Cadence (one record per food) and reads back only its own " +
                "records, to replace or remove a corrected day. It never writes weight or anything else, and the data stays on this phone."
            textSize = 16f; setPadding(48, 96, 48, 48)
        }
        setContentView(t)
    }
}
