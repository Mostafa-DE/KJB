#!/usr/bin/env python3
"""Compares copies of KJB's own files (release checks 2 and 3). Exit 1 when something of the user's is lost or changed.

compare.py same <before> <after>            every file byte for byte
compare.py kept <old1> <old2> <new>         every value of old2 is in new; more may be in new, but no file 4.7.1 isn't known to begin
compare.py once <old2> <new2>                What's new counts as seen by each version, and the settings file has its version, before and after
compare.py books <old2> <new2>               two readings: the finished, the started-over and the half-heard book, each as filled
compare.py ended <new>                      a reading after a song ended the half-heard book's queue: the books as filled, the player at the book's place
compare.py reached <old>                    the same reading from 4.7.0, not judged: does it end elsewhere, as the case asks?
compare.py read <old1> <old2> <new>         the readings of Read470Test (a backup and huddle.json) hold the same
compare.py restored <by 4.7.0> <by another> <plain|locked> <old|new>
                                            two restored phones: as read, but for what is the phone's own; the second one's
                                            backup is plain or has a passphrase, and is by 4.7.0 or by the new version
compare.py planted-restored <by 4.7.0> <old, locked> <new, locked>
                                            the planted faults, for `restored`
compare.py sealed <backup> <plain|locked>   whether the friends in a backup are locked
compare.py planted <old1> <old2> <new>      faults planted in copies of new, each of which `kept` must catch
compare.py planted-read <old1> <old2> <new> the same with readings, for `read`

A value 4.7.0 itself changes when merely started again (old1 to old2) may change in new too, in `kept` and in `read`; it is
printed. One that is missing is never excused.
"""
import collections
import contextlib
import hashlib
import io
import json
import os
import pathlib
import re
import shutil
import sqlite3
import sys
import tempfile
import xml.etree.ElementTree as ET
import zipfile

SHOWN = 60
WAS = "4.7.0"
# Made again from the songs or the plays, or Android's own: they may differ and even go. Printed, never red. The
# profile installer keeps the time KJB was last installed, which an update changes.
MADE_AGAIN = ("databases/search.db", "files/for-you.json", "files/weekly-mix.json", "files/similar-artists.json", "no_backup/", "files/profileInstalled", "files/profileinstaller_")
# A change the new version makes on purpose: (start of the value's name, why). Each is the lead's to allow.
ALLOWED = []
# What must become another value because the version rises: the What's new last shown. The settings file's own version stays. Any
# other pair is red.
PER_VERSION = {"settings.json/nav/whatsNewSeen": (27, 29), "settings.json/version": (7, 7)}

# The one file 4.7.1 may begin by itself without a TV, and all it can hold then: Android 11 may refuse KJB its look at the
# networks (HomeAddress.kt), which the TV's log keeps in these words (TvLog.google). Any other new file is red.
MAY_BEGIN = {"files/cast/tv.log": re.compile(r"(?:\d\d-\d\d \d\d:\d\d:\d\d another line of Google's library\n)+")}


def rose(name, was, now):
    return PER_VERSION.get(name.removeprefix("files/datastore/")) == (was, now)


# The three books of the filled phone, as they are kept.
BOOKS = {
    "The Salt Archive": {"finished": True, "place": None, "speed": 1.5},
    "The Quiet Mill": {"finished": False, "place": None, "speed": 0.9},
    "Lantern Keeper": {"finished": False, "place": (1, 600_000), "speed": None},
}
# A backup with a passphrase, made by the new version, keeps these queues as queues of picked songs: their source, and the name
# they have then. Every other value of theirs, and every other queue, is as it was.
AS_PICKED = {"q5": None, "q6": "Fire songs", "q7": None, "q8": None, "q9": "For the ferry"}
# And this one without its name.
NO_NAME = ("q10",)

