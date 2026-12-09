package app.lyrify.reading

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 13.9's decision table (lyrify-bench handoff/readalong/reader-design-r12a.md): every combination of its generator axes
 * on Wren's phone (this device), with an unlisted remote (Wren's old phone, a restored id) and a second remote (Wren's
 * tablet, listed when sync is on). [expectedPlace] and [expectedPresence] are written from the A and B tables, the R4
 * rule and N1, never from [Shelf]'s code.
 */
class PlaceTableTest {
    enum class Report { FRESH, STALE, FALSE }

    enum class Who { MINE, MINE_OTHER, UNLISTED, SECOND }

    enum class Renamed { NONE, THIS, R1_REMOTE }

    enum class Action { OPEN, UNDO, START_OVER }

    enum class Shape { ONE, GROUP_LOW, GROUP_HIGH }

    /** This device's row on the place member (axis 2). */
    data class Mine(val placed: Boolean, val report: Report)

    /** A row with `fileHere` true or false: this device's on the other member (axis 3), or a remote's first (axes 4, 5). */
    data class Row(val placed: Boolean, val fileHere: Boolean)

    /** A remote's second row, place-less, on the other member of a group; [newer] its report against the first's when both say true. */
    data class Second(val fileHere: Boolean, val newer: Boolean)

    data class Remote(val first: Row?, val second: Second?)

    data class Axes(
        val files: Boolean,
        val mine: Mine?,
        val mineOther: Row?,
        val unlisted: Remote,
        val second: Remote,
        val order: List<Who>,
        val renamed: Renamed,
        val shape: Shape,
        val sync: Boolean,
        val action: Action,
    ) {
        val members: List<ShelfId> get() = if (shape == Shape.ONE) listOf(LOW) else listOf(LOW, HIGH)
        val placeMember: ShelfId get() = if (shape == Shape.GROUP_HIGH) HIGH else LOW
        val otherMember: ShelfId get() = if (shape == Shape.GROUP_HIGH) LOW else HIGH
    }

    /** The A table's result, its last column for files not here, and N1's names. */
    data class PlaceResult(val openAt: Place?, val toast: String?, val undo: Place?, val lines: List<Pair<String, Place>>)

    @Test
    fun `one record, every combination`() {
        assertTrue(walk(Shape.ONE) > 1_000)
    }

    @Test
    fun `two-member groups with the place member the lower id, every combination`() {
        assertTrue(walk(Shape.GROUP_LOW) > 100_000)
    }

    @Test
    fun `two-member groups with the place member the higher id, every combination`() {
        assertTrue(walk(Shape.GROUP_HIGH) > 100_000)
    }

    @Test
    fun `the tablet's file goes and comes back, and the phone with its own file gone shows On your tablet only while it is there`() {
        Shape.entries.forEach { shape ->
            val axes = Axes(false, Mine(true, Report.FALSE), null, Remote(null, null), Remote(Row(true, true), null), listOf(Who.MINE, Who.SECOND), Renamed.NONE, shape, true, Action.OPEN)
            val members = axes.members
            val phone = Shelf(records = records(members), parts = parts(members, axes.placeMember), places = mineRows(axes).associateBy { it.recordId to it.device }, devices = mapOf(PHONE to device(PHONE, "Wren's phone")))
            val tablet = remoteShelf(axes)
            val tabletClock = ShelfClock(TABLET, NOW, { NOW })
            val savedAts = phone.mergedWith(tablet).places.values.associate { (it.recordId to it.device) to it.savedAt }

            val gone = tablet.reported(members, TABLET, null, tabletClock)
            val phoneAfterGone = phone.mergedWith(gone)
            assertEquals(emptyList<OnDevice>(), phoneAfterGone.onYour(members, PHONE, setOf(PHONE, TABLET), false))

            val back = gone.reported(members, TABLET, gone.placePath(members, setOf("audio:1")), tabletClock)
            assertEquals(true, back.places.getValue(axes.placeMember to TABLET).fileHere)
            val phoneAfterBack = phoneAfterGone.mergedWith(back)
            assertEquals(listOf("Wren's tablet" to NOW), phoneAfterBack.onYour(members, PHONE, setOf(PHONE, TABLET), false).map { it.name to it.checkedAt })

            listOf(phoneAfterGone, phoneAfterBack).forEach { shelf ->
                assertEquals(savedAts, shelf.places.values.associate { (it.recordId to it.device) to it.savedAt })
                assertEquals(placeOf(Who.SECOND), shelf.groupPlace(members)?.place)
            }
        }
    }

