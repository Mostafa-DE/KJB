#!/usr/bin/env python3
"""Compares copies of KJB's own files (release check 1). Exit 1 when something of the user's is lost or changed.

compare.py same <before> <after>            every file byte for byte
compare.py kept <old1> <old2> <new>         every value of old2 is in new; more may be in new
compare.py once <old2> <new2>                what KJB does once per version was done by the new one
compare.py read <old1> <old2> <new>         the readings of Read460Test (a backup and huddle.json) hold the same
compare.py books <old2> <new2>              the three books in the readings are finished, started over and half heard, as filled
compare.py restored <made> <restored>       as read, but for what a restore leaves as the phone has it
compare.py planted <old1> <old2> <new>      faults planted in copies of new, each of which `kept` must catch
compare.py over <filled> <fell> <old1> <new> every value of the filled phone is in new, installed over a 4.6.0 that crashed at
                                            its first start (fell); old1: what a 4.6.0 that starts makes of the same phone
compare.py planted-over <the same four>     the planted faults, for `over`
compare.py planted-read <old1> <old2> <new> the same with readings, for `read`
compare.py planted-books <old2> <new2>      and for `books`

A value 4.6.0 itself changes when merely started again (old1 to old2) may change in new too, in `kept` and in `read`; it is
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

SHOWN = 25
# Which 4.6.0 it is (kjb.sh).
WAS = os.environ.get("WAS", "4.6.0")
# Made again from the songs or the plays, or Android's own: they may differ and even go. Printed, never red. The
# profile installer keeps the time KJB was last installed, which an update changes.
MADE_AGAIN = ("databases/search.db", "files/for-you.json", "files/weekly-mix.json", "files/similar-artists.json", "no_backup/", "files/profileInstalled", "files/profileinstaller_")
# A change the new version makes on purpose: (start of the value's name, why). Each is the lead's to allow.
ALLOWED = []
# What must become another value because the version rises: the What's new last shown, and the settings file's own version (7: "Songs
# friends send me"). Any other pair is red.
PER_VERSION = {"settings.json/nav/whatsNewSeen": (26, 29), "settings.json/version": (6, 7)}

# The one file 4.7.1 may begin by itself without a TV, and all it can hold then: Android 11 may refuse KJB its look at the
# networks (HomeAddress.kt), which the TV's log keeps in these words (TvLog.google). Any other new file is red.
MAY_BEGIN = {"files/cast/tv.log": re.compile(r"(?:\d\d-\d\d \d\d:\d\d:\d\d another line of Google's library\n)+")}


def rose(name, was, now):
    return PER_VERSION.get(name.removeprefix("files/datastore/")) == (was, now)


def received_wrong(now):
    """"Songs friends send me" is new, written beside 4.6.0's "Download songs friends send me", which stays judged as any value: on gives Listen first, off Ask before downloading.
    And a friend's song 4.6.0 had saved is no Listen first copy: it has no day on which it goes."""
    for settings in ("settings.json", "files/datastore/settings.json"):
        chosen, old = now.get(f"{settings}/huddle/received"), now.get(f"{settings}/huddle/autoDownload")
        if (now.get(f"{settings}/version") == 7 or chosen is not None) and chosen != ("ASK_FIRST" if old is False else "LISTEN_FIRST"):
            yield f"changed: {settings}/huddle/received: {chosen} beside autoDownload {old}"
    for name, value in now.items():
        if name.startswith("files/huddle-files.json/incoming/") and name.endswith(("/listen", "/landed")) and value:
            yield f"changed: {name}: {value}, on a song 4.6.0 had saved"


# The three books of the filled phone, as they are kept.
BOOKS = {
    "The Salt Archive": {"finished": True, "place": None, "speed": 1.5},
    "The Quiet Mill": {"finished": False, "place": None, "speed": 0.9},
    "Lantern Keeper": {"finished": False, "place": (1, 600_000), "speed": None},
}