# What a restore leaves as the phone has it (BackupRestore.kt, overPhone).
PHONES_OWN = ("/backup/", "/connectDevices", "/nav/setupDone", "/nav/tourSeen", "/nav/whatsNewSeen", "/nav/notificationsDenied", "/nav/notificationDenials")
# What the filler wrote, so an empty copy never passes.
MUST = [f"files/datastore/{name}.json" for name in ("books", "huddle", "ledger", "playlists", "queues", "settings", "song-state", "tones")] + [
    "files/eq-profiles.json", "files/downloads.json", "files/duplicates.json", "files/covers-tags.json", "files/same-names.json", "files/search-history.json",
    "files/playback.json", "files/huddle-photos/own.jpg", "files/huddle-photos/f1.jpg", "databases/plays.db", "databases/book-plays.db",
]
# And what must be in the measure of the restored phones.
MUST_READ = [f"queues.json/queues/{at}/{part}" for at in range(11) for part in ("id", "source/kind", "source/key", "items/0/path", "index", "updatedAt")] + [
    "huddle/friends/0/inKey", "huddle/friends/1/rename", "huddle/past/0/name", "playlists.json/playlists/0/songs/0", "settings.json/huddle/received",
]
LOST_NOTES = ("-corrupt-", "-started-over", "-unreadable-", "files/crashes/")


def files(root):
    root = pathlib.Path(root)
    return {str(f.relative_to(root)): f for f in sorted(root.rglob("*")) if f.is_file()}


def json_values(value, name):
    if isinstance(value, dict):
        yield name, "{}"
        for key, inner in value.items():
            yield from json_values(inner, f"{name}/{key}")
    elif isinstance(value, list):
        yield name, "[]"
        for at, inner in enumerate(value):
            yield from json_values(inner, f"{name}/{at}")
    else:
        yield name, value


def table_values(path, name):
    # A copy, as reading a database with a write-ahead log changes its files.
    with tempfile.TemporaryDirectory() as aside:
        for end in ("", "-wal", "-journal"):
            if os.path.exists(f"{path}{end}"):
                shutil.copy(f"{path}{end}", f"{aside}/db{end}")
        db = sqlite3.connect(f"{aside}/db")
        try:
            tables = [row[0] for row in db.execute("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%'")]
            for table in tables:
                yield f"{name}:{table}", "table"
                columns = [(row[1], row[5]) for row in db.execute(f'PRAGMA table_info("{table}")')]
                keys = [at for at, (_, key) in enumerate(columns) if key]
                seen = {}
                for row in db.execute(f'SELECT * FROM "{table}"'):
                    row = [hashlib.sha256(cell).hexdigest() if isinstance(cell, bytes) else cell for cell in row]
                    key = repr([row[at] for at in keys] if keys else row)
                    seen[key] = seen.get(key, 0) + 1
                    yield f"{name}:{table}{key}#{seen[key]}", "row"
                    for (column, _), cell in zip(columns, row):
                        yield f"{name}:{table}{key}#{seen[key]}.{column}", cell
        finally:
            db.close()


def values(root):
    found = {}
    for name, path in files(root).items():
        if name.endswith(("-wal", "-shm", "-journal")):
            continue
        found[name] = "file"
        if name.endswith(".json"):
            found.update(json_values(json.loads(path.read_text()), name))
        elif name.endswith(".db"):
            found.update(table_values(path, name))
        elif name.startswith("shared_prefs/") and name.endswith(".xml"):
            for entry in ET.parse(path).getroot():
                found[f"{name}/{entry.get('name')}"] = (entry.tag, entry.get("value"), entry.text, tuple(sorted(e.text or "" for e in entry)))
        else:
            found[name] = hashlib.sha256(path.read_bytes()).hexdigest()
    return found


def show(title, lines):
    print(f"{title}: {len(lines)}")
    for line in lines[:SHOWN]:
        print(f"   {line}"[:300])


# A song's path, a place in a list, an id: what is one song's, friend's or row's own in a name.
OWN = re.compile(r"\[.*\]#\d+|/storage/emulated/0/.*\.(?:mp3|m4b)|(?<=/)(?:[a-z]?\d+|[0-9a-f-]{16,})(?=/|$)")


def kinds(names):
    """Print only: all the names, by their kind, and how many of each."""
    for kind, many in sorted(collections.Counter(OWN.sub("*", name) for name in names).items()):
        print(f"   by kind: {kind}: {many}")


