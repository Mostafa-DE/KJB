#!/usr/bin/env python3
"""Compares copies of KJB's own files (release checks 2 and 3). Exit 1 when something of the user's is lost or changed.

compare.py same <before> <after>            every file byte for byte
compare.py kept <old1> <old2> <new>         every value of old2 is in new, and nothing more but what the new version is known to add
compare.py once <old2> <new2>                What's new counts as seen by each version, and each file has its version, before and after
compare.py books <old2> <new2>               two readings: the finished, the started-over and the half-heard book, each as filled
compare.py ended <new>                      a reading after a song ended the half-heard book's queue: the books as filled, the player at the book's place
compare.py reached <old>                    the same reading from the old version, not judged: does it end elsewhere, as the case asks?
compare.py read <old1> <old2> <new>         the readings of Read470Test (a backup and huddle.json) hold the same
compare.py back <backup> <restored>         every play in the first reading's backup is in the phone restored from it, once
compare.py restored <by the old one> <by another> <plain|locked|stores> <old|new>
                                            two restored phones: as read, but for what is the phone's own; the second one's
                                            backup is plain or has a passphrase, or went through the stores alone, without
                                            Huddle's part, and is by the old version or by the new one
compare.py planted-restored <by the old one> <old, locked> <new, locked>
                                            the planted faults, for `restored`
compare.py sealed <backup> <plain|locked>   whether the friends in a backup are locked
compare.py planted <old1> <old2> <new>      faults planted in copies of new, each of which `kept` must catch
compare.py since <old> <new>                after the one song of the queue playing, and Autoplay's next: every old value but for that queue's, and new alone what
                                            was played, offered and looked at since
compare.py planted-since <old> <new>        an old play lost, for `since`
compare.py planted-read <old1> <old2> <new> the same with readings, for `read`
compare.py planted-back <by the old one> <backup> <by the new one>
                                            the same, for `restored` through the stores and `back`

WAS and WAS_CODE name the old version (kjb.sh). A value it itself changes when merely started again (old1 to old2) may change
in new too, in `kept` and in `read`; it is printed. One that is missing is never excused. A planted fault must turn its own
line red, the one named beside it.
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
from unittest import mock

SHOWN = 60
WAS, WAS_CODE = os.environ["WAS"], int(os.environ["WAS_CODE"])
# Made again from the songs or the plays, or Android's own: they may differ and even go. Printed, never red. The
# profile installer keeps the time KJB was last installed, which an update changes.
MADE_AGAIN = ("databases/search.db", "files/for-you.json", "files/weekly-mix.json", "files/similar-artists.json", "no_backup/", "files/profileInstalled", "files/profileinstaller_")
# A change the new version makes on purpose: (start of the value's name, why). Each is the lead's to allow.
ALLOWED = []
# What must become another value because the version rises: the What's new last shown, and the play history's own version
# (PlaysSchema.STEPS). The settings file's own stays. Any other pair is red.
PER_VERSION = {
    "settings.json/nav/whatsNewSeen": (WAS_CODE, 30), "settings.json/version": (7, 7),
    "databases/plays.db:version": (14, 16), "databases/book-plays.db:version": (14, 16),
}

# The one file KJB may begin by itself without a TV, and go on with, and all it can hold then: Android 11 may refuse KJB its
# look at the networks (HomeAddress.kt), which the TV's log keeps in these words (TvLog.google). Any other new file is red.
MAY_BEGIN = {"files/cast/tv.log": re.compile(r"(?:\d\d-\d\d \d\d:\d\d:\d\d another line of Google's library\n)+")}


def rose(name, was, now):
    return PER_VERSION.get(name.removeprefix("files/datastore/")) == (was, now)


# What the new version adds to what was there, and its value then: the time covered, which no play from before has (step 15), the
# tables of what was offered and looked at, empty (step 16), and the switch of From your plays, on. Anything else only in the new
# one is red: a play, a song or a queue that is there twice too.
ADDED = {
    re.compile(r"databases/(?:book-)?plays\.db:plays\[.*\]#1\.covered_ms"): None,
    re.compile(r"databases/(?:book-)?plays\.db:(?:offer_batches|offers|offer_songs|offer_leaders|looks)"): "table",
    re.compile(r"files/datastore/settings\.json/suggestions/fromPlaysCard"): True,
}
# And in a backup.
READ_MORE = ("settings.json/suggestions/fromPlaysCard",)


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
            yield f"{name}:version", db.execute("PRAGMA user_version").fetchone()[0]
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


def not_added(was, now):
    """What is only in [now] and not in ADDED as it must be, and each play without its new field."""
    alone = {name: value for name, value in now.items() if name not in was and not name.startswith((*MADE_AGAIN, *MAY_BEGIN))}
    odd = [f"{name}: {str(value)[:80]}" for name, value in alone.items() if not any(new.fullmatch(name) and value == asked for new, asked in ADDED.items())]
    return odd + [f"no time covered: {name}" for name, value in was.items() if value == "row" and ":plays[" in name and name in now and f"{name}.covered_ms" not in now]


def closed(was, now):
    """
    The plays still open in [was] that [now] ended as stopped where they stood, as KJB does once another song is loaded
    (PlayCounter.stop): the names that may go or be others then. Nothing else of such a play is excused.
    """
    names = set()
    for name in was:
        if was[name] != "row" or "plays.db:open_plays[" not in name or name in now:
            continue
        play = name.replace(":open_plays[", ":plays[")
        if (now.get(f"{play}.ended_how"), now.get(f"{play}.ended_at_ms")) == ("stopped", was[f"{name}.position_ms"]):
            names |= {other for other in was if other == name or other.startswith(f"{name}.")} | {f"{play}.ended_how", f"{play}.ended_at_ms", f"{play}.written"}
            # The count of writes to the history, one more for each.
            names |= {other for other in was if other.startswith(f"{name.split(':')[0]}:play_writes")}
    return names


def went_on(before, after):
    """The files of [MAY_BEGIN] that only got more of their own words."""
    was, now = files(before), files(after)
    return {name for name, words in MAY_BEGIN.items() if name in was and name in now and words.fullmatch(now[name].read_text()) and now[name].read_text().startswith(was[name].read_text())}


def never_filled(was):
    """What a filled phone must hold of plays on a TV and of one still open, or they prove nothing."""
    # 4.7.0 knows no TV.
    tv = "other" if WAS == "4.7.0" else "tv"
    outputs = {name.removesuffix(".output") for name, value in was.items() if ".db:plays[" in name and name.endswith(".output") and value == tv}
    silent = [name for name in outputs if (was[f"{name}.heard_ms"], was[f"{name}.ended_how"]) == (0, "unknown")]
    still_open = [name for name in outputs if name.replace(":plays[", ":open_plays[") in was]
    return [what for what, there in (("three plays on a TV", len(outputs) >= 3), ("one with no sound and an unknown end", silent), ("one still open", still_open)) if not there]


def begun(was, now):
    """The files only in [now], but for those made again and those of [MAY_BEGIN] with its words."""
    names = [name for name in now if name not in was and not name.startswith(MADE_AGAIN) and not name.endswith(("-wal", "-shm", "-journal"))]
    return [name for name in names if name not in MAY_BEGIN or not MAY_BEGIN[name].fullmatch(now[name].read_text())]


def kept(old1, old2, new):
    was, now = values(old2), values(new)
    missing = never_filled(was)
    ended_now = closed(was, now)
    odd = not_added(was, now)
    excused = {
        f"changed as {WAS} changes them when started again": moved(values(old1), was),
        "a play still open, ended where it stood": ended_now,
        "the TV's log, gone on with": went_on(old2, new),
    }
    held = judged({name: value for name, value in was.items() if name in now or name not in ended_now}, now, excused, list(files(old2)) + list(files(new)))
    strangers = begun(files(old2), files(new))
    show("NEW FILES NOT EXPECTED", strangers)
    show("ONLY IN THE NEW ONE AND NOT EXPECTED", odd)
    show("NEVER FILLED", missing)
    return held and not strangers and not odd and not missing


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
        name = short if short.startswith("databases/") else f"files/datastore/{short}"
        print(f"{name}: {was.get(name)} -> {now.get(name)}, must be {pair[0]} -> {pair[1]}")
        done = done and rose(name, was.get(name), now.get(name))
    return done


PLAYED = re.compile(r"databases/plays\.db:(?:open_)?plays\[.*, (\d+)\]#1(?:\.|$)")
OFFERED = re.compile(r"databases/plays\.db:(?:offer_batches|offers|offer_songs|looks)\[")
REASONS = "files/queue-reasons.json"
# The tab KJB shows as it is sent to the back, kept for its next start (LastTabAtStop): here Library, where it opens. The old
# one was closed on the screen, so it kept none.
LEFT_ON = {"shared_prefs/theme-copy.xml/lastTab": ("string", None, "LIBRARY", ())}


def since(old, new):
    book = json.loads(pathlib.Path(old, "files/datastore/queues.json").read_text())
    at, playing = next((at, queue) for at, queue in enumerate(book["queues"]) if queue["id"] == book["current"])
    # Of the queue playing all but its first song, its place, why each song came, and the count of writes to the history.
    moves = re.compile(rf"files/datastore/queues\.json/(?:nextUid|queues/{at}/(?!items/0(?:/|$)).*)|files/playback\.json/.*|{re.escape(REASONS)}.*|databases/plays\.db:play_writes\[.*\.n")
    was, now = ({name: value for name, value in values(folder).items() if not moves.fullmatch(name)} for folder in (old, new))
    played = {name: int(row[1]) for name in {**was, **now} if (row := PLAYED.match(name))}
    newest = max(played[name] for name in was if name in played)
    late = {name for name in now if name not in was and (OFFERED.match(name) or played.get(name, 0) > newest)}
    said = {(name.rpartition(".")[2], now[name]) for name in late if name in played}
    reached = {
        "a song played to its end": ("ended_how", "finished") in said, "one that Autoplay put there": ("suggested", "autoplay") in said,
        # None when the old version had put them in already.
        "Autoplay's songs offered": len(playing["items"]) > 1 or any(":offers[" in name for name in late), "For you looked at": any(":looks[" in name for name in late),
    }
    print(f"played, offered and looked at since: {len(late)}")
    kinds(late)
    left_on = {name for name, value in LEFT_ON.items() if name not in was and now.get(name) == value}
    reached["the tab it was left on kept"] = bool(left_on)
    rest = {name: value for name, value in now.items() if name not in late | left_on}
    held = judged(was, rest, {"the TV's log, gone on with": went_on(old, new)}, list(files(old)) + list(files(new)))
    odd = not_added(was, rest)
    strangers = [name for name in begun(files(old), files(new)) if name != REASONS]
    missing = [what for what, there in reached.items() if not there]
    show("NEW FILES NOT EXPECTED", strangers)
    show("ONLY IN THE NEW ONE AND NOT EXPECTED", odd)
    show("NEVER HAPPENED", missing)
    return held and not strangers and not odd and not missing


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


def same_read(was, now, moving, why, phones_own=(), may_add=None):
    """
    The two readings hold the same, but for the values named in [moving], which may be others for the reason [why]. With
    [may_add], what is read after alone is red but for those names.
    """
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
    bad += [f"added: {name}: {str(now[name])[:80]}" for name in alone if may_add is not None and name not in may_add]
    show("READ DIFFERENTLY", bad)
    return not bad and len(was) > 10_000


def read(old1, old2, new):
    was, now = reading(old2), reading(new)
    # The play still open is the last begun; once ended, its end is in the backup too. `kept` says whether it is the right one.
    last = max((value, name) for name, value in was.items() if name.startswith("plays.json/plays/") and name.endswith("/startedAt"))[1].removesuffix("startedAt")
    its_end = (f"{last}ended", f"{last}endedAtMs") if now.get(f"{last}ended") == "stopped" else ()
    return same_read(was, now, moved(reading(old1), was), f"changed as {WAS} changes them when started again", may_add=(*READ_MORE, *its_end))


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


def all_plays(folder):
    """Every play, skip and search in the reading's backup, music and books, whole, and how often it is there."""
    with zipfile.ZipFile(pathlib.Path(folder, "backup.zip")) as backup:
        parts = {name: json.loads(backup.read(name)) for name in backup.namelist() if re.match(r"(?:book-?)?plays", name, re.I)}
    return collections.Counter(f"{re.sub('[^a-z].*', '', name)} {key} {json.dumps(play, sort_keys=True)}" for name, part in parts.items() for key, plays in part.items() if isinstance(plays, list) for play in plays)


