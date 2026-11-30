package dev.holdmytrack.android.profile

/** The You tab's account card (`YouFragment`). */
object AccountCard {

    /** Whether the email shows under the name: without a display name the email is the name, and
     *  the demo has none of its own (`testdata/client-rules/account-email.json`). */
    fun showsEmail(displayName: String, email: String, demo: Boolean): Boolean =
        displayName.isNotEmpty() && email.isNotEmpty() && !demo
}