def same(before, after):
    was, now = files(before), files(after)
    bad = [f"gone: {name}" for name in was if name not in now] + [f"new: {name}" for name in now if name not in was]
    bad += [f"changed: {name}" for name in was if name in now and was[name].read_bytes() != now[name].read_bytes()]
    show(f"not the same after the update alone ({len(was)} files)", bad)
    return not bad and bool(was)


def moved(before, after):
    return {name for name in before if name in after and before[name] != after[name]}


def begun(was, now):
    """The files only in [now], but for those made again and those of [MAY_BEGIN] with its words."""
    names = [name for name in now if name not in was and not name.startswith(MADE_AGAIN) and not name.endswith(("-wal", "-shm", "-journal"))]
    return [name for name in names if name not in MAY_BEGIN or not MAY_BEGIN[name].fullmatch(now[name].read_text())]


def kept(old1, old2, new):
    was = values(old2)
    held = judged(was, values(new), {f"changed as {WAS} changes them when started again": moved(values(old1), was)}, list(files(old2)) + list(files(new)))
    strangers = begun(files(old2), files(new))
    show("NEW FILES NOT EXPECTED", strangers)
    return held and not strangers


def judged(was, now, excused, notes):
    """Every value of [was] is in [now]; one named in [excused] (why: names) may be another."""
    made_again = [name for name in was if name.startswith(MADE_AGAIN) and was[name] != now.get(name)]
    mine = {name: value for name, value in was.items() if not name.startswith(MADE_AGAIN)}
    lost = [name for name in mine if name not in now]
    changed = [name for name in mine if name in now and mine[name] != now[name]]
    risen = [name for name in changed if rose(name, mine[name], now[name])]
    changed = [name for name in changed if name not in risen]
    allowed = [name for name in lost + changed if any(name.startswith(start) for start, _ in ALLOWED)]
    bad = [f"lost: {name}" for name in lost if name not in allowed]
    bad += [f"changed: {name}: {str(mine[name])[:80]} -> {str(now[name])[:80]}" for name in changed if name not in allowed and not any(name in names for names in excused.values())]
    bad += [f"never filled: {name}" for name in MUST if name not in was]
    bad += [f"KJB says it lost data or crashed: {name}" for name in notes if any(note in name for note in LOST_NOTES)]
    print(f"{len(mine)} values of the user's")
    show("made again, not judged", made_again)
    for why, names in excused.items():
        let_through = [name for name in changed if name in names]
        show(why, [f"{name}: {str(mine[name])[:80]} -> {str(now[name])[:80]}" for name in let_through])
        kinds(let_through)
    show("another because the version rose", [f"{name}: {mine[name]} -> {now[name]}" for name in risen])
    show("allowed", allowed)
    alone = [name for name in now if name not in was and not name.startswith(MADE_AGAIN)]
    show("only in the new version", alone)
    kinds(alone)
    show("LOST OR CHANGED", bad)
    return not bad


def once(old2, new2):
    was, now = values(old2), values(new2)
    done = True
    for short, pair in PER_VERSION.items():
        name = f"files/datastore/{short}"
        print(f"{name}: {was.get(name)} -> {now.get(name)}, must be {pair[0]} -> {pair[1]}")
        done = done and rose(name, was.get(name), now.get(name))
    return done


def titled(value, title):
    """Every entry in [value] with that title."""
    if isinstance(value, dict):
        if value.get("title") == title:
            yield value
        value = list(value.values())
    for inner in value if isinstance(value, list) else ():
        yield from titled(inner, title)


def shelf(folder):
    """The three books in the reading, as BOOKS says them."""
    with zipfile.ZipFile(pathlib.Path(folder, "backup.zip")) as backup:
        held = json.loads(backup.read("books.json"))
    found = {}
    for title in BOOKS:
        entries = list(titled(held, title))
        if len(entries) == 1:
            at = (entries[0].get("partIndex", 0), entries[0].get("positionMs", 0))
            found[title] = {"finished": entries[0].get("finished", False), "place": at if any(at) else None, "speed": (entries[0].get("speed") or {}).get("speed")}
        else:
            found[title] = f"{len(entries)} entries"
    return found


def books(old2, new2):
    was, now = shelf(old2), shelf(new2)
    show("NOT AS FILLED", [f"{title}: {was[title]} -> {now[title]}, must be {asked}" for title, asked in BOOKS.items() if not was[title] == now[title] == asked])
    return was == now == BOOKS


