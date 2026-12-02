package app.lyrify.baselineprofile

import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.ElementNotFoundException
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import androidx.test.uiautomator.boundsInScreen
import androidx.test.uiautomator.onElementOrNull
import androidx.test.uiautomator.onElements
import androidx.test.uiautomator.textAsString
import dalvik.system.PathClassLoader

/*
 * The owner's rule for every run on their phone (2026-12-02): no global input and no media keys. No shell `input`
 * (keyevent, tap, swipe), no KEYCODE_MEDIA_*, no pressKeyCode, no media-button broadcast: a key the bench app does not hold
 * goes to another app, a media key to the last one that played, the owner's KJB (phone run 7). Back and Home are global
 * keys too, so they go only through [press], which presses them only while the bench app is in front. Cleanup names only
 * the test packages (app.lyrify.bench, app.lyrify.baselineprofile), never app.lyrify. ProfileKeysTest (app/src/test)
 * fails the build on any of these in this module's sources.
 *
 * KJB's main journeys, shared by the Baseline Profile generator and the benchmarks. They find their way by the words on
 * screen and what TalkBack reads, and by the test tags KJB gives UiAutomator as resource ids, never by layout. Compose
 * hands UiAutomator its unmerged tree: a button's words sit on a Text inside it, and a description sits on a node of its
 * own beside the clickable one, the same size and not clickable itself (the phone's UI dump, 2026-12-02). So a match is
 * never asked to be clickable: it is tapped where it is, and the tap lands on the button under it. A journey whose screen is
 * missing (a tab the user hid, nothing to play) is skipped with a log line, never failed.
 *
 * The app is app.lyrify.bench: a release build with data of its own, beside the user's KJB, fenced like KJB dev
 * (TEST_FOLDER_ONLY, data/SharedWrites.kt): it lists and changes only Music/KJB test/, so its library, and every list
 * these journeys scroll, holds only that folder's songs. KJB looks up lyrics for its queue and writes `.lrc` files next
 * to those songs; the one queue these journeys start is that folder too, and the fence refuses any write outside it.
 */

/** The app under test, as the Baseline Profile plugin passes it: :app's nonMinifiedRelease or benchmarkRelease build. */
val targetPackage: String
    get() = InstrumentationRegistry.getArguments().getString(TARGET_PACKAGE_ARGUMENT)
        ?: error("No $TARGET_PACKAGE_ARGUMENT argument: run these tests with the Gradle tasks in lyrify-bench/handoff/baseline-profile.md")

private const val TARGET_PACKAGE_ARGUMENT = "androidx.benchmark.targetPackageName"
private const val APP_BUILD_CONFIG = "app.lyrify.BuildConfig"
private const val TAG = "KjbProfile"

// KJB's words, as app/src/main/res/values has them (KJB is English only): change them here when the copy changes.
private const val LIBRARY = "Library" // nav_library, the dock item
private const val SEARCH = "Search" // nav_search, the dock item
private const val TOOLS = "Tools" // nav_tools, the dock item
private const val SONGS = "Songs" // library_tab_songs
private const val ALBUMS = "Albums" // library_tab_albums
private const val PLAYLISTS = "Playlists" // library_tab_playlists, and nav_playlists, the dock item
private val LIBRARY_TABS = listOf(SONGS, PLAYLISTS, ALBUMS, "Artists", "Folders", "Books", "Genres")
const val INSIGHTS = "Insights" // stats_title, its row in Tools
const val SETTINGS = "Settings" // settings_title, the last row in Tools
private const val PLAY = "Play" // lib_play, a list header's Play (nowbar_play, the Now bar's, is lower on screen)
private const val PAUSE = "Pause" // player_pause
private const val NEXT = "Next" // player_next
private const val PREVIOUS = "Previous" // player_previous
private const val OPEN_PLAYER = "Open the player" // nowbar_open_player, "Open the player, <title>, <artist>"
private const val CLOSE_PLAYER = "Close the player" // player_close
private const val POSITION = "Position" // player_position, the seek bar
private const val COVER = "Cover of " // player_cover, "Cover of <title>. Tap for lyrics, swipe to skip."
private const val SHOW_LYRICS = "Show the lyrics" // player_show_lyrics, the Lyrics chip on the cover
private const val FULL_SCREEN = "Full screen" // player_full_screen, on the cover's back
private const val LYRICS_CLOSE = "Back to the player" // lyrics_close, full screen lyrics' close
private const val SHOW_COVER = "Show the cover of " // player_show_cover, the round chip on the cover's back
private const val OPEN_QUEUE = "Open the queue" // player_queue_open and player_next_open, the queue's handle