def came_back(backup, back):
    """Every play in the old version's backup is in the phone it was restored to, as it was and once."""
    was, now = all_plays(backup), all_plays(back)
    print(f"{was.total()} plays in the backup, {now.total()} in the phone it came back to")
    bad = [f"lost: {play}" for play in was - now] + [f"not in the backup, or twice: {play}" for play in now - was]
    show("PLAYS NOT AS IN THE BACKUP", bad)
    return not bad and was.total() > 2_000


def restored(made, back, kind, by):
    was, _ = keyless(reading(made))
    want, no_key = keyless(reading(made, as_locked if (kind, by) == ("locked", "new") else None))
    now, key = keyless(reading(back))
    # Each phone wrote it as it restored, or as KJB was left: excused only where both are their own phone's last write.
    moving = {last_written(made, want)} & {last_written(back, now)} - {None}
    held = same_read(want, now, moving, "the playing queue's time, each phone's own last write", PHONES_OWN, READ_MORE if kind == "stores" else None)
    show("queues kept as picked ones, as they must be", [f"{name}: {was.get(name)} -> {want.get(name)}" for name in sorted({*was, *want}) if was.get(name) != want.get(name)])
    more = [name for name in now if name not in want and name.startswith("queues.json/")]
    show("IN THE QUEUES AND NOT EXPECTED", more)
    empty = [name for name in MUST_READ if name not in was and not (kind == "stores" and name.startswith("huddle/"))]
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