def as_locked(book):
    """The queues as the new version's backup with a passphrase keeps them; every queue it names must be there."""
    queues = {queue["id"]: queue for queue in book["queues"]}
    for name, called in AS_PICKED.items():
        queues[name]["source"] = {"kind": "PICKED", "key": f"picked#{name}", "name": ""}
        queues[name].pop("name", None)
        if called:
            queues[name]["name"] = called
    for name in NO_NAME:
        del queues[name]["name"]
    return book


def reading(folder, change=None):
    """Every value read; [change] is made to the queues first."""
    found = dict(json_values(json.loads(pathlib.Path(folder, "huddle.json").read_text()), "huddle"))
    with zipfile.ZipFile(pathlib.Path(folder, "backup.zip")) as backup:
        for name in backup.namelist():
            held = json.loads(backup.read(name))
            found.update(json_values(change(held) if change and name == "queues.json" else held, name))
    return found


def same_read(was, now, moving, why, phones_own=()):
    """The two readings hold the same, but for the values named in [moving], which may be others for the reason [why]."""
    bad = [f"lost: {name}" for name in was if name not in now]
    risen = [name for name in was if name in now and was[name] != now[name] and rose(name, was[name], now[name])]
    bad += [f"changed: {name}: {str(was[name])[:80]} -> {str(now[name])[:80]}" for name in was if name in now and was[name] != now[name] and name not in risen and name not in moving]
    own = [line for line in bad if line.split(": ")[1].startswith("settings") and any(part in line for part in phones_own)]
    bad = [line for line in bad if line not in own]
    print(f"{len(was)} values read before")
    show("another because the version rose", [f"{name}: {was[name]} -> {now[name]}" for name in risen])
    show(why, [f"{name}: {was[name]} -> {now[name]}" for name in was if name in moving and name in now and was[name] != now[name]])
    show("the phone's own, left as they are", own)
    alone = [name for name in now if name not in was]
    show("read after alone", alone)
    kinds(alone)
    show("READ DIFFERENTLY", bad)
    return not bad and len(was) > 10_000


def read(old1, old2, new):
    was = reading(old2)
    return same_read(was, reading(new), moved(reading(old1), was), f"changed as {WAS} changes them when started again")


def last_written(folder, found):
    """
    The name of the playing queue's time in the reading [found], when it is the one of the phone's last write of its place
    (playback.json, which read_by lays beside the reading). Every other queue's time comes from the backup.
    """
    file = pathlib.Path(folder, "playback.json")
    place = json.loads(file.read_text()) if file.exists() else {}
    for name, value in found.items():
        if name.startswith("queues.json/queues/") and name.endswith("/id") and value == place.get("queueId"):
            time = name.removesuffix("id") + "updatedAt"
            return time if found.get(time) == place.get("at") else None
    return None


def keyless(found):
    """The reading without the backup key, and that key's parts."""
    key = {name: value for name, value in found.items() if name.startswith("huddle/backupKey") and value is not None}
    return {name: value for name, value in found.items() if not name.startswith("huddle/backupKey")}, key


def restored(made, back, kind, by):
    was, _ = keyless(reading(made))
    want, no_key = keyless(reading(made, as_locked if (kind, by) == ("locked", "new") else None))
    now, key = keyless(reading(back))
    # Each phone wrote it as it restored, or as KJB was left: excused only where both are their own phone's last write.
    moving = {last_written(made, want)} & {last_written(back, now)} - {None}
    held = same_read(want, now, moving, "the playing queue's time, each phone's own last write", PHONES_OWN)
    show("queues kept as picked ones, as they must be", [f"{name}: {was.get(name)} -> {want.get(name)}" for name in sorted({*was, *want}) if was.get(name) != want.get(name)])
    more = [name for name in now if name not in want and name.startswith("queues.json/")]
    show("IN THE QUEUES AND NOT EXPECTED", more)
    empty = [name for name in MUST_READ if name not in was]
    show("NOT IN THE MEASURE", empty)
    keyed = bool(key) == (kind == "locked") and not no_key
    print(f"the backup key: {'there' if key else 'none'}{'' if keyed else ', WRONG for a backup that is ' + kind}")
    return held and not more and not empty and keyed


