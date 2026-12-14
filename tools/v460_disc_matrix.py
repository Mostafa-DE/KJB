#!/usr/bin/env python3
"""Writes BookStateTest's v460 disc matrix: what 4.6.0's two disc pieces of a book read as after each change to a file.

    python3 tools/v460_disc_matrix.py > app/src/test/resources/books/v460-disc-matrix.txt

The expected reads come from BookState.found's written rules and v4.6.0's placeOf, modelled here on their own, not from
the Kotlin code. The grid: 3 layouts x 8 states of the two pieces x the one played last (when both were) x 8 changes to
one file = 288 rows. Left out: neither piece played (no entry, nothing to read), and the other played order when one
piece never played (one played time). A row is tagged J26, J27 or J31 only when that ruling changes its read: the same
row read by the rule before it differs.
"""
import re
import sys

LAYOUTS = ["2+2 CD1/01.mp3", "2+2 CD2/02.mp3", "2+1 CD1/01.mp3"]
STATES = [(t, o) for t in ("unfinished", "finished", "never") for o in ("unfinished", "finished", "never") if (t, o) != ("never", "never")]
CHANGES = [
    "renamed, same id", "renamed, new id", "moved up to the book's folder, new id", "moved up to the book's folder, same id",
    "moved into another disc folder, same id", "deleted", "deleted, a file of its name and size in another disc folder, new id",
    "replaced in place, new id",
]
# Each ruling, and the rule before it that the tag checks the row against.
J26 = "J26: the piece played last gives a place by 4.6.0's rule, before an older piece's"
J27 = "J27: never another disc's file of its name and size, though the one free file"
J31 = "J31: a finished book reads at its start, never by 4.6.0's rule for a file gone"


def folder(path): return path.rsplit("/", 1)[0] if "/" in path else ""
def name(path): return path.rsplit("/", 1)[-1]


def disc_folder(path):
    match = re.fullmatch(r"CD(\d+)", folder(path))
    return int(match.group(1)) if match else -1


def files_of(layout):
    count = {1: 2, 2: 1 if layout.startswith("2+1") else 2}
    return [dict(path=f"CD{disc}/0{track}.mp3", track=track, disc=disc, id=60 + 10 * disc + track) for disc in (1, 2) for track in range(1, count[disc] + 1)]


def change(what, song):
    def at(path, sid=song["id"]): return dict(song, path=path, id=sid)
    renamed = song["path"][:-4] + " Harbour.mp3"
    return {
        CHANGES[0]: [at(renamed)], CHANGES[1]: [at(renamed, 990)], CHANGES[2]: [at(name(song["path"]), 990)],
        CHANGES[3]: [at(name(song["path"]))], CHANGES[4]: [at("CD3/" + name(song["path"]))], CHANGES[5]: [],
        CHANGES[6]: [at("CD3/" + name(song["path"]), 990)], CHANGES[7]: [at(song["path"], 990)],
    }[what]