A_PLAY = "(path, started_at) IN (SELECT path, started_at FROM plays WHERE ended_how IS NOT NULL LIMIT 1)"


def history(change):
    def plant(new):
        db = sqlite3.connect(new / "databases/plays.db")
        db.executescript(change)
        db.commit()
        db.close()
    return plant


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


# What is planted, and the line that must say so.
PLANTED = {
    "a playlist's last song gone": (lambda new: edit(new / "files/datastore/playlists.json", last_song_gone), r"lost: .*playlists\.json/playlists/\d+/songs/"),
    "the queues gone": (lambda new: (new / "files/datastore/queues.json").unlink(), r"lost: files/datastore/queues\.json$"),
    "a queue there twice": (lambda new: edit(new / "files/datastore/queues.json", lambda book: {**book, "queues": book["queues"] + book["queues"][-1:]}), r"^ +files/datastore/queues\.json/queues/\d+: "),
    "Songs friends send me another choice": (lambda new: edit(new / "files/datastore/settings.json", received_another), r"changed: .*/huddle/received: "),
    "a setting the other way": (lambda new: edit(new / "files/datastore/settings.json", lambda settings: first_switch_turned(settings)[0]), r"changed: files/datastore/settings\.json/"),
    "one play gone": (history(f"DELETE FROM plays WHERE {A_PLAY}"), r"lost: databases/plays\.db:plays\["),
    "a play that ended another way": (history(f"UPDATE plays SET ended_how = 'made-up' WHERE {A_PLAY}"), r"changed: databases/plays\.db:plays\[.*\.ended_how: "),
    "a play there twice": (history(f"INSERT INTO plays (path, started_at, heard_ms, counted) SELECT path, started_at + 1, heard_ms, counted FROM plays WHERE {A_PLAY}"), r"^ +databases/plays\.db:plays\[.*: row"),
    "a time covered made up for an old play": (history(f"UPDATE plays SET covered_ms = heard_ms WHERE {A_PLAY}"), r"^ +databases/plays\.db:plays\[.*\.covered_ms: "),
    "the play still open gone with no end": (history("DELETE FROM open_plays; UPDATE plays SET ended_how = NULL, ended_at_ms = NULL WHERE started_at = (SELECT MAX(started_at) FROM plays WHERE output IN ('tv', 'other'))"), r"lost: databases/plays\.db:open_plays\["),
    "a history not brought up": (history("PRAGMA user_version = 15"), r"changed: databases/plays\.db:version: 14 -> 15"),
    "a friend's photo cut": (lambda new: (new / "files/huddle-photos/f1.jpg").write_bytes(b""), r"changed: files/huddle-photos/f1\.jpg: "),
    "a store started over": (lambda new: (new / "files/books-started-over").touch(), r"KJB says it lost data or crashed: files/books-started-over"),
    "a file nobody knows": (file_begun("files/cast/other.log", "01-20 08:00:00 another line of Google's library\n"), r"^ +files/cast/other\.log$"),
    "the TV's log of music on a TV": (file_begun("files/cast/tv.log", "01-20 08:00:00 on the TV\n"), r"^ +(?:changed: )?files/cast/tv\.log"),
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
    "a finished book not finished": (book_changed("The Salt Archive", finished=False), r"^ +The Salt Archive: "),
    "a started-over book finished": (book_changed("The Quiet Mill", finished=True), r"^ +The Quiet Mill: "),
    "a half-heard book from its start": (book_changed("Lantern Keeper", partIndex=0, positionMs=0), r"^ +Lantern Keeper: .*'place': None.*must be .*'place': \(1, 600000\)"),
}
PLANTED_RESTORED = {
    "a queue without its name": (queue_named("q11", lambda queue: queue.pop("name", None)), r"lost: queues\.json/queues/\d+/name"),
    "a song gone from a queue": (queue_named("q6", lambda queue: queue["items"].pop()), r"lost: queues\.json/queues/\d+/items/"),
    "a queue in none of the lists": (edit_reading("queues.json", lambda book: {**book, "saved": book["saved"][:-1]}), r"lost: queues\.json/saved/"),
    "a started-over book finished": (PLANTED_BOOKS["a started-over book finished"][0], r"(?:lost|changed): books\.json/.*finished"),
}
PLANTED_BACK = {
    "a play gone": (edit_reading("plays.json", lambda held: {**held, "plays": held["plays"][1:]}), r"lost: plays plays "),
    "a play there twice": (edit_reading("plays.json", lambda held: {**held, "plays": held["plays"] + held["plays"][-1:]}), r"not in the backup, or twice: plays plays "),
}
PLANTED_READ = {
    "Songs friends send me another choice": (edit_reading("settings.json", received_another), r"changed: settings\.json/huddle/received: "),
    "the time of a queue not playing another": (queue_changed(False, lambda queue: queue.update(updatedAt=queue["updatedAt"] + 1)), r"changed: queues\.json/queues/\d+/updatedAt: "),
    "the time of the queue playing gone": (queue_changed(True, lambda queue: queue.pop("updatedAt")), r"lost: queues\.json/queues/\d+/updatedAt"),
    "the queue playing at another song": (queue_changed(True, lambda queue: queue.update(index=queue["index"] + 1)), r"changed: queues\.json/queues/\d+/index: "),
    "a song gone from the queue playing": (queue_changed(True, lambda queue: queue["items"].pop()), r"lost: queues\.json/queues/\d+/items/"),
}