def sealed(backup, kind):
    with zipfile.ZipFile(backup) as held:
        friends = json.loads(held.read("huddle.json"))
    print(f"the friends in it: {', '.join(friends)}")
    return ("box" in friends and "lines" not in friends) if kind == "locked" else ("lines" in friends and "kdf" not in friends)


def edit(path, change):
    path.write_text(json.dumps(change(json.loads(path.read_text()))))


def first_switch_turned(value):
    """[value] with the first true or false in it the other way, and whether there was one."""
    if isinstance(value, bool):
        return not value, True
    pairs = value.items() if isinstance(value, dict) else enumerate(value) if isinstance(value, list) else ()
    for key, inner in pairs:
        turned, found = first_switch_turned(inner)
        if found:
            value[key] = turned
            return value, True
    return value, False


def one_row_gone(path):
    db = sqlite3.connect(path)
    db.execute("DELETE FROM plays WHERE (path, started_at) IN (SELECT path, started_at FROM plays LIMIT 1)")
    db.commit()
    db.close()


def file_begun(name, text):
    def plant(new):
        (new / name).parent.mkdir(exist_ok=True)
        (new / name).write_text(text)
    return plant


def last_song_gone(playlists):
    playlists["playlists"][-1]["songs"].pop()
    return playlists


def received_another(settings):
    settings["huddle"]["received"] = "LISTEN_FIRST"
    return settings


PLANTED = {
    "a playlist's last song gone": lambda new: edit(new / "files/datastore/playlists.json", last_song_gone),
    "the queues gone": lambda new: (new / "files/datastore/queues.json").unlink(),
    "Songs friends send me another choice": lambda new: edit(new / "files/datastore/settings.json", received_another),
    "a setting the other way": lambda new: edit(new / "files/datastore/settings.json", lambda settings: first_switch_turned(settings)[0]),
    "one play gone": lambda new: one_row_gone(new / "databases/plays.db"),
    "a friend's photo cut": lambda new: (new / "files/huddle-photos/f1.jpg").write_bytes(b""),
    "a store started over": lambda new: (new / "files/books-started-over").touch(),
    "a file nobody knows": file_begun("files/cast/other.log", "01-20 08:00:00 another line of Google's library\n"),
    "the TV's log of music on a TV": file_begun("files/cast/tv.log", "01-20 08:00:00 on the TV\n"),
}


def edit_reading(name, change):
    def plant(new):
        with zipfile.ZipFile(new / "backup.zip") as backup:
            held = {entry: backup.read(entry) for entry in backup.namelist()}
        held[name] = json.dumps(change(json.loads(held[name])))
        with zipfile.ZipFile(new / "backup.zip", "w") as backup:
            for entry, text in held.items():
                backup.writestr(entry, text)
    return plant


def queue_changed(playing, change):
    """[change] made to the queue playing, or to the first of the others."""
    def changed(book):
        change(next(queue for queue in book["queues"] if (queue["id"] == book["current"]) == playing))
        return book
    return edit_reading("queues.json", changed)


def queue_named(name, change):
    """[change] made to the queue with that id."""
    def changed(book):
        change(next(queue for queue in book["queues"] if queue["id"] == name))
        return book
    return edit_reading("queues.json", changed)


def book_changed(title, **change):
    def changed(held):
        next(titled(held, title)).update(change)
        return held
    return edit_reading("books.json", changed)


PLANTED_BOOKS = {
    "a finished book not finished": book_changed("The Salt Archive", finished=False),
    "a started-over book finished": book_changed("The Quiet Mill", finished=True),
    "a half-heard book from its start": book_changed("Lantern Keeper", partIndex=0, positionMs=0),
}
PLANTED_RESTORED = {
    "a queue without its name": queue_named("q11", lambda queue: queue.pop("name")),
    "a song gone from a queue": queue_named("q6", lambda queue: queue["items"].pop()),
    "a queue in none of the lists": edit_reading("queues.json", lambda book: {**book, "saved": book["saved"][:-1]}),
    "a started-over book finished": PLANTED_BOOKS["a started-over book finished"],
}
PLANTED_READ = {
    "Songs friends send me another choice": edit_reading("settings.json", received_another),
    "the time of a queue not playing another": queue_changed(False, lambda queue: queue.update(updatedAt=queue["updatedAt"] + 1)),
    "the time of the queue playing gone": queue_changed(True, lambda queue: queue.pop("updatedAt")),
    "the queue playing at another song": queue_changed(True, lambda queue: queue.update(index=queue["index"] + 1)),
    "a song gone from the queue playing": queue_changed(True, lambda queue: queue["items"].pop()),
}


