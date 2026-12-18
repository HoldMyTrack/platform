package dev.holdmytrack.android

/**
 * Which launches of [MainActivity] may steer it. The activity is exported for the launcher, so any
 * app can start it with extras; the app's own launches go through the unexported alias [ALIAS]
 * instead, and only those keep their tab, View on map, Private location or Stop.
 */
object MainEntry {

    /** The manifest's unexported `activity-alias` of [MainActivity]. */
    const val ALIAS = "dev.holdmytrack.android.MainFromApp"

    /** Whether a launch addressed to [component] (the intent's class name) came from this app. */
    fun fromApp(component: String?): Boolean = component == ALIAS

    /** Whether a launch is the launcher's icon landing on a task the app has open, the map on
     *  screen under the new one ([isTaskRoot] false): that launch closes itself, leaving the task
     *  as it was. A launcher's intent that differs from the task's base intent, such as by carrying
     *  the package, would otherwise put another map on top (#1051). */
    fun joinsOpenTask(isTaskRoot: Boolean, action: String?, categories: Set<String>?): Boolean =
        !isTaskRoot && action == "android.intent.action.MAIN" && categories?.contains("android.intent.category.LAUNCHER") == true
}