def planted(*folders, faults=PLANTED, judge=kept):
    *others, new = folders
    caught = True
    for what, (plant, line) in faults.items():
        with tempfile.TemporaryDirectory() as aside:
            copy = pathlib.Path(aside, "new")
            shutil.copytree(new, copy)
            plant(copy)
            # Every line, or the one meant could be past the last shown.
            with contextlib.redirect_stdout(io.StringIO()) as said, mock.patch.object(sys.modules[__name__], "SHOWN", None):
                missed = judge(*others, copy)
        # Red by the line meant for it, in a list of what is wrong, whose title is in capitals.
        lists = re.findall(r"^[A-Z',. ]+: \d+\n((?:   .*\n)*)", said.getvalue(), re.M)
        red = [words.strip() for words in "".join(lists).splitlines() if re.search(line, words)]
        missed = missed or not red
        print(f"{'MISSED' if missed else 'caught'}: {what}{'' if missed else f': {red[0]}'}"[:300])
        caught = caught and not missed
    return caught


def planted_since(old, new):
    # The oldest: A_PLAY may find one of those played since.
    fault = (history("DELETE FROM plays WHERE started_at = (SELECT MIN(started_at) FROM plays)"), PLANTED["one play gone"][1])
    return planted(old, new, faults={"an old play lost": fault}, judge=since)