def planted(*folders, faults=PLANTED, judge=kept, title="LOST OR CHANGED"):
    *others, new = folders
    caught = True
    for what, plant in faults.items():
        with tempfile.TemporaryDirectory() as aside:
            copy = pathlib.Path(aside, "new")
            shutil.copytree(new, copy)
            plant(copy)
            with contextlib.redirect_stdout(io.StringIO()) as said:
                missed = judge(*others, copy)
        print(f"{'MISSED' if missed else 'caught'}: {what}")
        if not missed:
            print("   " + next(line.strip() for line in said.getvalue().split(title)[1].splitlines()[1:]))
        caught = caught and not missed
    return caught


def planted_read(old1, old2, new):
    return planted(old1, old2, new, faults=PLANTED_READ, judge=read, title="READ DIFFERENTLY")


def ended(back):
    """After a song that ended the half-heard book's queue, and one more start: the books as filled, and the player at the book's place."""
    now, (part, place) = shelf(back), BOOKS["Lantern Keeper"]["place"]
    # The player was taken there, and may stand a moment off.
    near = lambda at: at is not None and at[0] == part and abs(at[1] - place) <= 1000
    with zipfile.ZipFile(pathlib.Path(back, "backup.zip")) as held:
        book = json.loads(held.read("queues.json"))
    playing = next(queue for queue in book["queues"] if queue["id"] == book["current"])
    at = (playing["index"], playing["positionMs"])
    held = near(at) and (playing["id"], playing["source"]["kind"]) == ("q4", "BOOK")
    print(f"the player: queue {playing['id']}, {playing['source']['kind']}, at {at}, must be q4, BOOK, at {(part, place)}, to within 1 s")
    for title, asked in BOOKS.items():
        found = now[title]
        fits = found == asked or title == "Lantern Keeper" and isinstance(found, dict) and near(found["place"]) and {**found, "place": asked["place"]} == asked
        print(f"{'as filled' if fits else 'NOT AS FILLED'}: {title}: {found}, must be {asked}")
        held = held and fits
    return held


def reached(back):
    """Whether 4.7.0, over the same phone, ends with the half-heard book finished and at its start: else `ended` proves nothing."""
    there = shelf(back)["Lantern Keeper"]
    away = isinstance(there, dict) and there["finished"] and there["place"] is None
    print(f"{WAS} ends with it at {there}: {'the case is reached' if away else 'THE CASE IS NOT REACHED'}")
    return away


def planted_books(old2, new2):
    return planted(old2, new2, faults=PLANTED_BOOKS, judge=books, title="NOT AS FILLED")


def planted_restored(made, old_locked, new_locked):
    caught = True
    for by, back in (("old", old_locked), ("new", new_locked)):
        print(f"in the one made by the {by} version:")
        caught = planted(made, back, faults=PLANTED_RESTORED, judge=lambda *two: restored(*two, "locked", by), title="READ DIFFERENTLY") and caught
        # The other version's backup is no such one, either way.
        with contextlib.redirect_stdout(io.StringIO()):
            missed = restored(made, back, "locked", "old" if by == "new" else "new") or restored(made, back, "plain", by)
        print(f"{'MISSED' if missed else 'caught'}: taken for a backup by the other version, or for a plain one")
        caught = caught and not missed
    return caught


ok = {
    "same": same, "kept": kept, "once": once, "books": books, "ended": ended, "reached": reached, "read": read, "restored": restored, "sealed": sealed,
    "planted": planted, "planted-books": planted_books, "planted-read": planted_read, "planted-restored": planted_restored,
}[sys.argv[1]](*sys.argv[2:])
print("OK" if ok else "RED")
sys.exit(0 if ok else 1)