/**
 * The first run's way on, one per screen (OnboardingScreen.kt, setupBar): Welcome's Get started, Find your music's
 * Continue once All files access is on, Other music apps' Not now, and You're ready's Skip tour.
 */
private val FIRST_RUN = listOf("Get started", "Continue", "Not now", "Skip tour")

/** An album card's test tag, a resource id to UiAutomator (ALBUM_CARD_TAG, ui/LibraryParts.kt). */
private const val ALBUM_CARD = "album card"

/** How long a Library tab's page takes to slide in after its tab is tapped. */
private const val TAB_SLIDE_MS = 600L

/** Scrolls before a list counts as never holding what is looked for. */
private const val MAX_SCROLLS = 15

/** Search's first query: one letter, for a long list of results in every group. */
private const val ANY_WORDS = "a"

/**
 * Opens KJB on the Library, cold or warm. All files access comes first, as the user gives it in Settings: without it KJB
 * shows only its setup screen. The first time, the first run's screens are passed.
 */
fun MacrobenchmarkScope.startToLibrary() {
    allowAllFiles()
    // From Home when a run left the bench app in front; anything else in front is left alone, and KJB starts over it.
    press(GlobalKey.HOME)
    startActivityAndWait()
    find(timeoutMs = 15_000) { label(LIBRARY) || FIRST_RUN.any { label(it) } } ?: return skipped("neither Library nor the first run showed; in front: ${device.currentPackageName}")
    passFirstRun()
    goTo(LIBRARY)
}

/** Library, Songs, flung down three times and back up: the longest list, where first-run jank shows most. */
fun MacrobenchmarkScope.scrollSongs() {
    if (!openSongs()) return
    flingSongs()
    mainList()?.fling(Direction.UP)
}

/** Shows Library, Songs; false when the tab cannot be found. */
fun MacrobenchmarkScope.openSongs(): Boolean = showTab(SONGS)

/** The Songs list flung down three times; the scroll benchmark measures only this. */
fun MacrobenchmarkScope.flingSongs() {
    val list = mainList() ?: return skipped("no song list")
    repeat(3) { list.fling(Direction.DOWN) }
    device.waitForIdle()
}

/** Library, Albums: the first album card opened, its page flung, and Back. */
fun MacrobenchmarkScope.openAnAlbum() {
    if (!showTab(ALBUMS)) return
    val album = onAppElements(timeoutMs = 3_000) { viewIdResourceName == ALBUM_CARD }
        .minWithOrNull(compareBy({ it.visibleBounds.top }, { it.visibleBounds.left }))
        ?: return skipped("no album")
    album.click()
    // The album page has no tabs row; Back only once it shows, or Back would leave KJB.
    if (device.wait(Until.gone(By.text(ALBUMS)), 5_000) != true) return skipped("the album did not open")
    mainList()?.fling(Direction.DOWN)
    press(GlobalKey.BACK)
    device.waitForIdle()
}

/** Library, Playlists, flung; skipped when the user hides that tab. */
fun MacrobenchmarkScope.openPlaylists() {
    if (!showTab(PLAYLISTS)) return
    mainList()?.fling(Direction.DOWN)
    device.waitForIdle()
}

/** Search: a one-letter query typed and its results flung. */
fun MacrobenchmarkScope.search() {
    goTo(SEARCH)
    if (!typeInSearch(ANY_WORDS)) return
    hideKeyboard()
    mainList()?.fling(Direction.DOWN)
    device.waitForIdle()
}

