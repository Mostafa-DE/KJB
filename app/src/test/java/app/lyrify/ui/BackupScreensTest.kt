package app.lyrify.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.lyrify.R
import app.lyrify.backup.BackupFixtures
import app.lyrify.backup.RestoreResult
import app.lyrify.backup.Section
import app.lyrify.data.StartedOver
import app.lyrify.data.all
import app.lyrify.settings.DockTab
import app.lyrify.settings.Settings
import app.lyrify.settings.SettingsSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Settings > Backup and the restore summary: the rows, what each counts, and their words. Made-up names only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xxhdpi")
class BackupScreensTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `Start fresh asks first, Cancel keeps every note, and Start fresh in the dialog clears them`() {
        val files = folder.newFolder("files")
        val note = StartedOver(files, "plays.db").apply { mark() }
        show(lost = true) { StartedOver.all(files).forEach { it.clear() } }
        val activity = compose.activity
        val fresh = activity.getString(R.string.backup_start_fresh)
        val asked = activity.getString(R.string.backup_fresh_title)

        compose.onNodeWithText(fresh).performClick()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText(asked).assertExists()
        compose.onNodeWithText(activity.getString(R.string.backup_fresh_line)).assertExists()
        compose.onNodeWithText(activity.getString(R.string.restore_cancel)).performClick()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText(asked).assertDoesNotExist()
        assertTrue(note.pending)

