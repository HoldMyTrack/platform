package dev.holdmytrack.android

import android.os.Bundle
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import dev.holdmytrack.android.ui.sides
import dev.holdmytrack.android.ui.withoutSides

/**
 * The You tab: [YouFragment] at the root of a stack of its own, with Privacy, Download your data
 * and the web's pages pushed over it, as iOS's You tab pushes them, so the bottom bar stays under
 * them. Back pops a page before it leaves the tab; a tap on You in the bar while a page shows goes
 * back to the root. Each page replaces the one under it, so that one resumes and reads again on
 * the way back. MainActivity hides and shows only this fragment, which tells the page on top
 * ([YouPage.onTabHidden]): a hidden fragment isn't paused, so a page reads again or stops its own
 * polling there.
 */
class YouTabFragment : Fragment(R.layout.fragment_you_tab) {

    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            childFragmentManager.popBackStack()
        }
    }

    /** You itself; null while a page is over it. */
    val root: YouFragment? get() = (childFragmentManager.findFragmentByTag(TAG_ROOT) as? YouFragment)?.takeIf { it.view != null }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // Clear of a landscape phone's navigation bar or camera cutout, so its pages see no
        // side inset of their own.
        ViewCompat.setOnApplyWindowInsetsListener(view) { tab, insets ->
            val sides = insets.sides()
            tab.setPadding(sides.left, 0, sides.right, 0)
            insets.withoutSides()
        }
        if (savedInstanceState == null) {
            childFragmentManager.beginTransaction().add(R.id.you_tab_content, YouFragment(), TAG_ROOT).commitNow()
        }
        childFragmentManager.addOnBackStackChangedListener { renderBack() }
        // Added after MainActivity's own, so it's asked first while it's on.
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, back)
        renderBack()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        renderBack()
        (childFragmentManager.findFragmentById(R.id.you_tab_content) as? YouPage)?.onTabHidden(hidden)
    }

    /** [page] over whatever shows. */
    fun push(page: Fragment) {
        childFragmentManager.beginTransaction()
            .setReorderingAllowed(true)
            .replace(R.id.you_tab_content, page)
            .addToBackStack(null)
            .commit()
    }

    /** [page] on top, at once. One of its kind already there stays, and reads again: while the tab
     *  is hidden, as it shows. */
    fun open(page: Fragment) {
        val top = childFragmentManager.findFragmentById(R.id.you_tab_content)
        if (top != null && top::class == page::class) {
            if (!isHidden) (top as? YouPage)?.onTabHidden(false)
            return
        }
        push(page)
        childFragmentManager.executePendingTransactions()
    }

    /** The page on top closes. */
    fun pop() = childFragmentManager.popBackStack()

    /** The page on top closes on finding the session over: the map's session check takes it
     *  from there ([MainActivity.checkSession]). */
    fun leave() {
        pop()
        (activity as? MainActivity)?.checkSession()
    }

    /** Back to You, now: the bar's You tapped again, or the tour pointing at Take a tour. */
    fun popToRoot() {
        if (childFragmentManager.backStackEntryCount == 0) return
        childFragmentManager.popBackStackImmediate(childFragmentManager.getBackStackEntryAt(0).id, FragmentManager.POP_BACK_STACK_INCLUSIVE)
    }

    private fun renderBack() {
        back.isEnabled = !isHidden && childFragmentManager.backStackEntryCount > 0
    }

    private companion object {
        const val TAG_ROOT = "you_root"
    }
}

/** The You tab this fragment is a page of, if it is one. */
val Fragment.youTab: YouTabFragment?
    get() = generateSequence(parentFragment) { it.parentFragment }.filterIsInstance<YouTabFragment>().firstOrNull()

/** A screen of the You tab, told when the tab is hidden or shown again, which its own lifecycle
 *  doesn't see ([YouTabFragment]). */
interface YouPage {
    fun onTabHidden(hidden: Boolean)
}