/**
 * Library, Songs, Play, and the player used as people use it: opened from the Now bar, Next and Previous, a drag along the
 * seek bar, the cover swiped to the next song, the lyrics on the cover's back and in full screen, the queue swiped up from
 * its handle and flung, then Pause and the player dragged down by its cover to close. The library is Music/KJB test/ only
 * (the fence), so that is all it ever plays; skipped when it has nothing to play. The cover is never tapped (a double tap
 * loves the song) and no lyrics line or queue row is tapped: nothing is changed but the bench app's own queue position.
 */
fun MacrobenchmarkScope.usePlayer() {
    goTo(LIBRARY)
    if (!openSongs()) return
    // The header's Play, at the top of the list: the highest on screen, never the Now bar's below it.
    val isPlay: AccessibilityNodeInfo.() -> Boolean = { label(PLAY) && isEnabled }
    val play = onAppElements(timeoutMs = 3_000, block = isPlay).minByOrNull { it.visibleBounds.top }
        ?: mainList()?.let { scrollToFind(it, Direction.UP, isPlay) }
        ?: return skipped("nothing to play")
    play.click()
    try {
        // The Now bar, or the player itself if Play opens it.
        val shown = find { contentDescription?.startsWith(OPEN_PLAYER) == true || label(CLOSE_PLAYER) } ?: return skipped("no Now bar")
        if (shown.contentDescription?.startsWith(OPEN_PLAYER) == true) shown.click()
        find { label(CLOSE_PLAYER) } ?: return skipped("the player did not open")
        listOf(NEXT, PREVIOUS).forEach { step ->
            find { label(step) && isEnabled }?.click() ?: skipped("no $step on the player")
            device.waitForIdle()
        }
        // From a third of the song to two thirds: the seek bar follows the finger and seeks on the lift.
        find { label(POSITION) }?.visibleBounds?.let { bar ->
            device.swipe(bar.left + bar.width() / 3, bar.centerY(), bar.left + bar.width() * 2 / 3, bar.centerY(), 30)
            device.waitForIdle()
        } ?: skipped("no seek bar")
        // Sideways across the cover, right to left: the next song's cover slides in and it plays.
        find { contentDescription?.startsWith(COVER) == true }?.visibleBounds?.let { cover ->
            device.swipe(cover.right - cover.width() / 6, cover.centerY(), cover.left + cover.width() / 6, cover.centerY(), 15)
            device.waitForIdle()
        } ?: skipped("no cover to swipe")
        if (find { label(SHOW_LYRICS) }?.click() == null) {
            skipped("no Lyrics chip on the cover")
        } else {
            find { label(FULL_SCREEN) }?.click() ?: skipped("no Full screen on the cover's back")
            if (find { label(LYRICS_CLOSE) } != null) {
                mainList(timeoutMs = 2_000)?.fling(Direction.DOWN)
                find { label(LYRICS_CLOSE) }?.click()
                device.waitForIdle()
            }
            find { contentDescription?.startsWith(SHOW_COVER) == true }?.click() ?: skipped("no way back to the cover")
            device.waitForIdle()
        }
        // Up from the handle under the controls, as people open the queue; its handle leaves the tree while it shows.
        find { contentDescription?.startsWith(OPEN_QUEUE) == true }?.visibleBounds?.let { handle ->
            device.swipe(handle.centerX(), handle.centerY(), handle.centerX(), device.displayHeight / 4, 20)
            if (device.wait(Until.gone(By.descStartsWith(OPEN_QUEUE)), 3_000) == true) {
                mainList(timeoutMs = 2_000)?.fling(Direction.DOWN)
                // Back shuts the queue, not the player.
                press(GlobalKey.BACK)
                device.waitForIdle()
            } else {
                skipped("the queue did not come up")
            }
        } ?: skipped("no queue handle")
        find(timeoutMs = 2_000) { label(PAUSE) }?.click()
        // Down by the cover, as people close it (a mostly downward move on the cover is the player's); Close if it stayed.
        find { contentDescription?.startsWith(COVER) == true }?.visibleBounds?.let { cover ->
            device.swipe(cover.centerX(), cover.top + cover.height() / 4, cover.centerX(), device.displayHeight * 9 / 10, 20)
            device.waitForIdle()
        }
        find(timeoutMs = 2_000) { label(CLOSE_PLAYER) }?.click()
        device.waitForIdle()
    } finally {
        // Silent whatever happened above, by the bench app's own Pause (the player's or the Now bar's), never a media key:
        // with the bench app not playing, Android hands a media key to the last app that played, the user's KJB (phone
        // run 2026-12-02). Macrobenchmark's force-stop after the journeys stops anything still playing.
        find(timeoutMs = 0) { label(PAUSE) }?.click()
    }
}