def planted_read(old1, old2, new):
    return planted(old1, old2, new, faults=PLANTED_READ, judge=read)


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
    """Whether the old version, over the same phone, ends with the half-heard book finished and at its start: else `ended` proves nothing."""
    there = shelf(back)["Lantern Keeper"]
    away = isinstance(there, dict) and there["finished"] and there["place"] is None
    print(f"{WAS} ends with it at {there}: {'the case is reached' if away else 'THE CASE IS NOT REACHED'}")
    return away


def planted_books(old2, new2):
    return planted(old2, new2, faults=PLANTED_BOOKS, judge=books)


def planted_back(made, backup, back):
    """The same faults in the phone its own stores restored, and a play lost and one twice."""
    return planted(made, back, faults=PLANTED_RESTORED, judge=lambda *two: restored(*two, "stores", "old")) and planted(backup, back, faults=PLANTED_BACK, judge=came_back)


def planted_restored(made, old_locked, new_locked):
    caught = True
    for by, back in (("old", old_locked), ("new", new_locked)):
        print(f"in the one made by the {by} version:")
        caught = planted(made, back, faults=PLANTED_RESTORED, judge=lambda *two: restored(*two, "locked", by)) and caught
        # The other version's backup is no such one, either way.
        with contextlib.redirect_stdout(io.StringIO()):
            missed = restored(made, back, "locked", "old" if by == "new" else "new") or restored(made, back, "plain", by)
        print(f"{'MISSED' if missed else 'caught'}: taken for a backup by the other version, or for a plain one")
        caught = caught and not missed
    return caught


ok = {
    "same": same, "kept": kept, "since": since, "once": once, "books": books, "ended": ended, "reached": reached, "read": read, "back": came_back, "restored": restored, "sealed": sealed,
    "planted": planted, "planted-since": planted_since, "planted-books": planted_books, "planted-read": planted_read, "planted-restored": planted_restored, "planted-back": planted_back,
}[sys.argv[1]](*sys.argv[2:])
print("OK" if ok else "RED")
sys.exit(0 if ok else 1)