    @Test
    fun `the phone's row 8 days old and true is refreshed by a read, and a read the next day writes nothing`() {
        Shape.entries.forEach { shape ->
            val axes = Axes(true, Mine(true, Report.STALE), null, Remote(null, null), Remote(null, null), listOf(Who.MINE), Renamed.NONE, shape, false, Action.OPEN)
            val members = axes.members
            var now = NOW
            val clock = ShelfClock(PHONE, NOW, { now })
            val phone = Shelf(records = records(members), parts = parts(members, axes.placeMember), places = mineRows(axes).associateBy { it.recordId to it.device })

            val read = phone.reported(members, PHONE, phone.placePath(members, setOf("audio:1")), clock)
            assertEquals(true to NOW, read.places.getValue(axes.placeMember to PHONE).let { it.fileHere to it.reportedAt })
            now += DAY_MS
            assertEquals(read, read.reported(members, PHONE, read.placePath(members, setOf("audio:1")), clock))
        }
    }

    @Test
    fun `R1 with an equal at, the lower unsigned id is R1 in both merge orders`() {
        // As signed longs 0x80... is below 0x7f...; as unsigned bytes it is above.
        val low = ShelfId("7f" + "ff".repeat(15))
        val high = ShelfId("80" + "00".repeat(15))
        val at = NOW - DAY_MS
        val fromLow = Shelf(places = mapOf((LOW to low) to DevicePlace(LOW, low, Place.Audio("audio:1", 10), Stamp(at, low), true, at, Stamp(at, low))))
        val fromHigh = Shelf(places = mapOf((LOW to high) to DevicePlace(LOW, high, Place.Audio("audio:1", 20), Stamp(at, high), true, at, Stamp(at, high))))

        listOf(fromLow.mergedWith(fromHigh), fromHigh.mergedWith(fromLow)).forEach { merged ->
            assertEquals(low, merged.groupPlace(listOf(LOW))?.device)
            assertEquals(Place.Audio("audio:1", 10), merged.opened(listOf(LOW), high, true).place)
        }
    }

    @Test
    fun `a toast for a device with no devices row names Another device`() {
        val row = DevicePlace(LOW, TABLET, Place.Audio("audio:1", 10), Stamp(NOW - DAY_MS, TABLET), true, NOW - DAY_MS, Stamp(NOW - DAY_MS, TABLET))
        val shelf = Shelf(places = mapOf((LOW to TABLET) to row))

        assertEquals(ANOTHER_DEVICE, shelf.opened(listOf(LOW), PHONE, true).from)
        assertEquals(listOf(ANOTHER_DEVICE), shelf.placesList(listOf(LOW)).map { it.name })
    }

    /** Runs every combination of [shape]; returns how many ran. */
    fun walk(shape: Shape): Int {
        var ran = 0
        val group = shape != Shape.ONE
        val mines = listOf<Mine?>(null) + listOf(false, true).flatMap { placed -> Report.entries.map { Mine(placed, it) } }
        val rows = listOf<Row?>(null) + listOf(false, true).flatMap { placed -> listOf(true, false).map { Row(placed, it) } }
        val remotes = rows.flatMap { first ->
            if (!group) {
                listOf(Remote(first, null))
            } else {
                listOf(Remote(first, null), Remote(first, Second(false, false))) +
                    if (first?.fileHere == true) listOf(true, false).map { Remote(first, Second(true, it)) } else listOf(Remote(first, Second(true, false)))
            }
        }
        for (files in listOf(true, false)) for (mine in mines) for (mineOther in if (group) rows else listOf(null)) for (unlisted in remotes) for (second in remotes) {
            val placed = listOfNotNull(Who.MINE.takeIf { mine?.placed == true }, Who.MINE_OTHER.takeIf { mineOther?.placed == true }, Who.UNLISTED.takeIf { unlisted.first?.placed == true }, Who.SECOND.takeIf { second.first?.placed == true })
            for (order in permutations(placed)) for (renamed in Renamed.entries) for (sync in listOf(false, true)) for (action in Action.entries) {
                val axes = Axes(files, mine, mineOther, unlisted, second, order, renamed, shape, sync, action)
                if (action == Action.UNDO && expectedPlace(axes).undo == null) continue
                try {
                    check(axes)
                } catch (e: AssertionError) {
                    throw AssertionError("$axes: ${e.message}", e)
                }
                ran++
            }
        }
        return ran
    }

