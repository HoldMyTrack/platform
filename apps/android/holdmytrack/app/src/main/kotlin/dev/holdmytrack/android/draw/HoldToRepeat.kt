package dev.holdmytrack.android.draw

import android.view.View

private const val HOLD_STEP_MS = 90L

/** ‹ and ›: a tap takes one [step], a hold goes on, `held` for as long as the button can. */
internal fun View.stepOnHold(step: (held: Boolean) -> Unit) {
    setOnClickListener { step(false) }
    setOnLongClickListener {
        val again = object : Runnable {
            override fun run() {
                if (!isPressed || !isEnabled) return
                step(true)
                postDelayed(this, HOLD_STEP_MS)
            }
        }
        again.run()
        true
    }
}