def read(layout, states, last, what, before=()):
    """(the file the place is on or None, ms, finished, speed, played, why), by the rules; `before` reads a ruling's row by the rule before it."""
    songs = files_of(layout)
    target = next(s for s in songs if s["path"] == layout.split(" ")[1])
    # Play order: no disc folder first, then by disc folder, track, name.
    book = sorted([s for s in songs if s is not target] + change(what, target), key=lambda s: (disc_folder(s["path"]), s["disc"], s["track"], name(s["path"])))
    paths = [s["path"] for s in book]
    mine = [s for s in songs if folder(s["path"]) == folder(target["path"])]
    others = [s for s in songs if s not in mine]
    pieces = []
    for who, files, on, ms, speed, played, state in (
        ("this piece", mine, target, 300_000, 1.25, 10 if last == "other" else 20, states[0]),
        ("the other piece", others, others[0], 120_000, 1.5, 10 if last == "this" else 20, states[1]),
    ):
        if state != "never":
            unfinished = state == "unfinished"
            pieces.append(dict(who=who, parts=[s["path"] for s in files], ids=[s["id"] for s in files], on=on["path"] if unfinished else None,
                               ms=ms if unfinished else 0, speed=speed, played=played, finished=not unfinished))
    holds = {p for piece in pieces for p in piece["parts"]}
    gone = [(p, i) for piece in pieces for p, i in zip(piece["parts"], piece["ids"]) if p not in paths]
    free = [s["path"] for s in book if s["path"] not in holds] if gone else []
    ids = {s["path"]: s["id"] for s in book}
    moved, how = {}, {}
    for path, sid in gone:
        # By its id: the same name in another folder, or another name in its folder.
        by_id = [p for p in free if ids[p] == sid and (name(p) == name(path)) != (folder(p) == folder(path))]
        # By its name and size (all files here are one size) only onto the one free file, in the book's own folder.
        one = len(free) == 1 and (J27 in before or folder(free[0]) == "") and name(free[0]) == name(path)
        if by_id or one:
            moved[path], how[path] = (by_id or free)[0], "its file found by its id" if by_id else "its file found by its name and size, the one free file, in the book's folder (J20)"
    split = [piece for piece in pieces if any(p not in paths and p not in moved for p in piece["parts"])]
    last_played = max(pieces, key=lambda piece: piece["played"])
    held = {moved.get(p, p) for piece in pieces if piece["finished"] for p in piece["parts"]}
    fresh = [p for p in paths if p not in held]
    # Finished when every piece was and holds every file; a file found nowhere may be the new one, so it stays finished.
    finished = all(piece["finished"] for piece in pieces) and (not fresh or bool(split))
    tail = (finished, last_played["speed"], last_played["played"])

    def kept(piece): return piece["on"] or piece["parts"][0]
    def pointed(piece): return moved.get(kept(piece), kept(piece))

    def next_of(piece):
        """v4.6.0's placeOf in the folder of the file the piece was in: the first file there not passed, its own or no entry's."""
        passed = piece["parts"][: piece["parts"].index(kept(piece)) + 1]
        return next((p for p in paths if folder(p) == folder(kept(piece)) and p not in passed and (p in piece["parts"] or p in free)), None)

    def by_rule(piece, place_tail, also=""):
        nxt = next_of(piece)
        if nxt is None:
            return (None, 0) + place_tail + (f"{piece['who']}'s file found nowhere and nothing after it in its folder: the start, still played (J22){also}",)
        if nxt in piece["parts"]:
            return (nxt, 0) + place_tail + (f"4.6.0's rule in {piece['who']}'s folder: its next part, at its start{also}",)
        return (nxt, piece["ms"]) + place_tail + (f"4.6.0's rule in {piece['who']}'s folder: a file no entry holds, the kept one renamed, at the same second{also}",)

    if finished:
        if J31 in before and last_played in split and pointed(last_played) not in paths:
            return by_rule(last_played, tail)
        return (None, 0) + tail + ("every piece finished, and every file theirs or one found nowhere that may be the new one: finished, at the start",)
    played = sorted([piece for piece in pieces if not piece["finished"]], key=lambda piece: -piece["played"])
    gives = [piece for piece in played if piece not in split or pointed(piece) in paths or (J26 not in before and next_of(piece))]
    source = (gives or played or [None])[0]
    if source is None:
        return (fresh[0], 0) + tail + ("no unfinished piece: the start of the first file no finished piece holds",)
    also = ("" if last_played["finished"] or source is last_played else f", as {last_played['who']}, played later, gives none") + \
           ("" if source is last_played else "; speed and time of the one played last")
    if source not in split or pointed(source) in paths:
        return (pointed(source), source["ms"]) + tail + (f"{source['who']}'s place, {how.get(kept(source), 'its file where it was')}{also}",)
    return by_rule(source, tail, also)


def main():
    rows = ["# Written by tools/v460_disc_matrix.py (see there how to regenerate): BookStateTest's v460 disc matrix. \"this\" is",
            "# the piece the changed file is in. Columns: layout (the discs' files, the one changed) | this piece, the other |",
            "# played last | change | the file the place is on (NEW: the changed file, -: none, the start) | ms | finished |",
            "# speed | played | why"]
    for layout in LAYOUTS:
        for states in STATES:
            for last in ["this", "other"] if "never" not in states else ["-"]:
                for what in CHANGES:
                    on, ms, finished, speed, played, why = read(layout, states, last, what)
                    for ruling in (J26, J27, J31):
                        if read(layout, states, last, what, before=(ruling,))[:5] != (on, ms, finished, speed, played):
                            why += "; " + ruling
                    news = [s["path"] for s in change(what, dict(path=layout.split(" ")[1], id=0, track=0, disc=0))]
                    shown = "-" if on is None else "NEW" if on in news and on != layout.split(" ")[1] else on
                    rows.append(" | ".join([layout, ", ".join(states), last, what, shown, str(ms), str(finished).lower(), str(speed), str(played), why]))
    sys.stdout.write("\n".join(rows) + "\n")


main()