    private fun check(axes: Axes) {
        val members = axes.members
        val local = Shelf(records = records(members), parts = parts(members, axes.placeMember), places = mineRows(axes).associateBy { it.recordId to it.device }, devices = mapOf(PHONE to device(PHONE, "Wren's phone")))
        val remote = remoteShelf(axes)
        val merged = local.mergedWith(remote)
        assertEquals(merged, remote.mergedWith(local))
        assertEquals(merged, merged.mergedWith(remote).mergedWith(local))
        val clock = ShelfClock(PHONE, NOW - DAY_MS, { NOW })
        merged.stamps().forEach { clock.saw(it.at) }
        val named = if (axes.renamed == Renamed.THIS) merged.renamed(PHONE, "Wren's new phone", clock) else merged
        assertEquals(setOf(PHONE).takeIf { axes.renamed == Renamed.THIS } ?: emptySet<ShelfId>(), named.devices.filter { it.value != merged.devices[it.key] }.keys)

        val pathMember = if (axes.files) named.placePath(members, setOf("audio:1")) else null
        assertEquals(axes.placeMember.takeIf { axes.files }, pathMember)
        val read = named.reported(members, PHONE, pathMember, clock)
        val listed = if (axes.sync) setOf(PHONE, TABLET) else setOf(PHONE)

        // Presence: W2 against the B table, and no presence write moves a place.
        val expected = expectedPresence(axes)
        assertEquals(expected.first, read.places.values.filter { it.device == PHONE }.associate { (it.recordId) to Triple(it.fileHere, it.reportedAt, it.place) })
        named.places.forEach { (key, row) -> read.places[key]?.let { assertEquals(row.place to row.savedAt, it.place to it.savedAt) } }
        read.places.filter { it.key !in named.places }.values.forEach { assertNull(it.savedAt) }
        assertEquals(named.places.filterKeys { it.second != PHONE }, read.places.filterKeys { it.second != PHONE })
        assertEquals(expected.second, read.onYour(members, PHONE, listed, axes.files).map { it.name to it.checkedAt })

        // Place: open-at, the toast and its Undo, the Places list.
        val place = expectedPlace(axes)
        val opened = read.opened(members, PHONE, axes.files)
        assertEquals(place.openAt, opened.place)
        assertEquals(place.toast, opened.from)
        assertEquals(place.undo, opened.undo)
        assertEquals(place.lines, read.placesList(members).map { it.name to it.place })

        val newest = read.places.values.mapNotNull { it.savedAt }.maxOrNull()
        when (axes.action) {
            Action.OPEN -> Unit
            Action.UNDO -> {
                val after = read.moved(members, PHONE, pathMember, place.undo!!, clock)
                val row = movedRow(axes, read, after, place.undo)
                assertTrue(newest == null || row.savedAt!! > newest)
                listOf(after.mergedWith(remote), remote.mergedWith(after)).forEach { assertEquals(row, it.groupPlace(members)) }
            }
            Action.START_OVER -> {
                val after = read.startedOver(members, PHONE, pathMember, START, clock)
                val row = movedRow(axes, read, after, START)
                assertTrue(newest == null || row.savedAt!! > newest)
                members.forEach { assertNull(after.records.getValue(it).finishedAt) }
                assertEquals(row, after.groupPlace(members))
            }
        }
    }

    /** The one W1 row an action writes: on the place member (13.5's term), with [place], presence as W1 says; nothing else moved. */
    private fun movedRow(axes: Axes, before: Shelf, after: Shelf, place: Place): DevicePlace {
        val target = when {
            axes.files -> axes.placeMember
            else -> axes.order.lastOrNull { it == Who.MINE || it == Who.MINE_OTHER }?.let { if (it == Who.MINE) axes.placeMember else axes.otherMember } ?: axes.members.min()
        }
        val changed = after.places.filter { before.places[it.key] != it.value }
        assertEquals(setOf(target to PHONE), changed.keys)
        val row = changed.getValue(target to PHONE)
        val old = before.places[target to PHONE]
        assertEquals(place, row.place)
        val presence = when {
            axes.files -> true to NOW
            old != null -> old.fileHere to old.reportedAt
            else -> false to NOW
        }
        assertEquals(presence, row.fileHere to row.reportedAt)
        assertTrue(old == null || row.stamp > old.stamp)
        return row
    }