/**
 * The dock's default items in turn and back, each tap showing a root KJB keeps as it was left (Library's songs are not
 * read again): the kept-root path people take most between pages.
 */
fun MacrobenchmarkScope.switchDock() {
    listOf(PLAYLISTS, SEARCH, TOOLS, LIBRARY, SEARCH, LIBRARY).forEach { goTo(it) }
}

/** Home, then KJB again while it still runs: the warm resume people make many times a day, back where they left it. */
fun MacrobenchmarkScope.homeAndBack() {
    if (!press(GlobalKey.HOME)) return skipped("Home not pressed")
    startActivityAndWait()
    find(timeoutMs = 10_000) { label(LIBRARY) } ?: skipped("KJB did not come back to the Library")
}

/**
 * Tools, then [tool]'s row ([INSIGHTS], [SETTINGS]), scrolled to when out of view: its page opened and flung, and Back.
 * A fresh install has no plays yet, so Insights shows its start; nothing is tapped on either page, so nothing is saved.
 */
fun MacrobenchmarkScope.openTool(tool: String) {
    goTo(TOOLS)
    val row = find(timeoutMs = 3_000) { label(tool) }
        ?: mainList()?.let { list -> scrollToFind(list, Direction.DOWN) { label(tool) } }
        ?: return skipped("no $tool in Tools")
    row.click()
    // Tools' own title goes with it; Back only once the page shows, or Back would leave KJB.
    if (device.wait(Until.gone(By.text(TOOLS)), 5_000) != true) return skipped("$tool did not open")
    mainList()?.fling(Direction.DOWN)
    press(GlobalKey.BACK)
    device.waitForIdle()
}

/** The two global keys the journeys use; [press] is the only way to them. */
enum class GlobalKey { BACK, HOME }

/**
 * Presses [key] only while the bench app is in front, and says whether it did: Back and Home are global keys, and in front
 * of another app (the owner's KJB, opened by hand during a run) they would act on it. The one place in this module that
 * presses them (ProfileKeysTest).
 */
fun MacrobenchmarkScope.press(key: GlobalKey): Boolean {
    val front = device.currentPackageName
    if (front != packageName) return false.also { Log.i(TAG, "$key not pressed: $front in front") }
    when (key) {
        GlobalKey.BACK -> device.pressBack()
        GlobalKey.HOME -> device.pressHome()
    }
    device.waitForIdle()
    return true
}

/**
 * All files access for the app under test, as the user gives it to KJB in Settings: the one grant the journeys make.
 * KJB declares no READ_MEDIA_AUDIO, and its setup screen and library need this access. Given only once [fenced] reads
 * the installed app's own flag as on; otherwise the run stops here, before any grant.
 */
private fun MacrobenchmarkScope.allowAllFiles() {
    check(fenced()) { "$packageName is not fenced to Music/KJB test/ (BuildConfig.TEST_FOLDER_ONLY): no All files access" }
    // User 0 by name: the phone may have a second user (a Secure Folder) the shell cannot reach.
    device.executeShellCommand("appops set --user 0 --uid $packageName MANAGE_EXTERNAL_STORAGE allow")
}

/**
 * Whether the installed app under test lists and changes only Music/KJB test/: its own BuildConfig.TEST_FOLDER_ONLY
 * (data/SharedWrites.kt), read from its APK (benchmarkRelease keeps it through R8, app/benchmark-rules.pro). False when
 * it cannot be read. The APK is read through a class loader of its own, never createPackageContext's: that makes this
 * process depend on the app, so Android kills it with the app at Macrobenchmark's next force-stop (phone run 2026-12-02,
 * "Killing app.lyrify.baselineprofile: stop app.lyrify.bench").
 */