# What a restore leaves as the phone has it (BackupRestore.kt, overPhone).
PHONES_OWN = ("/backup/", "/connectDevices", "/nav/setupDone", "/nav/tourSeen", "/nav/whatsNewSeen", "/nav/notificationsDenied", "/nav/notificationDenials")
# What the filler wrote, so an empty copy never passes.
MUST = [f"files/datastore/{name}.json" for name in ("books", "huddle", "ledger", "playlists", "queues", "settings", "song-state", "tones")] + [
    "files/eq-profiles.json", "files/downloads.json", "files/duplicates.json", "files/covers-tags.json", "files/same-names.json", "files/search-history.json",
    "files/playback.json", "files/huddle-files.json/incoming/0/saved", "files/huddle-photos/own.jpg", "files/huddle-photos/f1.jpg", "databases/plays.db", "databases/book-plays.db",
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


def over(filled, fell, old1, new):
    was = {name: value for name, value in values(filled).items() if name.startswith(("files/", "databases/", "shared_prefs/"))}
    kept_there = values(old1)
    gone = [name for name in was if name not in kept_there]
    show(f"gone in {WAS} too, at its first start on the same phone, not judged", gone)
    kinds(gone)
    was = {name: value for name, value in was.items() if name in kept_there}
    excused = {
        "written by the real 4.6.0 before it crashed": moved(was, values(fell)),
        f"changed by {WAS} too, at its first start on the same phone": moved(was, kept_there),
    }
    # The note of that crash is no loss.
    notes = [name for name in files(fell) if not name.startswith("files/crashes/")] + [name for name in files(new) if name not in files(fell)]
    return judged(was, values(new), excused, notes)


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
    bad += received_wrong(now)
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


def reading(folder):
    found = dict(json_values(json.loads(pathlib.Path(folder, "huddle.json").read_text()), "huddle"))
    with zipfile.ZipFile(pathlib.Path(folder, "backup.zip")) as backup:
        for name in backup.namelist():
            found.update(json_values(json.loads(backup.read(name)), name))
    return found


def same_read(was, now, moving, why, phones_own=()):
    """The two readings hold the same, but for the values named in [moving], which may be others for the reason [why]."""
    bad = [f"lost: {name}" for name in was if name not in now]
    bad += received_wrong(now)
    risen = [name for name in was if name in now and rose(name, was[name], now[name])]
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


def restored(made, back):
    was, now = reading(made), reading(back)
    # Each phone wrote it as it restored, or as KJB was left: excused only where both are their own phone's last write.
    moving = {last_written(made, was)} & {last_written(back, now)} - {None}
    return same_read(was, now, moving, "the playing queue's time, each phone's own last write", PHONES_OWN)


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
    settings["huddle"]["received"] = "ALWAYS_KEEP"
    return settings


PLANTED = {
    "a playlist's last song gone": lambda new: edit(new / "files/datastore/playlists.json", last_song_gone),
    "the queues gone": lambda new: (new / "files/datastore/queues.json").unlink(),
    "Songs friends send me another choice": lambda new: edit(new / "files/datastore/settings.json", received_another),
    "a day given to a friend's saved song": lambda new: edit(new / "files/huddle-files.json", lambda book: {**book, "incoming": [{**row, "listen": True, "landed": 1} for row in book["incoming"]]}),
    "a setting the other way": lambda new: edit(new / "files/datastore/settings.json", lambda settings: first_switch_turned(settings)[0]),
    "one play gone": lambda new: one_row_gone(new / "databases/plays.db"),
    "a friend's photo cut": lambda new: (new / "files/huddle-photos/f1.jpg").write_bytes(b""),
    "a store started over": lambda new: (new / "files/books-started-over").touch(),
}
# For `kept` alone: over a 4.6.0 that crashed at its first start, the new version begins every file by itself.
PLANTED_FILES = {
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
PLANTED_READ = {
    "Songs friends send me another choice": edit_reading("settings.json", received_another),
    "the time of a queue not playing another": queue_changed(False, lambda queue: queue.update(updatedAt=queue["updatedAt"] + 1)),
    "the time of the queue playing gone": queue_changed(True, lambda queue: queue.pop("updatedAt")),
    "the queue playing at another song": queue_changed(True, lambda queue: queue.update(index=queue["index"] + 1)),
    "a song gone from the queue playing": queue_changed(True, lambda queue: queue["items"].pop()),
}


def planted(*folders, faults={**PLANTED, **PLANTED_FILES}, judge=kept, title="LOST OR CHANGED"):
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


def planted_over(filled, fell, old1, new):
    return planted(filled, fell, old1, new, faults=PLANTED, judge=over)


def planted_books(old2, new2):
    return planted(old2, new2, faults=PLANTED_BOOKS, judge=books, title="NOT AS FILLED")


ok = {"same": same, "kept": kept, "once": once, "books": books, "read": read, "restored": restored, "planted": planted, "over": over, "planted-over": planted_over, "planted-books": planted_books, "planted-read": planted_read}[sys.argv[1]](*sys.argv[2:])
print("OK" if ok else "RED")
sys.exit(0 if ok else 1)