    /** The A table (with its last column for files not here) and N1. */
    private fun expectedPlace(axes: Axes): PlaceResult {
        val r1 = axes.order.lastOrNull()
        val toastRow = when (r1) {
            null, Who.MINE, Who.MINE_OTHER -> false
            Who.UNLISTED, Who.SECOND -> true
        }
        val prior = axes.order.lastOrNull { it == Who.MINE || it == Who.MINE_OTHER }
        val toast = if (toastRow && axes.files) nameOf(axes, deviceOf(r1!!)) else null
        val lines = axes.order.reversed().distinctBy(::deviceOf).map { nameOf(axes, deviceOf(it)) to placeOf(it) }
        return PlaceResult(r1?.let(::placeOf), toast, prior?.let(::placeOf)?.takeIf { toast != null }, lines)
    }

    /** The B table and the R4 rule: this device's rows by member after the read, and R4's lines. */
    private fun expectedPresence(axes: Axes): Pair<Map<ShelfId, Triple<Boolean, Long, Place?>>, List<Pair<String, Long>>> {
        val mine = mutableMapOf<ShelfId, Triple<Boolean, Long, Place?>>()
        axes.mine?.let { mine[axes.placeMember] = Triple(it.report != Report.FALSE, reportOf(it.report), Who.MINE.takeIf { _ -> it.placed }?.let(::placeOf)) }
        axes.mineOther?.let { mine[axes.otherMember] = Triple(it.fileHere, if (it.fileHere) NOW - 2 * DAY_MS else NOW - 4 * DAY_MS, Who.MINE_OTHER.takeIf { _ -> it.placed }?.let(::placeOf)) }
        if (axes.files) {
            val row = mine[axes.placeMember]
            when {
                row == null -> mine[axes.placeMember] = Triple(true, NOW, null) // B1
                axes.mine!!.report == Report.FALSE || axes.mine.report == Report.STALE -> mine[axes.placeMember] = Triple(true, NOW, row.third) // B2, B3
                else -> Unit // B4
            }
        } else {
            mine.replaceAll { _, row -> if (row.first) Triple(false, NOW, row.third) else row } // B5, B6
        }
        val r4 = if (axes.files || !axes.sync) {
            emptyList()
        } else {
            listOfNotNull(
                axes.second.first?.takeIf { it.fileHere }?.let { NOW - 2 * DAY_MS },
                axes.second.second?.takeIf { it.fileHere }?.let { if (it.newer) NOW - DAY_MS else NOW - 6 * DAY_MS },
            ).maxOrNull()?.let { listOf(nameOf(axes, TABLET) to it) } ?: emptyList()
        }
        return mine to r4
    }

    private fun mineRows(axes: Axes): List<DevicePlace> = listOfNotNull(
        axes.mine?.let { row(axes.placeMember, PHONE, if (it.placed) savedAt(axes, Who.MINE) else null, Who.MINE, it.report != Report.FALSE, reportOf(it.report)) },
        axes.mineOther?.let { row(axes.otherMember, PHONE, if (it.placed) savedAt(axes, Who.MINE_OTHER) else null, Who.MINE_OTHER, it.fileHere, if (it.fileHere) NOW - 2 * DAY_MS else NOW - 4 * DAY_MS) },
    )