private fun MacrobenchmarkScope.fenced(): Boolean = try {
    val apk = InstrumentationRegistry.getInstrumentation().context.packageManager.getApplicationInfo(packageName, 0).sourceDir
    PathClassLoader(apk, ClassLoader.getSystemClassLoader()).loadClass(APP_BUILD_CONFIG).getField("TEST_FOLDER_ONLY").getBoolean(null)
} catch (e: PackageManager.NameNotFoundException) {
    false.also { Log.w(TAG, "write fence unknown: ${e.javaClass.simpleName}") }
} catch (e: ReflectiveOperationException) {
    false.also { Log.w(TAG, "write fence unknown: ${e.javaClass.simpleName}") }
} catch (e: SecurityException) {
    false.also { Log.w(TAG, "write fence unknown: ${e.javaClass.simpleName}") }
}

/** The first run's screens, each passed by its way on ([FIRST_RUN]) until Library shows; nothing when it already does. */
private fun MacrobenchmarkScope.passFirstRun() {
    repeat(FIRST_RUN.size) {
        if (find(timeoutMs = 0) { label(LIBRARY) } != null) return
        val way = find(timeoutMs = 10_000) { FIRST_RUN.any { label(it) } } ?: return skipped("no way on from a first-run screen")
        val words = FIRST_RUN.first { it == way.text || it == way.contentDescription }
        way.click()
        // The screen slides out after the tap with its words still on it: tapped again then, they are gone before the
        // tap lands (StaleObjectException, phone run 2026-12-02). The next screen's way on is looked for once they go.
        device.wait(Until.gone(By.text(words)), 5_000)
        device.waitForIdle()
    }
    find(timeoutMs = 10_000) { label(LIBRARY) }
}

/**
 * Taps a dock item, closing the keyboard first so the tap lands on KJB. The item's description is its name, then any dot
 * it shows ("Tools, Something needs you", dockItemName in ui/Chrome.kt), on a node beside the clickable one; the item
 * shown has no clickable node at all (a selected tab), and a tap on it shows its root again. By description only, never
 * a page's title or a Library tab (both are text), and the lowest match on screen, the dock.
 */
private fun MacrobenchmarkScope.goTo(dockItem: String) {
    val isItem: AccessibilityNodeInfo.() -> Boolean = { contentDescription?.toString().let { it == dockItem || it?.startsWith("$dockItem, ") == true } }
    // The dock hides while the keyboard shows, and Search's keyboard can come up after its page did: closed before each look.
    val tapped = (1..2).firstNotNullOfOrNull {
        hideKeyboard()
        unlessStale { onAppElements(timeoutMs = 3_000, block = isItem).maxByOrNull { it.visibleBounds.top }?.click() }
    }
    if (tapped == null) return skipped("no $dockItem in the dock")
    device.waitForIdle()
}

/**
 * Shows a Library tab, scrolling the tabs row sideways when it is out of view; false when the tab is hidden. The row is
 * the nearest parent of a tab's name that holds another tab's name too, so never the dock (Playlists may be on it), and
 * found whether or not it scrolls (all tabs fit on a wide screen).
 */
private fun MacrobenchmarkScope.showTab(tab: String): Boolean = unlessStale {
    val isTab: AccessibilityNodeInfo.() -> Boolean = { label(tab) }
    val isAnyTab: AccessibilityNodeInfo.() -> Boolean = { LIBRARY_TABS.any { label(it) } }
    val row = onAppElements(timeoutMs = 3_000, block = isAnyTab)
        .firstNotNullOfOrNull { name -> generateSequence(name.parent) { it.parent }.firstOrNull { it.onElements(timeoutMs = 0, block = isAnyTab).size > 1 } }
        ?: return@unlessStale false.also { skipped("no Library tabs") }
    val button = row.onElementOrNull(timeoutMs = 0, block = isTab)
        ?: scrollToFind(row, Direction.RIGHT, isTab)
        ?: scrollToFind(row, Direction.LEFT, isTab)
        ?: return@unlessStale false.also { skipped("no $tab tab") }
    button.click()
    device.waitForIdle()
    // The pager slides to the tab after the idle: a tap on its page before then lands mid-slide and is lost (the header's
    // Play did nothing, phone run 2026-12-02).
    SystemClock.sleep(TAB_SLIDE_MS)
    true
}

