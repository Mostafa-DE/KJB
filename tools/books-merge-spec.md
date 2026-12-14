# Books merge spec: 4.6.0 pieces read as one book

What a book shows when 4.6.0 kept its discs (or other files) as separate books, after each kind of change to a file. One row per rule. The matrix oracle (tools/v460_disc_matrix.py) implements this table row by row and cites the row ids. The code follows the table.

## Scope and defaults

**(a) The input events this table covers** (a closed list):

| Group | Rows |
|---|---|
| No file changed | R1 to R9, H1 to H3, G10 to G12 |
| Files added, deleted or renamed (same or new id) | E1 to E4, E10 to E13, E15 to E21, F1, F2, F5, G2 to G9, G13, K1, K2, D1, P2 to P4 |
| Moved inside or out of the book | M2 to M6, E5 to E9, E14, F1 to F4 |
| Album retag, P1 sets, mark or unmark as a book | M1, S1, S2, E14, P1 to P5, D2 to D4, G13, MK1 to MK7, W6, W7, W11 |
| Hidden or filtered; absent (deleted, unmounted, a partial scan, missing permission, a move with a new id) | X1 to X7, MK3, MK5, D1, W4, W5, W8 to W10 |
| The 4.6.0 upgrade | M7 to M9, V1 to V9, K1, K2 |
| Duplicate ids | D5, D6, M4 |
| Writes | W1 to W11 |