        compose.onNodeWithText(fresh).performClick()
        compose.mainClock.advanceTimeBy(1_000)
        // The dialog's own Start fresh, the last of the two.
        compose.onAllNodesWithText(fresh).onLast().performClick()
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertFalse(note.pending)
    }

    @Test
    fun `Settings, Backup says under Back up now that past Camps aren't in the backup`() = assertCampsLine(lost = false)

    @Test
    fun `it says so too while a store's data could not be read`() = assertCampsLine(lost = true)

    private fun assertCampsLine(lost: Boolean) {
        show(lost)
        val line = compose.onNodeWithText("Backups don't include your past Camps.").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(line.top >= compose.onNodeWithText("Back up now").getUnclippedBoundsInRoot().bottom)
        // The row, after the notice's own Restore.
        assertTrue(line.bottom <= compose.onAllNodesWithText("Restore").onLast().getUnclippedBoundsInRoot().top)
    }

    @Test
    fun `Settings, Backup has Back up now, Restore and Automatic backup, each wired to its action`() {
        val settings = File("src/main/java/app/lyrify/ui/AndroidSettings.kt").readText()
        val shell = File("src/main/java/app/lyrify/ui/AndroidShell.kt").readText()
        val screens = File("src/main/java/app/lyrify/ui/BackupScreens.kt").readText()

        listOf(
            "SettingsSection.BACKUP -> SettingsSectionCard(at, sections)",
            "SettingItem.BACKUP_NOW, first = !backup.lost, onClick = backup.backUpNow",
            "SettingItem.RESTORE, onClick = backup.restore",
            "SettingItem.AUTO_BACKUP, stringResource(R.string.set_auto_backup_detail), settings.backup.automatic, onSwitch = backup.setAutomatic",
        ).forEach { assertTrue(it, settings.contains(it)) }
        // The rows are drawn from their items (SettingsSearch.kt), which hold their titles.
        assertEquals(listOf("Back up now", "Restore", "Automatic backup"), listOf(SettingItem.BACKUP_NOW, SettingItem.RESTORE, SettingItem.AUTO_BACKUP).map { sharedWords(it.title) })
        assertTrue(shell.contains("rememberBackupActions {"))
        // The stub is gone: the save dialog (or a folder), the open dialog and the folder for automatic backup.
        assertFalse(screens.contains("Milestone B2 replaces this body"))
        listOf("ActivityResultContracts.CreateDocument(", "ActivityResultContracts.OpenDocument(", "ActivityResultContracts.OpenDocumentTree(").forEach { assertTrue(it, screens.contains(it)) }
    }

    @Test
    fun `while a store's data could not be read, Backup says so first, with Start fresh and Restore, in plain words`() {
        val settings = File("src/main/java/app/lyrify/ui/AndroidSettings.kt").readText()
        val screens = File("src/main/java/app/lyrify/ui/BackupScreens.kt").readText()

        listOf(
            "if (backup.lost) {",
            "stringResource(R.string.backup_lost_title)",
            "Text(stringResource(R.string.backup_lost_line))",
            "LyrifyButton(stringResource(R.string.backup_start_fresh), onClick = { sheet = AndroidSettingsSheet.START_FRESH }",
            "LyrifyButton(stringResource(R.string.restore_button), onClick = backup.restore",
        ).forEach { assertTrue(it, settings.contains(it)) }
        // Looked for off the main thread as Settings opens and after a restore; Start fresh clears every note.
        assertTrue(screens.contains("lost.value = withContext(Dispatchers.IO) { StartedOver.all(app.filesDir).isNotEmpty() }"))
        assertTrue(screens.contains("withContext(Dispatchers.IO + NonCancellable) { AppBackupStores(app).startFresh() }"))
        // A note kept (its store still reads as none, or it could not be deleted) keeps the notice: it still leaves its
        // store out of backups.
        assertTrue(screens.contains("lost.value = left.isNotEmpty()"))
        assertEquals("Some of your data could not be read", strings()["backup_lost_title"])
        assertEquals("Older backups are being kept. Restore from a backup to get it back, or start fresh.", strings()["backup_lost_line"])
        assertEquals("Start fresh", strings()["backup_start_fresh"])
        assertEquals("Start fresh?", strings()["backup_fresh_title"])
        assertEquals("Older backups will be cleaned up again as usual, so the data that could not be read may not come back.", strings()["backup_fresh_line"])
        assertEquals("Restore", strings()["restore_button"])
    }

    @Test
    fun `the summary lists each section the backup holds with what it counts`() {
        assertEquals(
            listOf(
                RestoreRow(Section.PLAYLISTS, 2, 4),
                RestoreRow(Section.QUEUES, 3, null),
                RestoreRow(Section.PLAYS, 3, null),
                RestoreRow(Section.BOOKMARKS, 2, 1),
                RestoreRow(Section.EQUALIZER, 2, 1),
                RestoreRow(Section.LYRICS, 3, null),
                RestoreRow(Section.SETTINGS, null, null),
                RestoreRow(Section.TONES, 1, null),
                RestoreRow(Section.DUPLICATES, 1, null),
                RestoreRow(Section.COVERS, 2, null),
                RestoreRow(Section.NAMES, 1, null),
                RestoreRow(Section.SEARCHES, 2, null),
                RestoreRow(Section.BOOKS, 2, null),
                // Time in books: no count, which would be of listening sessions.
                RestoreRow(Section.BOOK_PLAYS, null, null),
                // Downloads: those saved and not saved; the one waiting never goes in.
                RestoreRow(Section.DOWNLOADS, 2, null),
            ),
            restoreRows(BackupFixtures.contents()),
        )
    }

    @Test
    fun `a section skipped or not in the backup has no row`() {
        val contents = BackupFixtures.contents().copy(plays = null, tooNew = listOf(Section.PLAYS), settings = null)

        assertEquals(Section.entries - Section.PLAYS - Section.SETTINGS, restoreRows(contents).map { it.section })
    }

    @Test
    fun `labels are three words or fewer, the unreadable line is the spec's, and no text has an em-dash`() {
        val labels = listOf(
            "backup_saved", "backup_not_saved", "backup_folder_refused", "restore_title", "restore_button", "restore_cancel",
            "restore_close", "restore_done", "restore_partly", "restore_missing_title", "backup_start_fresh",
        ) + Section.entries.map { "restore_section_${it.key}" }
        labels.forEach { assertTrue(it, strings()[it]?.let { label -> label.split(' ').size <= 3 } == true) }
        // The spec's own words, a short sentence.
        assertEquals("Couldn't read this backup", strings()["backup_unreadable"])
        assertEquals("Lyrics choices", strings()["restore_section_lyrics"])
        assertTrue(strings()["restore_undo"]?.contains("Undo history") == true)
        // Downloads' settings replace the phone's too; the downloads themselves are added.
        assertTrue(strings()["restore_merge"]?.startsWith("Settings, Downloads' settings, Repeat and the equalizer replace yours. Everything else is added") == true)
        assertFalse(FILE.readText().contains('\u2014'))
        assertFalse(File("src/main/java/app/lyrify/ui/BackupScreens.kt").readText().contains('\u2014'))
    }

    @Test
    fun `a restore that left places, bookmarks or past Camps out, or failed a part, says so in a sheet, the limit named`() {
        assertTrue(complete(RestoreResult(listOf(Section.PLAYS), emptyList())))
        assertFalse(complete(RestoreResult(listOf(Section.PLAYS), listOf(Section.QUEUES))))
        assertFalse(complete(RestoreResult(listOf(Section.BOOKMARKS), emptyList(), placesLeftOut = 3)))
        assertFalse(complete(RestoreResult(listOf(Section.BOOKMARKS), emptyList(), bookmarksLeftOut = 1)))
        assertFalse(complete(RestoreResult(listOf(Section.PLAYS), emptyList(), campsLeftOut = 2)))
        assertEquals("3 places not restored, the limit is reached.", plural("restore_places_full")["other"]?.format("3"))
        assertEquals("1 place not restored, the limit is reached.", plural("restore_places_full")["one"]?.format("1"))
        assertEquals("3 bookmarks not restored, the limit is reached.", plural("restore_bookmarks_full")["other"]?.format("3"))
        assertEquals("1 bookmark not restored, the limit is reached.", plural("restore_bookmarks_full")["one"]?.format("1"))
        assertEquals("3 past Camps not restored, the limit is reached.", plural("restore_camps_full")["other"]?.format("3"))
        assertEquals("1 past Camp not restored, the limit is reached.", plural("restore_camps_full")["one"]?.format("1"))
    }

    @Test
    fun `after a restore one summary lists each part with what it brought back, and the songs not found on your phone`() {
        val result = RestoreResult(
            listOf(Section.PLAYLISTS, Section.QUEUES, Section.SETTINGS, Section.TONES),
            emptyList(),
            counts = mapOf(Section.PLAYLISTS to 6, Section.QUEUES to 4, Section.SETTINGS to 0, Section.TONES to 0),
            notFound = 12,
        )

        assertEquals(listOf(Section.PLAYLISTS to 6, Section.QUEUES to 4, Section.SETTINGS to null, Section.TONES to 0), restoredRows(result))
        // Time in books counts nothing either: its count would be of listening sessions.
        assertEquals(listOf(Section.BOOK_PLAYS to null), restoredRows(RestoreResult(listOf(Section.BOOK_PLAYS), emptyList(), counts = mapOf(Section.BOOK_PLAYS to 2))))
        assertEquals("12 songs not found on your phone", plural("restore_not_found")["other"]?.format("12"))
        assertEquals("1 song not found on your phone", plural("restore_not_found")["one"]?.format("1"))
        assertEquals("2 tones not restored: their files or their songs aren't on your phone.", plural("restore_tones_missing")["other"]?.replace("\\'", "'")?.format("2"))
        assertEquals("Start when connected: pick Harbour Buds again in Settings. Android links each device to one phone.", strings()["restore_pick_again"]?.format("Harbour Buds"))
    }

    /** Settings, opened at Backup. */
    private fun show(lost: Boolean, startFresh: () -> Unit = {}) {
        compose.setContent {
            val nav = remember { Navigator(NavState.start(DockTab.LIBRARY)) }
            CompositionLocalProvider(LocalNavigator provides nav, LocalToasts provides remember { ToastState() }) {
                LyrifyTheme {
                    AndroidSettingsScreen(
                        settings = Settings(),
                        onChange = {},
                        grants = Grants(Access(notifications = true, allFiles = true), unrestricted = true, {}, {}, {}),
                        ai = AiState(null, newEnough = true, models = null, enabled = false, progress = null, hold = null, pluggedIn = true, unrestricted = true, stopping = false),
                        aiActions = AiActions({}, {}, {}, {}, { "" }),
                        backup = BackupActions({}, {}, {}, {}, lost = lost, startFresh = startFresh),
                        versionName = "4.4",
                        onOpen = {},
                        section = SettingsSection.BACKUP,
                        onBack = {},
                    )
                }
            }
        }
    }

    private fun plural(name: String): Map<String, String> {
        val body = Regex("""<plurals name="$name">([\s\S]*?)</plurals>""").find(FILE.readText())?.groupValues?.get(1).orEmpty()
        return Regex("""<item quantity="(\w+)">([^<]*)</item>""").findAll(body).associate { it.groupValues[1] to it.groupValues[2] }
    }

    @Test
    fun `every section has its label`() {
        Section.entries.forEach { assertTrue(it.key, strings().containsKey("restore_section_${it.key}")) }
        assertEquals(Section.entries.size, Section.entries.map(::sectionLabel).distinct().size)
        assertEquals("Books", strings()["restore_section_books"])
    }

    @Test
    fun `Huddle's friends restore with no passphrase when the backup holds them plain, and the passphrase row says what it locks`() {
        val screens = File("src/main/java/app/lyrify/ui/BackupScreens.kt").readText()
        val huddle = File("../shared-ui/src/commonMain/kotlin/app/lyrify/ui/HuddleScreen.kt").readText()
        // The passphrase field only for friends locked with one; a plain part restores as it is, and says so if it cannot.
        // Whether it is locked is read with the backup, off the main thread: the part may be megabytes.
        assertTrue(screens.contains("withContext(Dispatchers.Default) { read.contents.huddle?.let(HuddleBackup::locked) == true }"))
        assertFalse(screens.contains("remember(contents) { contents.huddle?.let(HuddleBackup::locked)"))
        assertTrue(screens.contains("locked = sheet.locked,"))
        assertTrue(huddle.contains("if (checked && locked) PassphraseField("))
        assertTrue(huddle.contains("if (wrong) Text(stringResource(if (locked) Res.string.huddle_restore_wrong else Res.string.huddle_restore_failed)"))
        // Huddle is always in backups: the row is the passphrase's, and says what it locks.
        assertTrue(huddle.contains("MenuRow(stringResource(Res.string.huddle_passphrase_title), glyph(Glyph.LOCK), detail = stringResource(if (state.backupKey != null) Res.string.huddle_backup_on else Res.string.huddle_backup_off)"))
        val texts = Regex("""<string name="([^"]+)">([^<]*)</string>""").findAll(File("../shared-ui/src/commonMain/composeResources/values/strings_huddle.xml").readText())
            .associate { it.groupValues[1] to it.groupValues[2].replace("\\'", "'") }
        assertFalse(texts.containsKey("huddle_backup"))
        assertEquals("On. Backups lock your friends and keys", texts["huddle_backup_on"])
        // Plainly what it does: it locks them; without it, the file holds them readable.
        assertEquals("Off. Anyone with your backup file can read your friends and keys", texts["huddle_backup_off"])
        assertEquals(
            "Locks your friends and their keys in your backups. Without one, anyone with the backup file can read them. Your songs, playlists, plays, searches and settings are never locked. You need the passphrase to bring your friends back on a new phone. KJB can't show it to you again.",
            texts["huddle_passphrase_text"],
        )
        assertEquals("Your backups now lock your friends", texts["huddle_passphrase_saved"])
        assertEquals("Couldn't bring back your Huddle friends. Try again, or untick Huddle friends.", texts["huddle_restore_failed"])
        assertFalse(texts.values.any { it.contains('\u2014') })
    }

    private fun strings(): Map<String, String> =
        Regex("""<string name="([^"]+)">([^<]*)</string>""").findAll(FILE.readText()).associate { it.groupValues[1] to it.groupValues[2].replace("\\'", "'") }

    private companion object {
        /** Unit tests run in the module's folder. */
        val FILE = File("src/main/res/values/strings_backup.xml")
    }
}