    private fun remoteShelf(axes: Axes): Shelf {
        val rows = listOf(Who.UNLISTED to axes.unlisted, Who.SECOND to axes.second).flatMap { (who, remote) ->
            val device = deviceOf(who)
            listOfNotNull(
                remote.first?.let { row(axes.placeMember, device, if (it.placed) savedAt(axes, who) else null, who, it.fileHere, if (it.fileHere) NOW - 2 * DAY_MS else NOW - 5 * DAY_MS) },
                remote.second?.let { row(axes.otherMember, device, null, who, it.fileHere, if (it.fileHere && it.newer) NOW - DAY_MS else NOW - 6 * DAY_MS) },
            )
        }
        val renamedRemote = if (axes.renamed == Renamed.R1_REMOTE) deviceOf(axes.order.lastOrNull()?.takeIf { it == Who.UNLISTED } ?: Who.SECOND) else null
        val devices = listOf(OLD_PHONE, TABLET).associateWith { device(it, NAMES.getValue(it)) }.mapValues { (id, row) ->
            if (id == renamedRemote) row.copy(name = "${row.name}, renamed", stamp = Stamp(NOW - 1_000, id)) else row
        }
        return Shelf(records = records(axes.members), parts = parts(axes.members, axes.placeMember), places = rows.associateBy { it.recordId to it.device }, devices = devices)
    }

    private fun row(member: ShelfId, device: ShelfId, savedAt: Stamp?, who: Who, fileHere: Boolean, reportedAt: Long) =
        DevicePlace(member, device, savedAt?.let { placeOf(who) }, savedAt, fileHere, reportedAt, Stamp(maxOf(savedAt?.at ?: 0, reportedAt), device))

    private fun savedAt(axes: Axes, who: Who) = Stamp(NOW - 10 * DAY_MS + axes.order.indexOf(who) * HOUR_MS, deviceOf(who))

    private fun records(members: List<ShelfId>) = members.associateWith {
        ShelfRecord(it, JsonObject(mapOf("kind" to JsonPrimitive("AUDIOBOOK"), "finishedAt" to JsonPrimitive(NOW - 30 * DAY_MS))), mapOf("finishedAt" to Stamp(NOW - 30 * DAY_MS, TABLET)))
    }

    /** The group's first part (`audio:1`) on the place member, the second on the other. */
    private fun parts(members: List<ShelfId>, placeMember: ShelfId) = members.associate { member ->
        val key = if (member == placeMember) "audio:1" else "audio:2"
        (member to key) to RecordPart(member, key, JsonObject(mapOf("index" to JsonPrimitive(if (member == placeMember) 0 else 1), "length" to JsonPrimitive(600_000))), emptyMap())
    }

    private fun device(id: ShelfId, name: String) = ShelfDevice(id, name, "PHONE", Stamp(NOW - 100 * DAY_MS, id))

    private fun nameOf(axes: Axes, device: ShelfId): String {
        val renamedRemote = deviceOf(axes.order.lastOrNull()?.takeIf { it == Who.UNLISTED } ?: Who.SECOND)
        return when {
            device == PHONE && axes.renamed == Renamed.THIS -> "Wren's new phone"
            device == renamedRemote && axes.renamed == Renamed.R1_REMOTE -> "${NAMES.getValue(device)}, renamed"
            else -> NAMES.getValue(device)
        }
    }

    private fun reportOf(report: Report): Long = when (report) {
        Report.FRESH -> NOW - DAY_MS
        Report.STALE -> NOW - 8 * DAY_MS
        Report.FALSE -> NOW - 3 * DAY_MS
    }

    private fun deviceOf(who: Who): ShelfId = when (who) {
        Who.MINE, Who.MINE_OTHER -> PHONE
        Who.UNLISTED -> OLD_PHONE
        Who.SECOND -> TABLET
    }

    private fun placeOf(who: Who): Place = Place.Audio("audio:1", 60_000L * (who.ordinal + 1))

    private fun <T> permutations(items: List<T>): List<List<T>> = if (items.size <= 1) listOf(items) else items.flatMap { item -> permutations(items - item).map { listOf(item) + it } }

    companion object {
        const val NOW = 1_800_000_000_000L
        const val HOUR_MS = 60 * 60 * 1000L
        val LOW = ShelfId("1" + "0".repeat(31))
        val HIGH = ShelfId("2" + "0".repeat(31))
        val PHONE = ShelfId("a1".repeat(16))
        val OLD_PHONE = ShelfId("a2".repeat(16))
        val TABLET = ShelfId("a3".repeat(16))
        val NAMES = mapOf(PHONE to "Wren's phone", OLD_PHONE to "Wren's old phone", TABLET to "Wren's tablet")
        val START: Place = Place.Audio("audio:1", 0)
    }
}