/**
 * Scrolls [list] toward [direction] until a node of KJB's on screen matches [block]; null at the list's end. In place of
 * UiAutomator's scrollToElementOrNull, which throws ElementNotFoundException instead (phone run 2026-12-02).
 */
private fun MacrobenchmarkScope.scrollToFind(list: UiObject2, direction: Direction, block: AccessibilityNodeInfo.() -> Boolean): UiObject2? {
    val app = packageName
    val shown: AccessibilityNodeInfo.() -> Boolean = { this.packageName?.toString() == app && isVisibleToUser && block() }
    repeat(MAX_SCROLLS) {
        list.onElementOrNull(timeoutMs = 0, block = shown)?.let { return it }
        if (!list.scroll(direction, 0.8f)) return list.onElementOrNull(timeoutMs = 1_000, block = shown)
    }
    return null
}

/**
 * Runs [journey] so that it never fails the run: a screen that changed under it (StaleObjectException) or an element that
 * never showed (ElementNotFoundException) is logged as a skip, like every missing screen. The write fence's check is not
 * caught: an unfenced build still stops the run.
 */
fun MacrobenchmarkScope.tolerant(journey: MacrobenchmarkScope.() -> Unit) {
    try {
        journey()
    } catch (e: StaleObjectException) {
        skipped("the screen changed under it (${e.message})")
    } catch (e: ElementNotFoundException) {
        skipped("an element never showed (${e.message})")
    }
}

/**
 * [block], again up to twice more while a node it holds goes stale: the page it read was still sliding in or out (a
 * Library tab's row read while Library came back from Search, phone run 2026-12-02, StaleObjectException).
 */
private fun <T> MacrobenchmarkScope.unlessStale(block: () -> T): T {
    repeat(2) {
        try {
            return block()
        } catch (e: StaleObjectException) {
            Log.i(TAG, "screen moved, again: ${e.message}")
            device.waitForIdle()
        }
    }
    return block()
}

/** Puts [words] in the Search field; false when the screen has none. */
private fun MacrobenchmarkScope.typeInSearch(words: String): Boolean {
    val field = find { isEditable } ?: return false.also { skipped("no search field") }
    field.text = words
    device.waitForIdle()
    return true
}

/** Closes the keyboard when it shows: a swipe over it would type, and Back with none open would leave the screen. */
private fun MacrobenchmarkScope.hideKeyboard() {
    if (windows().any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }) {
        press(GlobalKey.BACK)
        device.waitForIdle()
    }
}

/**
 * The screen's main list: its tallest scrollable, at least a third of the screen high, so never the tabs row, and waited
 * for while the songs load. Flings keep clear of the system's edge gestures.
 */
private fun MacrobenchmarkScope.mainList(timeoutMs: Long = 5_000): UiObject2? {
    val tall = device.displayHeight / 3
    return onAppElements(timeoutMs) { isScrollable && boundsInScreen().height() > tall }
        .maxByOrNull { it.visibleBounds.height() }
        ?.apply { setGestureMargin(device.displayWidth / 5) }
}

/** The first node on screen in KJB's own window that matches [block]; other windows (the keyboard, the system) never count. */
private fun MacrobenchmarkScope.find(timeoutMs: Long = 5_000, block: AccessibilityNodeInfo.() -> Boolean): UiObject2? {
    val app = packageName
    return onElementOrNull(timeoutMs = timeoutMs) { this.packageName?.toString() == app && isVisibleToUser && block() }
}

/** Every node on screen in KJB's own window that matches [block]. */
private fun MacrobenchmarkScope.onAppElements(timeoutMs: Long, block: AccessibilityNodeInfo.() -> Boolean): List<UiObject2> {
    val app = packageName
    return onElements(timeoutMs = timeoutMs) { this.packageName?.toString() == app && isVisibleToUser && block() }
}

/** Whether this node shows [words] or TalkBack reads them: Compose puts a control's words in one or the other. */
private fun AccessibilityNodeInfo.label(words: String): Boolean = textAsString() == words || contentDescription?.toString() == words

private fun skipped(why: String) {
    Log.i(TAG, "journey skipped: $why")
}