**(b) The default, for any state or event outside that list:**
- writes delete only the entries whose files the merged entry lists, and claimed duplicates; absent, filtered and shared entries are kept untouched, and an absent entry is never deleted by anything;
- finished is never SET by a read, and a stored finished flag is never rewritten by a read;
- the place is the most recent readable piece's own saved place; with none, the start of the first file no played piece holds; with neither, the last resort: if any piece was played, rule B's clause 3 (the end of the place piece's disc's last remaining file, else the book's end); if no piece was ever played, the start of the book's first file. None of these is ever a file an unfinished piece has passed, at its start. A rule-B place is display only: no write stores it by itself (Words, rule B).

Why the default is safe:
1. **No stored data is lost.** A read writes nothing. A write deletes only the entries whose files the merged entry lists (their state is now in it) and claimed duplicates (whose paths an earlier entry holds; 4.6.0 read only that one, BookStore.kt:86). An absent entry is never deleted, whatever made it absent, so a file that returns finds its entry. Marks and bookmarks are never rewritten (J40).
2. **No backward jump onto heard audio.** A readable piece's own saved place is where its listener stopped, not a file it passed. A file no played piece holds was never played. The last resort is a file's END when a piece was played, which plays nothing of it again (Play there plays nothing and writes nothing, X7), or the book's first file when nothing was ever played, which is unheard. So none of the three options lands on heard audio. Supersession keeps a returning older entry from taking the place back.
3. **No finished change by itself.** A read writes no flag. A write sets finished only as its own act does (the end reached, Mark finished, Start over, playing past the start: V3, V4), never from a read, and never from Play at a rule-B END place, which plays nothing (X7). A returning finished entry still covers its files, so its disc stays finished.

**(c) Reviewer note:** a new case outside the list that the default handles safely is a NIT, not a blocker. It is a blocker only when it shows data loss, a wrong finished state, or a backward jump onto heard audio. Rows that contradict each other are still blockers.

## Words

- **Book order:** the merged book's play order:
  - first, loose files in the book folder;
  - then disc folders by their number (CD1, CD2, ...); two disc folders with the same number ("CD1" and "Disc 1") by folder name, runs of digits by value, then path;
  - within each disc, 4.6.0's order exactly (`partOrder`, Books.kt:199-202): by disc tag and track when every file of that disc has a track number, else (one file without a track number is enough) the whole disc by file name with runs of digits by value (`naturalCompare`, :205); then by path.

  A gone file sits where its stored path would sort: its disc folder's number, then its name. In a disc ordered by track, it sits just before the next file of its entry's stored list that still exists, or at the disc's end when none does. Rule B, E15 and rule BM use this.
- **Book folder:** the folder the book's disc folders sit directly in, and where its loose files sit.
- **Disc:** a disc folder of the book, or the book folder for its loose files.
- **An entry's files today:**
  - each stored file still at its path;
  - each gone stored file that is matched (M2, M4, M9);
  - the file rule N takes as its gone kept file renamed (a stand-in).

  A file belongs to one entry at most. Entries are walked in the order of pieces, so a path stored on several entries (a folder book under its id and its pre-PF10 id, BookStore.kt:95-99) belongs to the first in that order, as entryOf's played-last pick (:86). A later entry keeps only its remaining files; one left with none is a claimed duplicate (below, D5).
- **Absent and filtered (J42: hidden is inert, absent is never deleted):**
  - a file is ABSENT when it is not in the current library, whatever the reason: deleted, an unmounted volume (an SD card or USB drive removed), a partial or running scan, missing or revoked storage permission, a move with a new id, or `.nomedia`. No proof is needed, as nothing absent is ever deleted, by a read or a write;
  - a file is FILTERED when it is in the library but filtered out: Hidden songs, Folders to skip, "Not a book" (4.6.0 Books.kt:84-90, :152-170). That is the user's own choice, so it stays inert;
  - a returning file reads directly again at its path; one returning under a new id is matched as any other (M2, M4, rule N within its own 4.6.0 book). There is no other mechanism.

  The matching rules and rule N treat a filtered file as absent for the read only; nothing written follows from that (W5).
- **An entry with no file today** is, in this order:
  1. a FILTERED entry, when one of its stored files is filtered: no piece of any book. It is kept and inert (like MK3), never counts toward finished, place, speed or played time, no write removes it, no write supersedes it, and it is a normal piece again when the filter is lifted (X1 to X3);
  2. a CLAIMED duplicate, when its stored paths all exist and are claimed by an earlier entry in the order of pieces (one with some claimed and the rest gone counts too): never the place piece, never keeps the book unfinished, as 4.6.0 read only the first (D5);
  3. SET ASIDE (absent), when its files are absent from the library, for any reason (D1). Nothing ever deletes it. An unfinished one keeps the book unfinished, and as the place piece gives a rule-B place (E15), read only, until a newer write supersedes it.
- **An entry's 4.6.0 book:** the 4.6.0 book its key names: a folder entry's key is its folder plus its album (`folderBookId`, `folderBookAlbum`, Books.kt:136, :146-150); an `.m4b` part's, or a song marked as a book's, is its own path (:167, :189).
- **Piece:** a 4.6.0 entry whose 4.6.0 book maps into this book, never by folder alone:
  - a folder entry, when its folder is this book's folder or a disc folder (M1) directly in it, whether or not that folder is still there, and its album is this book's album (a missing album matches only a missing one);
  - an `.m4b` entry WITH a file today, only when P1 groups that file with this book: the same folder, the same album tag read from the file, the same part-free title (empty is allowed), and a real part number;
  - an `.m4b` entry with NO file today, by its stored title only when that title has a part number (P1) and exactly ONE P1 set in its path's folder has that part-free title. With two, it is refused and maps nowhere (S2), the same refuse-on-ambiguity rule as M4 and M9. A 4.6.0 single entry stores no album (`folderBookAlbum` of a path is null), so the album cannot settle it. A stored title with no part number maps by its path only;
  - an entry whose key names another folder or album, ONLY when the matching rules find its files here: M9's follow of a moved set, or the files of a split (S1, E14) still at their paths. Never by folder proximity, and never for an entry with no file today; such an entry maps by its key only;
  - an entry keyed by a path (a standalone `.m4b`, or a song marked as a book): a piece of the single book of that path while it has a file today, at its path or matched (M2: a standalone `.m4b` renamed with the same id still counts) (V1, BookStore.kt:95-99), unless P1 groups that file into a set (then the `.m4b` bullets above). This covers the lone part left when a two-part set loses one part.

  Otherwise no book reads it (S2). A filtered entry is no piece of any book (J42). One entry can be a piece in two books (E14, S1).
- **Entries this version writes:** under a merged id (a P1 set's, `folderBookId(folder, title + NUL + album)`, or a disc book's, `folderBookId(book folder, album)`), they are read by the same rules, keyed by that id (a write makes one, W1): its folder, album and, for a set, title name its book. When that book regroups later (a set shrinks to one part, a disc folder renamed out of M1), the entry reads as a split (S1): through its files still at their paths.
- **Match first, then set aside (J39):** the matching rules (M2, M4, M9, then rule N) run for every entry before any is judged gone. Only an entry with no file today is set aside (D1).
- **Kept file:** the file a piece's place is on: its saved path, or, in an entry with no saved path, that part number in its own stored list (K1).
- **A piece at its start:** its place is its own first stored file at 0 seconds, or the default (part 0, 0 seconds, no path) that withSpeed and markFinished store. Any other place is "a place".
- **Free file:** a file of the book that no entry holds and that is no stand-in.
- **Played:** has a played time.
- **Latest activity:** the later of an entry's `writtenAt` and its played time (max(lastPlayedAt, writtenAt)). A 4.6.0 entry has no `writtenAt`, so its latest activity is its played time. It orders pieces (step 1) and decides supersession; the played time shown (step 8, H2) is the played time alone.
- **A superseded entry (J41):** once this book has a merged entry (W1), every other entry of this book, absent (set aside), returning or shared with another book (S1, E14), but never a filtered one, is superseded for THIS book when its latest activity is not newer than the merged entry's `writtenAt`. An entry with neither field is never newer. A superseded entry gives no place, speed or played time; an unfinished one does not keep the book unfinished, and its files today read like new, uncovered files; a finished one still covers its files today (G1 (a)). Every write, Mark finished included, supersedes the older absent unfinished entries (W8). A shared entry is still read fully by the other book. With no merged entry for this book yet, every entry counts as before (W6).
- **Set-aside entries:** a set-aside entry covers no file. An unfinished one keeps the book unfinished (O2, G1) unless superseded; a finished one does not block. They are in the order of pieces only to pick the place piece. R1, the speed (step 7, H1) and the played time (step 8, H2) skip them, except the place piece.
- **Disc order:** the book order of the disc folders (the book folder's loose files first).
- **Order of pieces (J37):** over all the book's entries, set-aside ones included:
  1. latest activity, latest first; a piece with neither `writtenAt` nor a played time after every one that has one. So a merged entry written by Mark finished, which sets no played time (BookStore.kt:147), still sorts first for its own book and owns its files (W11);
  2. then a piece with a place before one at its start;
  3. then disc order of the kept file's disc;
  4. then the place further into book order: the later kept file, then the later second;
  5. then the kept file's path in book order (a gone one where its stored path sorts);
  6. then the entry id, in plain string order, so the order is always total.

  "Played last" means first in this order (the latest activity).
- **The place piece (one place rule):** the first unfinished entry in the order of pieces that was played or has a place, among ALL the book's entries, set-aside ones included; never a claimed duplicate, a filtered entry, or a superseded entry. If it has a file today, its place applies (rows E and F). If it has none, E15 applies. It is used only when the book is not finished (G1).
- **Start:** the first file in book order, at 0.
- **The next-file rule (N):** 4.6.0's placeOf for a gone kept file (V2b), within the piece's OWN 4.6.0 book, plus J29: the files of its disc with the same folder and the same album tag of their own; for an `.m4b` part, none but itself. A never-played `.m4b` part, or a file with another album tag, is never a stand-in. Take the first of those files in book order that the place has not passed. "Passed" means the piece's stored files up to and including the kept one. That file is:
  - the piece's own file: at its start;
  - a free file: the kept one renamed, at the same second (a stand-in);
  - another entry's file, or another piece's stand-in: skipped (J29; 4.6.0 :119 would take it).

  Rule N runs in the order of pieces, so the first piece in order takes a free file first. So a new file stands in for the kept one only when it sorts before the piece's next own file. When no such file is left, the place is rule B's, shown at step 6 (E11); a finished book skips it (G11).
- **A disc, for rules N and B:** each `.m4b` part is a disc of its own, in book order, so rule B after part k goes to part k+1.
- **Readable and skipped pieces (rule B never recurses):** an unfinished piece other than the place piece, with a file today, is readable when its own place is read directly by rows E1 to E10 on a file of THIS book: its kept file is here, matched, or rule N finds a file for it here. A split entry whose kept file sits in the other book (E14) is readable here only when rule N finds it a file of this book (its own later file). One whose own place would itself need rule B is skipped. Rule B takes only readable pieces; with none left, clause 3 applies (E17).
- **Rule B (J33):** from where the kept file sits in book order (by its stored path when gone):
  1. the first file after that disc in book order that no finished piece covers (G1) and no skipped piece holds: when that file's disc has a readable piece, the first readable piece of that disc in the order of pieces gives its own place, which wins even over a new file sorting before it; else that file's start;
  2. else the next readable piece in the order of pieces: its own place; else the start of the first file in book order that no piece has passed, no entry holds, and no finished piece covers (a disc marked finished is never re-entered): an unheard earlier disc, a loose intro, or a new file;
  3. else, every remaining file being passed or covered, the END of the last file of that disc still in the book, as 4.6.0 did (BookStore.kt:117); if that disc has no file left, the end of the book's last file: the book's end.

  The book is not marked finished by this. A rule-B place is display only: no write stores it by itself (W1). A place is written only from real playback, the position advanced by playing. Play from a clause-3 END place plays nothing, writes nothing, and does not finish the book: it never reaches leave()'s finish (BookPlayback.kt:390-392) (X7, W4, W8). Play from a clause-1 or clause-2 place (an unheard file's start, or a readable piece's own place) plays real audio, and its progress is written normally (W1). The clauses' order rules: clause 1 first (a later disc's uncovered file, or that disc's first readable piece's own place: E19, E20); then clause 2 (the next readable piece's own place, which is the listener's real progress: E16, E18; and only when none is left, an earlier unheard file: E21); then clause 3 (E17). Clauses 1 and 2 never land on a file an unfinished piece has passed. A place at a file's end (clause 3) plays nothing of it again, and only arises when every remaining file is passed or covered.
- **The bookmark anchor (rule BM, MK4):** not rule B. The start of the next file in book order, after where the bookmark's stored file sits, that exists (in a track-ordered disc, the list used is that of the book's piece whose stored list holds the bookmark's path; with none, by name); else the end of the book's last file. It does not skip covered files, on purpose: a bookmark marks a spot, heard or not.

## 4.6.0 (`git show v4.6.0`)

- **V1** `BookStore.kt:85-100`: the entry is the one played last among those kept under the book's id, its id before PF10, and its files' paths. A tie goes to the first of those keys (:86).
- **V2a** `BookStore.kt:112`: the place is on the kept file, by path, wherever that file now sorts.
- **V2b** `BookStore.kt:113-120`: the kept file is gone from the book. 4.6.0 takes the first file in today's order not yet passed:
  - its own file, at its start (:118);
  - any other file, at the same second (:119);
  - none left, the book's end (:117).
- **V2c** `BookStore.kt:122-123`: with no saved path, or a saved path in neither today's book nor the stored list (a gone file past the 500th), it uses the part number in today's files, or the last file's start when out of range. A file past the 500th that is still there is V2a: withPlace saves its path (:135) though change stores only 500 (:197).
- **V3** `BookStore.kt:131-137`: playing saves the place, its path (:135) and the played time. A finished book becomes unfinished once the place is past the start.
- **V4** `BookStore.kt:140-149`:
  - finished() (:140-141) keeps the book at its start, with no path, and sets the played time;
  - markFinished() (:147) does the same but sets no played time;
  - startOver() (:144) puts it at the start, unfinished, and keeps the played time;
  - withSpeed() (:149) sets no played time.

  bookStatus (`Books.kt:308-317`) checks finished before played time.
- **V5** `Books.kt:161-182`:
  - an `.m4b`, or a song marked as a book, is a book of its own, its id its path (:167, :189);
  - other files group by folder AND their own album tag (:171, :186), with no fill;
  - a group is a book only when its folder is marked, or when every file has a book signal (:172-173); otherwise it is music;
  - a lone file left of a group is still that book (:176-177).

  So a file moved into another folder with the same album tag joins that folder's book and its entry. A renamed or moved `.m4b` is a new book with no entry (keysOf tries only its new path, `BookStore.kt:95-99`).
- **V6** `Books.kt:320-321`: Continue shows the unfinished book played last. A tie goes to the first book by title, then id (:182).
- **V7** `BookStore.kt:196-197`: an entry stores the book's first 500 files.
- **V8** `BackupRestore.kt:467-473`: a restored entry whose kept file was not found sits at (0, 0) with no path (:472).
- **V9** bookmarks:
  - a book card's sheet lists the bookmarks stored under its parts' paths (`ui/BooksScreen.kt:326`, `player/PlaybackExtras.kt:60-61`), so a bookmark on a path no part has is left out of it;
  - Tools > Bookmarks lists every stored bookmark path (`ui/BookmarksScreen.kt:53-60`): one no book has is its own group, with the song the resolver finds for it (:58), titled by its file name when none is found (:100-101).

## The owner's rules

- **O1:** place and speed come from the piece played most recently.
- **O2:** the book is finished only if every piece was.
- **O4 (split):** the place goes to the file it pointed into, the speed to every book, and finished carries over.
- **O5 (moved):** the state follows the files.
- **O6:** an entry that maps to no book is kept as it is.

## Lead rulings

| Ruling | What it says | Rows |
|---|---|---|
| J2 | The place comes from the first unfinished piece. With none, the first uncovered file (as rule B's clause 2 else-branch does when no other unfinished piece is readable). | R4, R6, rule B |
| J4 | Numbered `.m4b` parts group by folder, album and their part-free title. | P1 |
| J12 | When unsure, keep the state. | G2 |
| J13 | Finished is judged over the first 500 files. | M8 |
| J14, J16, J17, J18, J20, J23, J27 | Matching rules. | M2 to M6, E2, E5, E7, E8, E13 |
| J22 | A reset never clears the played time. | H2, S1 |
| J25 | Continue tie-break. | R8 |
| J26 | The piece played last decides the place. After a deletion, an older unfinished piece's own place is a resume point (rule B clause 2), never a file it has passed. | R3, R7, E11, E16 |
| J29 | Rule N passes over another entry's files. | N, E3, E10 |
| J31 | A finished book reads at its start. | G11 |
| J32 | The folder rule for finished; "covered" is defined through 4.6.0's grouping. | G1 to G9, G13, P4, S1 |
| J33 | Rule B: the next uncovered file (or its unfinished piece's place), else the next unfinished piece's place or the first unheard file, else that disc's end; never a file an unfinished piece has passed (replaces J21(c) and the book start). | E11, E15, E16, E17, E18, E19, E20, E21, P3, W4, W8, X7 |
| J34 | A kept file in another book is gone here, and no new file is it renamed; the place never moves into another book (replaces J19, J21(a)). | E14 |
| J35 | A part number names a file of the entry's own list. | K1 |
| J36 | When a book is Not started. | R1 |
| J37 | Order of pieces, and the speed when none was played. | Words, R1, R5, R9, G10, H1, D5, W6, W11 |
| J38 | A moved book follows as a set. | M9 |
| J39 | Match first, then set aside; one place rule, whose place piece may be set aside; an entry belongs to a book by its 4.6.0 key. Ambiguity refuses (M4, M9, the `.m4b` title map). | Words, E3, E15, D1, D2, D3, D4, D5, D6, P3 |
| J41 | Writes fold: a write to a book writes one merged entry and removes the entries that are pieces of this book only, as 4.6.0's change() did. | W1 to W11, D1, D4, D6 |
| J42 | Hidden is inert, absent is never deleted: a filtered entry is no piece; an absent entry is set aside, read only, and never removed by a read or a write; a newer write supersedes it. | Words, D1, M3, MK5, W1, W4, W5, W8 to W10, X1 to X7 |
| J40 | Marks and bookmarks are a read-time view: what is stored is never rewritten, and neither is ever deleted. Tools > Bookmarks stays as in 4.6.0. | MK1 to MK7 |

## How a book is read

1. **Files today.** For every entry, in the order of pieces: its stored files at their paths, then the matches (M2, M4, M9). A path stored on several entries belongs to the first (D5).
2. **Rule N,** in the order of pieces, for each entry whose kept file is still gone: it may take a free file as a stand-in. A file of another book is never a stand-in, and when the kept file now belongs to another book (E14), no file here stands in for it; rule N may still take this piece's own later file.
3. **Entries with no file today:** filtered (no piece, X1 to X3), else a claimed duplicate (D5), else set aside, absent (D1). Then supersession (Words). A set-aside entry belongs only to the book its 4.6.0 key maps into. It covers no file; an unfinished one keeps the book unfinished.
4. **Finished,** by the folder rule (G1). If finished: the start, with no path (G11); steps 5 and 6 do not apply, and steps 7 and 8 still do.
5. **Not started** (R1).
6. **Place:** the place piece's place (rows E and F), or E15 when it is set aside. A rule-B place is display only (Words, rule B). With no place piece, the start of the first file in book order that no finished piece covers (R6).
7. **Speed:** from the first piece in order. If no piece has a latest activity, from the first piece by steps 3 to 6 of the order whose speed is not 1x, else 1x (J37). Set-aside entries are skipped, except the place piece (E15).
8. **Played time:** the latest of the pieces' played times, never a `writtenAt`. Set-aside entries are left out, except the place piece (E15, H2).

## Matching and grouping

| id | Rule | Today | 4.6.0 | Verdict |
|---|---|---|---|---|
| M1 | Disc folders | A folder directly in the book folder, named CD, Disc, Disk or Part with a number (any case, any separator: "Disc 2", "Part 3", "CD1"), is one of its discs. "CD Collection" or "Disc Golf" is not. A disc-named folder straight in the Audiobooks folder, or at the top of a volume, is no disc: those hold many books. In the Audiobooks folder itself, files of one album tag are one book and each untagged file is a book of its own (J1), so a 4.6.0 untagged folder book there splits per file (S1). | Each folder and album is its own book (V5). | Deliberate change, B4: one book. J1 for the Audiobooks folder. |
| M2 | Found by id | A piece's file gone from its path is still its file when a free file has its id and has EITHER kept its name in another folder OR taken a new name in the same folder. | No matching by id. A same-folder rename is followed only by V2b, and only when it sorts first. | Deliberate change, J14, J18: the state follows (O5). |
| M3 | Renamed and moved, same id | Not found: the id rule refuses a new name in a new folder. For the place it reads as a deletion (E10, E11); an entry left with no file is absent, never deleted (J42). | V2b. | Same as 4.6.0 when the next file is the piece's own (:118) or a free one (:119); skipping another entry's file is J29. Accepted limit, J18: O5 would follow the file. |
| M4 | Found by name and size | Only when exactly one file is free, and it sits in the book folder itself: a file moved up out of its disc with a new id. Never a twin in a disc folder. If two entries match that one file (CD1/01.mp3 and CD2/01.mp3 of one size, both gone), the match is refused: neither entry takes it, the file stays free, and each reads its gone file by the deletion rows (E10 to E12, G4). Each entry stays a piece of the book its key names, with its place, finished flag and speed; S2 only when it has no file today AND its key maps to no book. | No matching. | Deliberate change, J20, J27. |
| M5 | Never another entry's file | A file another entry holds never matches. | n/a | Deliberate change, J16. |
| M6 | Joining by id alone | A piece found only by its ids joins a book only when its files came from that book's folder or a disc folder directly in it. A disc folder inside a disc folder is another book. | n/a | Deliberate change, J17, J23. |
| M7 | Entries 4.6.0 wrote | They hold no ids or sizes. At a library read, they get them once all their files are where they were kept. Until then, by path only. | Path only. | Deliberate change, B3. |
| M8 | The first 500 files | Finished and coverage (G1) are judged over the book's first 500 files in book order. A place on a file past the 500th is kept by its saved path. When that file is gone: rule N in its disc, then rule B. | V7: 500 stored. A place past them is V2a while its file is there; once that file is gone, V2c by number. | Deliberate change, J13. |
| M9 | A moved book | The pieces of one book that moved together follow as a set, when every piece's files are found: by id, or by name and size for the one free file; for entries with neither ids nor sizes, by title, author and each file's path relative to the book folder (`CD1/01.mp3`), paired by that relative path. A 4.6.0 entry's old book folder is the parent of its folder when that folder is a disc folder (M1), else that folder. Refused when two folders match the same title, author and relative paths (a second copy), or when one entry's files land in two different new books. Never onto an unmounted volume. A refused entry is kept unmapped (S2). With one file of the set not found, the set does not follow: each entry reads by path only (M7), then by the deletion rows. | Lost. | Owner rule O5, J38. |

## No file changed

| id | Pieces | The book shows | 4.6.0, per disc | Verdict |
|---|---|---|---|---|
| R1 | No piece finished, none played, none with a place (a speed-only entry is at its start) | Not started, no place. The speed of the first piece by steps 3 to 6 of the order whose speed is not 1x, else 1x: a saved speed is never dropped. | Not started. A speed-only entry keeps its speed (V4, withSpeed). | J36, J37: speed is a setting of the book, kept whether or not it was played. |
| R2 | One piece played, unfinished; the rest never played | That piece's place and speed and its played time. Unfinished. | That disc Listening, the rest Not started. | Owner rules O1, O2. |
| R3 | Two or more unfinished; one played last | The place and speed of the one played last, and the latest played time. | Each disc at its own place. | Owner rule O1, J26. |
| R4 | The unfinished piece played earlier; a finished one played last | The unfinished piece's place, the speed of the one played last, and the latest played time. Unfinished. | One Listening, one Finished. | Deliberate change, J2: a finished disc's start is no place to resume. |
| R5 | Every piece finished, played or not, each disc covered (G1) | Finished, at the start, no path. The speed by J37: the first piece in order when one was played, else the first by steps 3 to 6 of the order whose speed is not 1x. Set-aside entries are skipped (step 7): a finished book has no place piece, so a deleted finished disc played last gives no speed. | Each Finished (Books.kt:310 is checked before :311). | Owner rule O2, J31, J37. |
| R6 | Every played piece finished; a disc not covered (never played) | Unfinished, at the start of the first uncovered file in book order. The speed and played time of the first piece in order. Loose files sort first, so an unheard loose file (an intro) takes the place before finished discs, on purpose: it is the first file not heard. | Finished discs, plus a Not started one. | Deliberate change, J2: O1 would point at a finished disc. This is step 6's rule; it gives the same file as rule B's clause 2 else-branch when no other unfinished piece is readable. |
| R7 | Three or more pieces | The place comes from the place piece. With no file changed, pieces older than the place piece play no part in the place; after a deletion, an older unfinished piece's own place is a resume point (rule B clause 2). J26 picks among unfinished pieces, never a finished one played last (R4). | Each its own. | Owner rule O1, J26. |
| R8 | Continue shelf, equal played times | The book whose place is not its Start wins. Shelf order (title, then id) breaks the remaining ties. | The first by title, then id (V6). | Deliberate change, J25. |
| R9 | Pieces with equal played times (or none) | The order of pieces decides: a piece with a place before one at its start, then disc order, then the place further into book order, then the kept file's path in book order, then the entry id. | V1: first key. | Deliberate change, J37. |

## A change to the file the place is on (the place piece, the book not finished)

| id | Event | The book shows | 4.6.0, that disc | Verdict |
|---|---|---|---|---|
| E1 | Nothing changed | Its place. | V2a. | Same as 4.6.0. |
| E2 | Renamed in its folder, same id | Found by id (M2): the renamed file, at the same second, wherever it sorts. | V2b: the renamed file at the same second only when it sorts before the piece's next own file; otherwise that next file, at its start. | Same as 4.6.0 when it sorts first. Deliberate change otherwise, J14 (O5). |
| E3 | Renamed in its folder, new id | Not found by id. Rule N: the renamed file at the same second when it sorts before the piece's next own file; otherwise that next own file, at its start. With several new files of its own 4.6.0 book (same folder and album tag), the first one in book order. A one-file disc too: rule N runs before any set-aside. | V2b. | Same as 4.6.0 when the next file is the piece's own (:118) or a free one (:119). Skipping another entry's file is the deliberate change (J29). J39. |
| E4 | Replaced in place, new id | Its place: the path is unchanged. | V2a. | Same as 4.6.0. |
| E5 | Moved to another disc folder of the book, same id | Found by id: that file in its new folder, at the same second. | V2b in the old disc. The moved file joins the other disc's book if its album tag matches (V5), else it is music or a book of its own. | Deliberate change, J14 (O5). |
| E6 | Moved to another disc folder, new id | Not found: rule N (E10, E11). | V2b. | Same as 4.6.0. Accepted limit, J18: O5 would follow the file. |
| E7 | Moved up into the book folder, same id | Found by id: the moved file, at the same second. | V2b. The loose file is a book only if marked or every file has a signal (V5), else music. | Deliberate change, J14, J17. |
| E8 | Moved up, new id, the only free file | Found by name and size (M4): the moved file, at the same second. | As E7. | Deliberate change, J20. |
| E9 | Moved up, new id, other free files too (e.g. a disc never played) | Not found: rule N (E10, E11). | V2b. | Same as 4.6.0. J20 accepted (Grok r8 N1). |
| E10 | Deleted, a file not passed left in its disc | Rule N. | V2b :118-119. | Same as 4.6.0 when the next file is the piece's own (:118) or a free one (:119). Skipping another entry's file is the deliberate change (J29). |
| E11 | Deleted, nothing left in its disc that the place has not passed | Rule B: the next uncovered file after that disc, or the own place of that disc's readable piece; else the next readable piece's own place (E16, E18), or, with none left, the first unheard file (E21); else, with every remaining file passed or covered, the end of that disc's last file (E17). Example: the last disc, track 5 onward deleted, tracks 1 to 4 left: the end of track 4, as in 4.6.0, display only: Play there plays nothing and does not finish the book (X7). The played time and speed are kept. | V2b :117: that disc's end; later discs keep their own state. | Deliberate change, J33: one book has no disc end, so it goes on to the next resume point or unheard file. With every remaining file passed or covered, the same place as 4.6.0, but Play there no longer finishes the book (X7). |
| E12 | Deleted, with a file of its name and size in another disc folder | Never that twin (M4). Rule N, then B. | V2b. | Same as 4.6.0, J27. |
| E13 | Deleted, with a file of its name and size in the book folder, the only free file | Taken as the file moved up (M4): that file, at the same second. | V2b. | Deliberate change, J20 (accepted: it may be a copy). |
| E14 | The kept file now belongs to another book: a disc folder inside its disc, a regroup by tag or mark, or any folder outside the book | This book treats it as gone: rule N within this book, with no new file taken as it renamed, then rule B. The place never moves into another book. The other book reads the same entry by its own rows (there the kept file is present: E1). | Per group (Books.kt:171, :186): the old group loses the file (another folder, another album tag, or a song marked as a book, :167) and reads V2b (BookStore.kt:113-120). The file is in another 4.6.0 book, which has no entry unless it had one. | Deliberate change, J34 (replaces J19, J21(a)). Never onto a file an unfinished piece has passed; an older unfinished piece's own place is a resume point (rule B clause 2). A real split also copies the speed and finished flag to both books by O4 (S1). |
| E15 | Deleted, and the place piece has no file left after matching and rule N (it was the last file left of its disc, or the whole disc was deleted); the book not finished | It is set aside (D1), and is still the place piece: rule B from where its kept file sat (by its stored path). Its speed and played time count as a piece's (H1, H2). Example: CD1 unfinished at track 3, CD2 played later and its folder deleted: CD1 track 3 at its own place (clause 2, E16). Example: CD1 finished, CD2 halfway and the last disc, the CD2 folder deleted: Unfinished, at the end of CD1's last file (rule B clause 3: nothing after CD2, no other unfinished piece, no unheard file), display only; Mark finished is the way out (W4). When the set-aside disc was the book's only files, there is no book and no place to show; the entry is kept (S2). | That disc's book is gone; its entry stays, unread. | Deliberate change, J33, J39: the same act as E11 reads the same. An older unfinished piece is resumed at its own place, and the place is never put on a file that piece has passed. |
| E16 | CD1 unfinished, played earlier, halfway through track 5; CD2 the last disc and the place piece; CD2's last file, or all of CD2, deleted | Rule B clause 2: CD1's own place, track 5 at its saved position. The played time and speed of the first piece in order. | CD2 at its end (:117), or gone; CD1 at track 5 (V1, per disc). | Deliberate change, J2, J33: never a file an unfinished piece has passed. |
| E17 | CD1 and CD2 both unfinished, each on its last track; CD2 the last disc and the place piece; both last tracks deleted (earlier tracks remain) | Rule B from CD2: clause 1 finds nothing after CD2. CD1 is skipped: its own place would itself need rule B. No unheard file. Clause 3: the end of CD2's last remaining file, display only (X7). | Each disc at its end (:117). | Deliberate change, J33: rule B never recurses. |
| E18 | CD1 never played (no entry); CD2 unfinished at track 3, played earlier; CD3 played last, its folder deleted | Rule B from CD3 (E15): clause 1 finds nothing after CD3; clause 2 takes CD2's own place, track 3 at its saved second. CD1 is not reached first: a readable piece's own place wins over an earlier never-played disc. Unfinished (G8). | CD1 Not started, CD2 at track 3, CD3 gone. | Deliberate change, J33. Playing on to the end can mark the book finished with CD1 unheard, as 4.6.0 does for skipped files inside one folder book (BookPlayback.kt:390-392). Per disc, 4.6.0 finished only the book whose last part ended (:392), and CD1, another book (Books.kt:171, :186), stayed Not started (:311). |
| E19 | CD1 unfinished at track 5, played earlier; CD2 played last and its folder deleted; CD3 never played | Rule B from CD2 (E15), clause 1: CD3's first file, at its start, as CD3 has no readable piece. CD1's place is not taken: clause 1 comes first. | CD1 at track 5, CD2 gone, CD3 Not started. | Deliberate change, J33: the next unheard disc after the place. |
| E20 | CD1 the place piece, its last file deleted; CD2 never played; CD3 unfinished at track 2 | Rule B from CD1, clause 1: CD2's first file, at its start, as CD2 has no readable piece. CD3's place is not taken: clause 1 stops at the first uncovered file after CD1. | CD1 at its end (:117), CD2 Not started, CD3 at track 2. | Deliberate change, J33: the next file in book order, unheard. |
| E21 | CD1 never played (no entry); CD2 finished; CD3 the place piece and the last disc, its folder deleted | Rule B from CD3 (E15): clause 1 finds nothing after CD3; clause 2 finds no readable piece, so it takes the first unheard file: CD1's start. Unfinished (CD1 uncovered, CD3 set aside). | CD1 Not started, CD2 Finished, CD3 gone. | Deliberate change, J33: an earlier unheard disc only when no readable piece is left. |

## A change to another file

| id | Event | The book shows | 4.6.0 | Verdict |
|---|---|---|---|---|
| F1 | A file the piece passed: deleted, renamed or moved | Its place: the kept file is still there. | V2a. | Same as 4.6.0. |
| F2 | A later file of the piece: deleted, renamed or moved | Its place. | V2a. | Same as 4.6.0. |
| F3 | A file of another unfinished piece later in order | The place of the first piece in order. | Each disc its own. | Owner rule O1. |
| F4 | A file of a disc never played | The place of the place piece. The flag by G1: the disc is uncovered, so the book is unfinished (G8). | Not started disc. | Owner rule O1. |
| F5 | A new file added to the book | The place kept. The flag by G1. | V2a. | See G5, G8 and G13. |

## Finished

| id | Pieces and event | The book shows | 4.6.0, per disc | Verdict |
|---|---|---|---|---|
| G1 | The rule | Finished when no piece in the book is unfinished (a set-aside unfinished entry counts; a set-aside finished one covers nothing; a claimed duplicate, a filtered entry and a superseded entry do not keep it unfinished; a superseded finished entry still covers its files today), and every file among the first 500 is covered. A file is covered when: (a) it is a file today of a finished piece (stored, matched or its stand-in); or (b) 4.6.0's booksOf (V5) would put it in the same 4.6.0 book as a finished piece's file today: the same folder AND the same album tag of its own (a missing tag matches only a missing tag, Books.kt:186), and neither is an `.m4b` nor a song marked as a book (each a book of its own); or (c) it sits in the book folder and stands in for a finished piece's gone, unmatched file (a move-up nothing matched): as many book-folder files as there are such gone files, taken in book order, are covered; the rest are not. | Each 4.6.0 book its own flag. A folder with no entry is Not started. | Owner rule O2, J32, J39. |
| G2 | Every piece finished; a file renamed or moved and found (M2, M4) | Finished, at the start. | Finished. A moved file joins the other disc's book when its album tag matches (V5). | Owner rule O2, J12. |
| G3 | Every piece finished; a file, or every file of a disc, renamed in its disc with new ids, the same album tag (a one-file disc too) | Finished. A finished piece has no saved path (BookStore.kt:141, :147), so its kept file is its first stored file (K1). Rule N runs before any set-aside: when that file is gone, the first free file of its own 4.6.0 book (same folder and album tag) is its stand-in (a), and the other renamed files are covered by (b). | Finished: the folder book's id is unchanged, and :310 is checked first. | Same as 4.6.0, J39. |
| G4 | Every piece finished; a file deleted | Finished. | Finished. | Same as 4.6.0. |
| G5 | Every piece finished; a file with the same album tag added inside a finished disc's own folder | Finished: covered by (b). | Finished: the file joins that disc's book. | Same as 4.6.0, J32. |
| G6 | Every piece finished; a file gone and unmatched, and a new file in the book folder (a move-up nothing matched) | Finished: covered by (c). | Finished disc. The loose file is a book only if marked or with signals (V5), else music. | Owner rule O2, J32. |
| G7 | Every piece finished; a file moved into another finished disc's folder with that disc's album tag, unmatched (a twin there; renamed and moved) | Finished: covered by (b). | Finished: the file joins that disc's book (V5). | Same as 4.6.0. |
| G8 | Files in a disc folder no piece holds (a disc never played, or a new one) | Unfinished (the flag). The place is step 6's. | A Not started book (when marked or with signals). | Owner rule O2, J32. |
| G9 | One piece finished, another disc never played; a file of the finished one deleted or rewritten with a new id | Unfinished: the never-played disc is uncovered. The place is the first uncovered file in book order, at its start (R6). The speed and played time of the first piece in order. | Finished disc, plus a Not started one. | Owner rule O2, J32. |
| G10 | Every piece marked finished, none played | Finished, at the start. The speed by J37. | Each Finished (markFinished, V4). | Owner rule O2, J37. |
| G11 | A finished book, any change | At the start, no path, never on a later file. | V4. | Same as 4.6.0, J31. |
| G12 | A finished book played past its start | Unfinished. | V3. | Same as 4.6.0. |
| G13 | Every piece finished; a file the book takes in inside a finished disc's folder, with another 4.6.0 key (another or no album tag, or an `.m4b`) | Unfinished: (b) does not cover it. The place by step 6 (R6). | A book of its own (Not started) or music. | Owner rule O2, J32. |

## Pieces set aside, m4b part sets, entries 4.6.0 wrote

| id | Rule | The book shows | 4.6.0 | Verdict |
|---|---|---|---|---|
| D1 | An entry with no file today after matching and rule N, whose files are absent from the library for any reason (J42: a disc deleted, an unmounted volume, a partial scan, missing permission, a move with a new id), not filtered or claimed | Set aside: kept in `books.json`; nothing ever deletes it (J42). A newer write to its book supersedes it (W1, Words). It covers no file. An unfinished one keeps the book unfinished, and gives the place when it is the place piece (E15); a finished one does not block. | That disc's book is gone; its entry stays. | Owner rule O2 (the flag), O6 (the entry kept), J39. |
| D2 | A flat folder of standalone books (several `.m4b` files, or mp3 books with different album tags); one book deleted | Its entry is set aside under its own 4.6.0 key and is a piece of no other book there. Every other book keeps its own place, speed, played time and status. | Each its own book; the deleted one's entry stays, unread (BookStore.kt:95-99). | Same as 4.6.0, J39. |
| D3 | "Dune (Disc 1).m4b" and "Dune (Disc 2).m4b" in one folder with different album tags | Two books: P1 needs one album, so neither is a set and neither entry is a piece of the other book. When one is deleted, its entry maps to no book (no single P1 set in that folder has the title "Dune"; with two, refused), and the other keeps its own place, speed, played time and status. | Each its own book (V5). | Same as 4.6.0, J4, J39. |
| D4 | A deleted `.m4b` whose stored title has a part number, and exactly one P1 set in its folder has its part-free title ("Saga Part 3" gone, "Saga Part 1" and "Saga Part 2" a set) | Set aside, and a piece of that set, even when 4.6.0 kept it separate under another album: the entry stores no album (Books.kt:146-150). Refused when its part number equals that of a part of the set that is present (as P1's numbers must differ, :203-205): it then maps nowhere (S2). The harm of a wrong join is bounded: a finished one does nothing (it covers no file and does not block); an unfinished one keeps the set unfinished until the next write supersedes it (W1); played last, it lends its speed and played time (H1, H2), while the place still comes from the set's own readable piece by rule B. | Its own book, gone; its entry stays, unread. | Known limit, J39: the album cannot be checked. |
| D5 | One folder book kept in `books.json` under its id AND its pre-PF10 id (BookStore.kt:95-99), both listing the same paths | Entries are walked in the order of pieces: the first owns the shared paths: the one with the latest activity (step 1). The pair is 4.6.0's, with no `writtenAt` (a write of this version folds both, W1), so that is the one played last, as :86; on a tie, steps 2 to 5 of the order run first, while :86 takes the first key directly (the current id, then the pre-PF10 id, then the paths); they agree when both are at the same kind of place, as the current id sorts first in plain string order. With the first finished, the book reads Finished, at the start (G11). The other keeps no file: a claimed duplicate, never the place piece, never keeping the book unfinished. The next write folds both (W1). | entryOf reads the one played last; a tie takes the first key (:86). | Same as 4.6.0 except an equal played time, where step 2 can pick the pre-PF10 entry when only it has a place. J39, J41. |
| D6 | Two entries of one book share paths, and the later one in the order of pieces also lists a path the first does not | The later one keeps that path, so it stays a piece through it: it counts for finished and can be the place piece. The next write folds both (W1). | entryOf reads only the first (:86). | Deliberate change, J39: a file only it lists is its own progress. |
| P1 | Two or more numbered `.m4b` parts in one folder that is not the Audiobooks folder itself, each WITH an album tag, the same album, the same part-free title, and different numbers (Books.kt:202-205). A part-free title may be empty (titles only "Part 1", "Part 2"): such parts group by folder and album alone, so they join that album's folder book with any other files of that album in the folder (:218-229). The part number: a word Part, Pt, CD, Disc, Disk or Chapter, then spaces, dots, underscores or dashes, then digits; a spelled number ("Part Two") counts as its digits. The digit pattern is :261. Before that, a number spelled after Part, Chapter, Book or Disc (one to twenty, or a Roman numeral I to XL) reads as its digits (`spelled`, :310-327), but Book does not lead a part number: "Book Two" is none. Leading zeros are dropped ("Part 03" is 3), and the parts' numbers must differ: one repeated number rejects the whole stem, including the parts whose numbers are unique (:203-205). Nothing else is a part number: no trailing digits alone. The part-free title is the title without that number, compared by its letters and digits only, in any case, so brackets ("(Disc 2)") do not matter. | One book. Each part's 4.6.0 entry, under the file's path, is a piece. The folder is the group; for rules N and B each part is a disc of its own (Words, P3). | Each `.m4b` its own book (V5). | Deliberate change, B5, J4. |
| P5 | `.m4b` files that look numbered but are no P1 set: "1984" and "2001" untagged; "Episode 1" and "Episode 2" with a series album (no part word); parts with no album tag; files straight in the Audiobooks folder | Separate books, each with its own entry, place, speed and status. | Each `.m4b` its own book (V5). | Same as 4.6.0, J4. |
| P2 | A `.m4b` part renamed or moved, same id | Found by id (M2): its place, at the same second. | A new book with no entry; the old state is unread (V5, keysOf). | Deliberate change, J14 (O5). |
| P3 | A `.m4b` part renamed, new id | Not found by id, and rule N has no file: the part is a 4.6.0 book of its own, so nothing stands in. Its entry is set aside (D1). If it is the place piece, E15: rule B clause 1 from where it sat: the next part (part k+1), at its own place when that part is a readable piece, else at its start. | A new book with no entry. | Deliberate change, J33, J39: the place goes on to the next part, never onto another part at the saved second. |
| P4 | A `.m4b` part never played (no entry) beside finished parts | Uncovered: an `.m4b` is a 4.6.0 book of its own, so (b) never covers it. The book is unfinished (G1); the place by step 6 (R6). | Not started. | Owner rule O2, J32. |
| K1 | An entry with no saved path | The place is on that part number of its own stored list, as if that path were saved. When that file is gone: rule N, then B. A number past its own list: its last stored file still in the book, at its start; with none of its list left, E15 or D1. In practice such an entry is at (0, 0) (finished, Mark finished, Start over, or V8). | V2c: that number in today's files, which shifts when an earlier file is gone. | Deliberate change, J35: the stored list is what 4.6.0 pointed at when it wrote (V7). |
| K2 | An entry with no ids or sizes | No match by id, or by name and size, until a library read notes them (M7). A rename reads by rule N (E3). | Same. | Same as 4.6.0, except rule N's skip of another entry's file (J29). |

## Played time and speed

| id | Rule | The book shows | 4.6.0 | Verdict |
|---|---|---|---|---|
| H1 | Speed | The speed of the first piece in order, finished or not, even a 1x one over an older 1.5x. That is on purpose: O1 as written. Set-aside entries are skipped, except the place piece (E15). With no piece played, J37 (else 1x). | Per disc. | Owner rule O1, J37. |
| H2 | Played time | The latest of the pieces' played times (lastPlayedAt only; `writtenAt` orders pieces but is never shown). A reset to the start never clears it. Set-aside entries (D1) do not count, except the place piece (E15). | V3, V4 (startOver keeps it). | Owner rule O1, J22. |
| H3 | Listening or Not started | A book reset to its start stays Listening. Not started only by R1. | V4: Not started only with no played time and not finished. startOver keeps the played time, so a reset book stays Listening. | J22, J36. |

## Writes

| id | Event | Written | 4.6.0 | Verdict |
|---|---|---|---|---|
| W1 | Any write to the book: playing progress, reaching the end, Mark finished, Start over, a speed change | ONE merged entry under the book's id with the book's current state: stamped with `writtenAt`, the write's time (a new field; the code step adds it): the place: from real playback, the position the playing reached; a write that sets no place keeps the place piece's stored place, with its path (W5); a finished place is the start with no path, as finished() and markFinished() store, BookStore.kt:141, :147; a rule-B place (E11, E15) is never stored by itself (X7); the speed and finished flag after the write, the played time after the write or, for a write that sets none (Mark finished, Start over, a speed change), H2's played time, so Mark finished on a played book keeps it (J22), and the book's title, author and first 500 files with their ids and sizes. Removed: only the entries whose files this merged entry lists (pieces of THIS book only with files today) and claimed duplicates. Never an absent (set-aside) entry, a filtered entry, or an entry that is also another book's (W2): those are kept, and the write supersedes the older ones (Words). Older pieces' own resume points (rule B clause 2) are gone after the first write. | change() (BookStore.kt:196-201) writes one entry under the book's id and removes the others it was kept under (`books - keysOf(book)`, :201). | Same as 4.6.0 for the book's own keys (its id, its pre-PF10 id, its files' paths, :95-99, :201). Removing claimed duplicates, which 4.6.0 kept under their own ids, is a deliberate change (D5); absent entries are kept, as 4.6.0 kept them. J41. Older pieces' resume points go with the first write, as a book has one place, as in 4.6.0. A deliberate code change from the branch's removal of only the entries the book "holds wholly" (BookStore.kt:313-330). |
| W2 | A write to a book, with an entry that is also a piece of another book (a split, S1, E14) | That entry is kept, and the other book still reads it fully. For THIS book it is superseded by the merged entry unless its latest activity is newer (Words). Same id: when W1's key equals that entry's key, the old entry is first copied under the other book's id, unless that book already has its own merged entry; then this book's entry is written. The other book keeps its place. | One book held it. | Owner rule O4, J41. |
| W3 | A write to a book, with marks and bookmarks on its files | Untouched: they stay a read-time view. | Stored apart (V9). | J40, J41. |
| W4 | CD1 finished, CD2 halfway and its folder deleted (E15: Unfinished, at the end of CD1's last file, rule B clause 3); Play, then Mark finished | Play plays nothing, writes nothing, and does not finish the book (rule B is display only, X7). Mark finished writes the merged entry, finished; CD2's absent entry is kept, never deleted, and is older, so it is superseded: the book reads Finished and stays Finished (W8). | CD1 Finished; CD2's entry stays, unread. | Deliberate change, J33, J39, J41, J42: a book can always be finished, by Mark finished. |
| W5 | A write while the kept file is filtered or absent | A write that sets no place (a speed change) keeps the place on that file, with its path and second; it reads there again when the file is back. While away, the place reads by rule N. | V2a once the file is back. | J41, J42: not a delete; records untouched. |
| W6 | A disc folder's book (4.6.0 id: the disc folder plus the album) whose files are half retagged, so its unfinished entry, listing both halves, is a piece of two books (S1); Mark finished, or Play to the end, on the retagged half | That half's merged entry is written under its own id, finished, with `writtenAt`. Its latest activity is that `writtenAt`, newer than the old entry's, so it is first in the order of pieces and owns this half's files (How a book is read, step 1). The old entry is kept (W2), and is older, so it is superseded here: this half reads Finished, at the start (W11 compares the two acts). The other half still reads the old entry fully and keeps its place. | One book held both halves. | Owner rules O2, O4, J41: a book the user finished reads Finished, and the other half keeps its place. |
| W7 | A flat folder book (id `folderBookId(folder, album)`, Books.kt:136) whose files are half retagged, one half keeping the album, so that half's id is the old entry's id; a write to that half | The old entry is first copied under the other half's id (unless that half already has its own merged entry); then the merged entry is written under the shared id. The other half reads the copy and keeps its place; this half reads its new entry. | One book held both halves. | Owner rule O4, J41: one key is never both replaced and kept. |
| W8 | CD1 and CD2 finished; CD3 deleted for good while unfinished, so the book reads Unfinished (D1), at the book's end (rule B clause 3); Mark finished | The merged entry, finished, with a newer `writtenAt`, is first in the order of pieces (its latest activity), and supersedes CD3's absent unfinished entry: the book reads Finished and stays Finished. CD3's entry is kept, never deleted. Play at that END place plays nothing and writes nothing (X7), so Mark finished is the way out. | CD1 and CD2 Finished; CD3's book gone, its entry stays. | J41, J42: the way out; nothing deleted. |
| W9 | CD2 finished; CD2's folder moved out (its entry absent); a write; CD2 moved back (its paths again, new ids) | CD2's entry was kept. Its files are at its stored paths again, so it reads them; it is older than the merged entry, so superseded, and finished, so it still covers them (G1 (a)): the disc stays finished, and the place never lands on its audio. | CD2's entry under its own id, untouched; read again at its paths. | Same as 4.6.0 for CD2's finished state, J41, J42. |
| W10 | CD2 unfinished at track 4; CD2's folder moved out (its entry absent); a write; CD2 moved back | CD2's entry was kept; superseded (older), it gives no place, speed or played time and blocks nothing; its files read like new, uncovered files, so the book is unfinished (G8) and the place is step 6's. | CD2's entry untouched; CD2 its own book at track 4. | Deliberate change, J41, J42: the newer merged place wins; nothing deleted. |
| W11 | As W6, the two acts compared on the retagged half: Mark finished (sets no played time, BookStore.kt:147, so the merged entry keeps H2's played time, equal to the old entry's), or Play to the end (a new played time) | Both read Finished, at the start. In each, the merged entry's latest activity is its `writtenAt`, newer than the old entry's played time, so it sorts first, owns this half's files, and the old entry is superseded here. With the played time as step 1's key, Mark finished would tie with the old entry, which could claim the files and leave the new entry a duplicate. The played time shown (H2) stays the old one after Mark finished, and is the end's time after Play to the end. The other half reads the old entry fully, as in W6. | One book held both halves; markFinished kept the played time (:147). | Owner rules O2, O4, J22, J41: a book the user finished reads Finished, by either act. |

## Filtered or absent, never deleted (J42)

Each: not a delete; records untouched. With no write in between, the state is exactly as before once the filter is lifted or the files return. After a write, a filtered entry still returns as before; an absent one returns as a superseded entry (Words): a finished one still covers its files, an unfinished one gives no place and its files read as unheard.

| id | Event | The book shows | 4.6.0 | Verdict |
|---|---|---|---|---|
| X1 | CD2 added to Folders to skip; a write to the book (CD1 played); CD2 taken out of Folders to skip | While skipped: CD2's entry is a filtered entry, no piece; the book reads from CD1 alone. The write keeps CD2's entry. When the skip is lifted, CD2's entry is a piece again with its place, finished flag and speed. | CD2's book hidden; a write to CD1's book removes only CD1's keys (BookStore.kt:95-99, :201), so CD2's entry stays. | Same as 4.6.0, J42: not a delete; records untouched. |
| X2 | CD2 marked "Not a book"; a write; the mark lifted | As X1 (MK5). | As X1: CD2 is music, its entry untouched. | Same as 4.6.0, J40, J42. |
| X3 | A song inside a disc added to Hidden songs; a write; the song unhidden | The book reads without that song. Its entry is still a piece through its other files. A place on that song reads by rule N while hidden, and a write that sets no place keeps it there (W5), so it reads there again when unhidden. Not the kept file: after unhiding it is a file of the book again, covered as before (G1). Known limit, as 4.6.0 (change() stores today's parts, BookStore.kt:197): a write while it is hidden stores the files without it, so a later deletion of the kept file can let rule N take it at the same second. | The song hidden; the entry keeps its path; V2a once unhidden. | Same as 4.6.0, J42. |
| X4 | A disc's files on a volume that is not mounted (an SD card or USB drive removed); a write; the volume back | Its entry is absent (set aside), never deleted. While away, an unfinished one keeps the book unfinished, and as the place piece gives a rule-B place (E15), read only. When the volume is back, its files read directly again. A book wholly on that volume has no book to read or write; its entries stay as they are (S2). | The disc's book absent; its entry untouched. | Same as 4.6.0 for the records, J42: not a delete; records untouched. |
| X5 | A partial or still-running scan lists only some of the book's files; a write; the scan lists them again | Entries with no file listed are absent, never deleted. While the scan runs the book may read unfinished, with a rule-B place, display only (X7). When the files are listed again they read directly. Known limit, as 4.6.0 (change() stores today's parts, BookStore.kt:197): a write in between stores the merged entry's files without the unlisted ones, so a later deletion of the kept file can let rule N take an earlier returned file at the same second. | Read from what the scan listed; an entry is touched only by its own book's write. | J42: not a delete; records untouched. |
| X6 | Storage permission missing or revoked; the library unreadable or partial (LibraryRepository.kt:44-45); a write; permission back | Every entry with no file today is absent, never deleted; the book may read unfinished with a rule-B place while away, read only. When permission is back, the files read directly again. | Unreadable: no books; entries untouched. | Same as 4.6.0 for the records, J42: not a delete; records untouched. |
| X7 | One disc, one entry, the place on track 7 of 10; the scan lists tracks 1 to 4 only; Play; then the scan completes | While partial: the kept file is not listed, and rule N finds no file the place has not passed, so rule B clause 3 gives the end of track 4, the last file of that disc still listed (E11). Play plays nothing, writes nothing, and the book is not finished: leave()'s finish (BookPlayback.kt:390-392) is never reached. When the scan completes, the book reads track 7 again, at its stored second. | placeOf gives the end of track 4 (BookStore.kt:117); Play ends that last part at once and leave() marks the book finished (BookPlayback.kt:390-392). | Deliberate change, J33, J42: a rule-B place is display only; a partial scan never finishes a book or moves its place. |

## Splits and entries no book reads

| id | Rule | The book shows | 4.6.0 | Verdict |
|---|---|---|---|---|
| S1 | A 4.6.0 book now split in two (tags or marks) | The book holding the kept file has the place. The other book reads by E14, from its own files. The played time and speed are copied to both. The entry's finished flag carries over to both (O4), and G1 then judges each: an uncovered file in a half leaves that half unfinished. | One book. | Owner rules O4, O2, J22, J32. |
| S2 | An entry no book reads | Kept as it is. | Kept. | Owner rule O6. |

## Marks ("Mark as book", "Not a book") and bookmarks

All of these are a read-time view. A mark keeps its stored path, and a bookmark its stored path and position; nothing stored is rewritten or deleted.

| id | Rule | Today | 4.6.0 | Verdict |
|---|---|---|---|---|
| MK1 | A song or folder mark whose file or folder moved or was renamed | A song mark applies to its file when that file is matched (M2, M4). A folder mark applies to a folder when every file it noted is matched, all into that one folder, which holds nothing else (a disc folder's mark to the disc folder). Never while a volume its files were on is not mounted. | By path only: the mark stays on the old path. | Owner rule O5, J40. |
| MK2 | Two marks would apply to the same file or folder | Neither applies there. Both stay stored as they were. | n/a | J40. |
| MK3 | A song or folder mark whose file is gone and unmatched | Stays stored, inert. It never applies to another file. It applies again when the file comes back or is matched. | Kept on its old path. | J40. |
| MK4 | A bookmark in a book whose file is gone and unmatched | In the book's sheet: shown, and jumped to, at its anchor, rule BM (the start of the next file in book order after where its stored file sits that exists, else the end of the book's last file). It shows at its stored place again when the file comes back or is matched. Tools > Bookmarks: as in 4.6.0. The stored path and position are unchanged. | The book's sheet leaves it out; Tools > Bookmarks lists it under its file name (V9). | Deliberate change in the book's sheet only, J40 (bookmarks, BookPlayback.kt:116): shown at its anchor instead of hidden, and an SD card taken out loses nothing. |
| MK5 | A disc folder marked "Not a book" beside an automatic disc of the same book | The mark keeps that folder's files out of every book: filtered, not gone, so the book is grouped from its other discs. Its 4.6.0 entry, if any, is a filtered entry: no piece, inert, never removed by a write, and a piece again when the mark is lifted (X2). | That folder is music. | Owner rule O6, J40, J42. |
| MK6 | A bookmark whose file moved or was renamed and is matched (M2, M4, M9) | In the book's sheet: shown, and jumped to, on that file at its stored position. Tools > Bookmarks: as in 4.6.0. The stored path is unchanged. | The book's sheet leaves it out (path only); Tools > Bookmarks lists it under its stored path, with the song the resolver finds (V9). | Owner rule O5, J40. |
| MK7 | "Mark as book" on one disc folder whose sibling discs (same album tag) have no book signals | A disc folder's mark names its book folder too, so every disc of the book folder with that album tag joins the book, and so do the book folder's own loose files with that tag. A sibling disc no piece holds is uncovered (G8), so a finished marked disc reads unfinished, at the first uncovered file (R6). | Only the marked folder is a book; its siblings stay music (Books.kt:172-173). | Deliberate change, B4 (one book), J32, J40. |

## Not in this table

- **J24** (the book folder is worked out only when needed), **J28** (a test lock) and **J30** (the matrix) change no behaviour.
- **J1 to J11** are grouping, playback-parking and folder-mark-volume rules outside the merge, except J4 (P1).
