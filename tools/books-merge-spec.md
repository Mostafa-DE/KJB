# Books merge spec: 4.6.0 pieces read as one book

What a book shows when 4.6.0 kept its discs (or other files) as separate books, after each kind of change to a file. One row per rule. The matrix oracle (tools/v460_disc_matrix.py) implements this table row by row and cites the row ids. The code follows the table.

## Words

- **Book order:** the merged book's play order:
  - first, loose files in the book folder;
  - then disc folders by their number (CD1, CD2, ...); two disc folders with the same number ("CD1" and "Disc 1") by folder name, runs of digits by value, then path;
  - within each disc, 4.6.0's order exactly (`partOrder`, Books.kt:199-202): by disc tag and track when every file of that disc has a track number, else (one file without a track number is enough) the whole disc by file name with runs of digits by value (`naturalCompare`, :205); then by path.

  A gone file sits where its stored path would sort: its disc folder's number, then its name. Rule B, E15 and MK4 use this.
- **Book folder:** the folder the book's disc folders sit directly in, and where its loose files sit.
- **Disc:** a disc folder of the book, or the book folder for its loose files.
- **An entry's files today:**
  - each stored file still at its path;
  - each gone stored file that is matched (M2, M4, M9);
  - the file rule N takes as its gone kept file renamed (a stand-in).

  A file belongs to one entry at most.
- **Piece:** a 4.6.0 entry in `books.json` with at least one file today in this book, or with none whose stored files sat in this book's folder or its disc folders. One entry can be a piece in two books (E14).
- **Match first, then set aside (J39):** the matching rules (M2, M4, M9, then rule N) run for every entry before any is judged gone. Only an entry with no file today is set aside (D1).
- **Kept file:** the file a piece's place is on: its saved path, or, in an entry with no saved path, that part number in its own stored list (K1).
- **A piece at its start:** its place is its own first stored file at 0 seconds, or the default (part 0, 0 seconds, no path) that withSpeed and markFinished store. Any other place is "a place".
- **Free file:** a file of the book that no entry holds and that is no stand-in.
- **Played:** has a played time.
- **Disc order:** the book order of the disc folders (the book folder's loose files first).
- **Order of pieces (J37):** over all the book's entries, set-aside ones included:
  1. played time, latest first;
  2. then a piece with a place before one at its start;
  3. then disc order of the kept file's disc;
  4. then the place further into book order: the later kept file, then the later second;
  5. then the kept file's path in book order (a gone one where its stored path sorts);
  6. then the entry id, in plain string order, so the order is always total.

  "Played last" means first in this order.
- **The place piece (one place rule):** the first unfinished entry in the order of pieces that was played or has a place, among ALL the book's entries, set-aside ones included. If it has a file today, its place applies (rows E and F). If it has none, E15 applies. It is used only when the book is not finished (G1).
- **Start:** the first file in book order, at 0.
- **The next-file rule (N):** 4.6.0's placeOf for a gone kept file (V2b), within the piece's disc, plus J29. Take the first file of the disc in book order that the place has not passed. "Passed" means the piece's stored files up to and including the kept one. That file is:
  - the piece's own file: at its start;
  - a free file: the kept one renamed, at the same second (a stand-in);
  - another entry's file, or another piece's stand-in: skipped (J29; 4.6.0 :119 would take it).

  Rule N runs in the order of pieces, so the first piece in order takes a free file first. So a new file stands in for the kept one only when it sorts before the piece's next own file. When no such file is left in the disc, apply rule B.
- **Rule B (J33):** from where the kept file sits in book order (by its stored path when gone):
  - the start of the next file in book order, after that disc, that no finished piece covers (G1);
  - if there is none, the END of the last file of that disc still in the book, as 4.6.0 did (BookStore.kt:117);
  - if that disc has no file left, the end of the book's last file: the book's end.

  The book is not marked finished by this. The place never goes to the start of an earlier disc or of a file already passed: a place at a file's end plays nothing of it again.
- **Rule B for a bookmark (MK4):** the start of the next file in book order, after where the bookmark's stored file sits, that exists; else the end of the book's last file.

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
- **V9** `player/PlaybackExtras.kt:60-61`: a book lists the bookmarks stored under its parts' paths. A bookmark on a path no part has is not shown; it stays stored and shows again when that path is back.

## The owner's rules

- **O1:** place and speed come from the piece played most recently.
- **O2:** the book is finished only if every piece was.
- **O4 (split):** the place goes to the file it pointed into, the speed to every book, and finished carries over.
- **O5 (moved):** the state follows the files.
- **O6:** an entry that maps to no book is kept as it is.

## Lead rulings

| Ruling | What it says | Rows |
|---|---|---|
| J2 | The place comes from the first unfinished piece. With none, the first uncovered file. | R4, R6 |
| J4 | Numbered `.m4b` parts group by folder, album and their part-free title. | P1 |
| J12 | When unsure, keep the state. | G2 |
| J13 | Finished is judged over the first 500 files. | M8 |
| J14, J16, J17, J18, J20, J23, J27 | Matching rules. | M2 to M6, E2, E5, E7, E8, E13 |
| J22 | A reset never clears the played time. | H2, S1 |
| J25 | Continue tie-break. | R8 |
| J26 | The piece played last decides the place. | R3, R7, E11 |
| J29 | Rule N passes over another entry's files. | N, E3, E10, P3 |
| J31 | A finished book reads at its start. | G11 |
| J32 | The folder rule for finished; "covered" is defined through 4.6.0's grouping. | G1 to G9, G13, P4, S1 |
| J33 | Rule B: never back to an earlier disc or an already passed file; in the last disc, that disc's end (replaces J21(c) and the book start). | E11, E15 |
| J34 | A kept file in another book is gone here, and no new file is it renamed; the place never moves into another book (replaces J19, J21(a)). | E14 |
| J35 | A part number names a file of the entry's own list. | K1 |
| J36 | When a book is Not started. | R1 |
| J37 | Order of pieces, and the speed when none was played. | Words, R1, R5, R9, G10, H1 |
| J38 | A moved book follows as a set. | M9 |
| J39 | Match first, then set aside; one place rule, whose place piece may be set aside. | Words, E3, E15, D1, P3 |
| J40 | Marks and bookmarks are a read-time view: what is stored is never rewritten, and neither is ever deleted. | MK1 to MK7 |

## How a book is read

1. **Files today.** For every entry: its stored files at their paths, then the matches (M2, M4, M9).
2. **Rule N,** in the order of pieces, for each entry whose kept file is still gone: it may take a free file as a stand-in.
3. **Set aside.** An entry with no file today is set aside (D1). It never counts toward finished.
4. **Finished,** by the folder rule (G1). If finished: the start, with no path (G11), and steps 5 and 6 do not apply.
5. **Not started** (R1).
6. **Place:** the place piece's place (rows E and F), or E15 when it is set aside. With no place piece, the start of the first file in book order that no finished piece covers (R6).
7. **Speed:** from the first piece in order. If no piece was played, from the first piece by steps 3 to 6 of the order whose speed is not 1x (J37). A set-aside place piece counts here as a piece (E15).
8. **Played time:** the latest of the pieces' played times, a set-aside place piece included (E15).

## Matching and grouping

| id | Rule | Today | 4.6.0 | Verdict |
|---|---|---|---|---|
| M1 | Disc folders | A folder directly in the book folder, named CD, Disc, Disk or Part with a number (any case, any separator: "Disc 2", "Part 3", "CD1"), is one of its discs. "CD Collection" or "Disc Golf" is not. | Each folder and album is its own book (V5). | Deliberate change, B4: one book. |
| M2 | Found by id | A piece's file gone from its path is still its file when a free file has its id and has EITHER kept its name in another folder OR taken a new name in the same folder. | No matching by id. A same-folder rename is followed only by V2b, and only when it sorts first. | Deliberate change, J14, J18: the state follows (O5). |
| M3 | Renamed and moved, same id | Not found: the id rule refuses a new name in a new folder. It reads as a deletion (E10, E11). | V2b. | Same as 4.6.0. Accepted limit, J18: O5 would follow the file. |
| M4 | Found by name and size | Only when exactly one file is free, and it sits in the book folder itself: a file moved up out of its disc with a new id. Never a twin in a disc folder. | No matching. | Deliberate change, J20, J27. |
| M5 | Never another entry's file | A file another entry holds never matches. | n/a | Deliberate change, J16. |
| M6 | Joining by id alone | A piece found only by its ids joins a book only when its files came from that book's folder or a disc folder directly in it. A disc folder inside a disc folder is another book. | n/a | Deliberate change, J17, J23. |
| M7 | Entries 4.6.0 wrote | They hold no ids or sizes. At a library read, they get them once all their files are where they were kept. Until then, by path only. | Path only. | Deliberate change, B3. |
| M8 | The first 500 files | Finished and coverage (G1) are judged over the book's first 500 files in book order. A place on a file past the 500th is kept by its saved path. When that file is gone: rule N in its disc, then rule B. | V7: 500 stored. A place past them is V2a while its file is there; once that file is gone, V2c by number. | Deliberate change, J13. |
| M9 | A moved book | The pieces of one book that moved together follow as a set, when every piece's files are found: by id, or by name and size for the one free file; for entries with neither ids nor sizes, by title, author and each file's path relative to the book folder (`CD1/01.mp3`), paired by that relative path. Refused when two folders match the same title, author and relative paths (a second copy), or when one entry's files land in two different new books. Never onto an unmounted volume. A refused entry is kept unmapped (S2). | Lost. | Owner rule O5, J38. |

## No file changed

| id | Pieces | The book shows | 4.6.0, per disc | Verdict |
|---|---|---|---|---|
| R1 | No piece finished, none played, none with a place (a speed-only entry is at its start) | Not started, no place. The speed of the first piece by steps 3 to 6 of the order whose speed is not 1x: a saved speed is never dropped. | Not started. A speed-only entry keeps its speed (V4, withSpeed). | J36, J37: speed is a setting of the book, kept whether or not it was played. |
| R2 | One piece played, unfinished; the rest never played | That piece's place and speed and its played time. Unfinished. | That disc Listening, the rest Not started. | Owner rules O1, O2. |
| R3 | Two or more unfinished; one played last | The place and speed of the one played last, and the latest played time. | Each disc at its own place. | Owner rule O1, J26. |
| R4 | The unfinished piece played earlier; a finished one played last | The unfinished piece's place, the speed of the one played last, and the latest played time. Unfinished. | One Listening, one Finished. | Deliberate change, J2: a finished disc's start is no place to resume. |
| R5 | Every piece finished, played or not, each disc covered (G1) | Finished, at the start, no path. The speed by J37: the first piece in order when one was played, else the first by steps 3 to 6 of the order whose speed is not 1x. | Each Finished (Books.kt:310 is checked before :311). | Owner rule O2, J31, J37. |
| R6 | Every played piece finished; a disc not covered (never played) | Unfinished, at the start of the first uncovered file in book order. The speed and played time of the first piece in order. Loose files sort first, so an unheard loose file (an intro) takes the place before finished discs, on purpose: it is the first file not heard. | Finished discs, plus a Not started one. | Deliberate change, J2: O1 would point at a finished disc. |
| R7 | Three or more pieces | The place comes from the place piece. Older pieces play no part. | Each its own. | Owner rule O1, J26. |
| R8 | Continue shelf, equal played times | The book whose place is not its Start wins. Shelf order (title, then id) breaks the remaining ties. | The first by title, then id (V6). | Deliberate change, J25. |
| R9 | Pieces with equal played times (or none) | The order of pieces decides: a piece with a place before one at its start, then disc order, then the place further into book order, then the kept file's path in book order, then the entry id. | V1: first key. | Deliberate change, J37. |

## A change to the file the place is on (the place piece, the book not finished)

| id | Event | The book shows | 4.6.0, that disc | Verdict |
|---|---|---|---|---|
| E1 | Nothing changed | Its place. | V2a. | Same as 4.6.0. |
| E2 | Renamed in its folder, same id | Found by id (M2): the renamed file, at the same second, wherever it sorts. | V2b: the renamed file at the same second only when it sorts before the piece's next own file; otherwise that next file, at its start. | Same as 4.6.0 when it sorts first. Deliberate change otherwise, J14 (O5). |
| E3 | Renamed in its folder, new id | Not found by id. Rule N: the renamed file at the same second when it sorts before the piece's next own file; otherwise that next own file, at its start. With several new files, the first one in book order. A one-file disc too: rule N runs before any set-aside. | V2b. | Same as 4.6.0, J29, J39. |
| E4 | Replaced in place, new id | Its place: the path is unchanged. | V2a. | Same as 4.6.0. |
| E5 | Moved to another disc folder of the book, same id | Found by id: that file in its new folder, at the same second. | V2b in the old disc. The moved file joins the other disc's book if its album tag matches (V5), else it is music or a book of its own. | Deliberate change, J14 (O5). |
| E6 | Moved to another disc folder, new id | Not found: rule N (E10, E11). | V2b. | Same as 4.6.0. |
| E7 | Moved up into the book folder, same id | Found by id: the moved file, at the same second. | V2b. The loose file is a book only if marked or every file has a signal (V5), else music. | Deliberate change, J14, J17. |
| E8 | Moved up, new id, the only free file | Found by name and size (M4): the moved file, at the same second. | As E7. | Deliberate change, J20. |
| E9 | Moved up, new id, other free files too (e.g. a disc never played) | Not found: rule N (E10, E11). | V2b. | Same as 4.6.0. J20 accepted (Grok r8 N1). |
| E10 | Deleted, a file not passed left in its disc | Rule N. | V2b :118-119. | Same as 4.6.0, J29. |
| E11 | Deleted, nothing left in its disc that the place has not passed | Rule B: the next uncovered file after that disc, at its start; in the last disc, or with every later file covered, the end of that disc's last file. It lands on a later disc's first file even when that disc's own unfinished piece has a place further in: that older place is dropped, on purpose (J26). The played time and speed are kept. | V2b :117: that disc's end; later discs keep their own state. | Deliberate change, J33: one book has no disc end, so it goes to the next file. In the last disc it is the same as 4.6.0. |
| E12 | Deleted, with a file of its name and size in another disc folder | Never that twin (M4). Rule N, then B. | V2b. | Same as 4.6.0, J27. |
| E13 | Deleted, with a file of its name and size in the book folder, the only free file | Taken as the file moved up (M4): that file, at the same second. | V2b. | Deliberate change, J20 (accepted: it may be a copy). |
| E14 | The kept file now belongs to another book: a disc folder inside its disc, a regroup by tag or mark, or any folder outside the book | This book treats it as gone: rule N within this book, with no new file taken as it renamed, then rule B. The place never moves into another book. The other book reads the same entry by its own rows (there the kept file is present: E1). | Per group (Books.kt:171, :186): the old group loses the file (another folder, another album tag, or a song marked as a book, :167) and reads V2b (BookStore.kt:113-120). The file is in another 4.6.0 book, which has no entry unless it had one. | Owner rule O4, J34 (replaces J19, J21(a) and the older-piece fallback). |
| E15 | Deleted, and the place piece has no file left after matching and rule N (it was the last file left of its disc, or the whole disc was deleted); the book not finished | It is set aside (D1), and is still the place piece: rule B from where its kept file sat (by its stored path). Its speed and played time count as a piece's (H1, H2). | That disc's book is gone; its entry stays, unread. | Deliberate change, J33, J39: the same act as E11 reads the same, and the place never goes back to an older disc. |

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
| G1 | The rule | Finished when no piece in the book is unfinished, and every file among the first 500 is covered. A file is covered when: (a) it is a file today of a finished piece (stored, matched or its stand-in); or (b) 4.6.0's booksOf (V5) would put it in the same 4.6.0 book as a finished piece's file today: the same folder AND the same album tag of its own, and neither is an `.m4b` nor a song marked as a book (each a book of its own); or (c) it sits in the book folder and stands in for a finished piece's gone, unmatched file (a move-up nothing matched): as many book-folder files as there are such gone files, taken in book order, are covered; the rest are not. | Each 4.6.0 book its own flag. A folder with no entry is Not started. | Owner rule O2, J32. |
| G2 | Every piece finished; a file renamed or moved and found (M2, M4) | Finished, at the start. | Finished. A moved file joins the other disc's book when its album tag matches (V5). | Owner rule O2, J12. |
| G3 | Every piece finished; a file, or every file of a disc, renamed in its disc with new ids, the same album tag (a one-file disc too) | Finished. Rule N runs before any set-aside: when the piece's kept file is gone, the first free file of its disc is its stand-in (a), and the other renamed files are covered by (b). | Finished: the folder book's id is unchanged, and :310 is checked first. | Same as 4.6.0, J39. |
| G4 | Every piece finished; a file deleted | Finished. | Finished. | Same as 4.6.0. |
| G5 | Every piece finished; a file with the same album tag added inside a finished disc's own folder | Finished: covered by (b). | Finished: the file joins that disc's book. | Same as 4.6.0, J32. |
| G6 | Every piece finished; a file gone and unmatched, and a new file in the book folder (a move-up nothing matched) | Finished: covered by (c). | Finished disc. The loose file is a book only if marked or with signals (V5), else music. | Owner rule O2, J32. |
| G7 | Every piece finished; a file moved into another finished disc's folder with that disc's album tag, unmatched (a twin there; renamed and moved) | Finished: covered by (b). | Finished: the file joins that disc's book (V5). | Same as 4.6.0. |
| G8 | Files in a disc folder no piece holds (a disc never played, or a new one) | Unfinished, at the start of the first uncovered file. | A Not started book (when marked or with signals). | Owner rule O2, J32. |
| G9 | One piece finished, another disc never played; a file of the finished one deleted or rewritten with a new id | Unfinished: the never-played disc is uncovered. The place is the first uncovered file in book order, at its start (R6). The speed and played time of the first piece in order. | Finished disc, plus a Not started one. | Owner rule O2, J32. |
| G10 | Every piece marked finished, none played | Finished, at the start. The speed by J37. | Each Finished (markFinished, V4). | Owner rule O2, J37. |
| G11 | A finished book, any change | At the start, no path, never on a later file. | V4. | Same as 4.6.0, J31. |
| G12 | A finished book played past its start | Unfinished. | V3. | Same as 4.6.0. |
| G13 | Every piece finished; a file the book takes in inside a finished disc's folder, with another 4.6.0 key (another or no album tag, or an `.m4b`) | Unfinished: (b) does not cover it. The place is its start (R6). | A book of its own (Not started) or music. | Owner rule O2, J32. |

## Pieces set aside, m4b part sets, entries 4.6.0 wrote

| id | Rule | The book shows | 4.6.0 | Verdict |
|---|---|---|---|---|
| D1 | An entry with no file today after matching and rule N (a whole disc deleted) | Set aside: kept unmapped in `books.json`. It never counts toward finished. | That disc's book is gone; its entry stays. | Owner rule O6, J39. |
| P1 | Numbered `.m4b` parts in one folder, with the same album tag and the same title once the part number is taken out | One book. Each part's 4.6.0 entry, under the file's path, is a piece, and its disc is the folder. | Each `.m4b` its own book (V5). | Deliberate change, B5, J4. |
| P2 | A `.m4b` part renamed or moved, same id | Found by id (M2): its place, at the same second. | A new book with no entry; the old state is unread (V5, keysOf). | Deliberate change, J14 (O5). |
| P3 | A `.m4b` part renamed, new id | Rule N in its folder, before any set-aside: the other parts' files are passed over (another entry's). A part has one file and so no next own file: the first free file in the folder in book order is taken at the same second. That is the renamed part when it sorts first, else any free part, such as a never-played one before or after it, and the saved second then sits on the wrong part. | A new book with no entry. | Known limit, J29, J39: it is rule N's own behaviour; a free file in the folder may be the renamed part. |
| P4 | A `.m4b` part never played (no entry) beside finished parts | Uncovered: an `.m4b` is a 4.6.0 book of its own, so (b) never covers it. The book is unfinished, at its start (G1, R6). | Not started. | Owner rule O2, J32. |
| K1 | An entry with no saved path | The place is on that part number of its own stored list, as if that path were saved. When that file is gone: rule N, then B. A number past its own list: its last stored file still in the book, at its start. In practice such an entry is at (0, 0) (finished, Mark finished, Start over, or V8). | V2c: that number in today's files, which shifts when an earlier file is gone. | Deliberate change, J35: the stored list is what 4.6.0 pointed at when it wrote (V7). |
| K2 | An entry with no ids or sizes | No match by id, or by name and size, until a library read notes them (M7). A rename reads by rule N (E3). | Same. | Same as 4.6.0. |

## Played time and speed

| id | Rule | The book shows | 4.6.0 | Verdict |
|---|---|---|---|---|
| H1 | Speed | The speed of the first piece in order, finished or not, even a 1x one over an older 1.5x. That is on purpose: O1 as written. A set-aside place piece counts as a piece (E15). With no piece played, J37. | Per disc. | Owner rule O1, J37. |
| H2 | Played time | The latest of the pieces' played times. A reset to the start never clears it. Set-aside entries (D1) do not count, except the place piece (E15). | V3, V4 (startOver keeps it). | Owner rule O1, J22. |
| H3 | Listening or Not started | A book reset to its start stays Listening. Not started only by R1. | V4: Not started only with no played time and not finished. startOver keeps the played time, so a reset book stays Listening. | J22, J36. |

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
| MK4 | A bookmark in a book whose file is gone and unmatched | Shown, and jumped to, at its rule-B anchor: the start of the next file in book order after where its stored file sits that exists, else the end of the book's last file. It shows at its stored place again when the file comes back or is matched. A song's bookmark (no book) is not shown until then. | Not shown; it stays stored and shows again when the path is back (V9). | Deliberate change, J40 (bookmarks, BookPlayback.kt:116): it stays in sight, and an SD card taken out loses nothing. |
| MK5 | A disc folder marked "Not a book" beside an automatic disc of the same book | The mark keeps that folder's files out of every book, so the book is grouped from its other discs. Its 4.6.0 entry, if any, is a piece only through files still in the book. | That folder is music. | Owner rule O6, J40. |
| MK6 | A bookmark whose file moved or was renamed and is matched (M2, M4, M9) | Shown, and jumped to, on that file at its stored position. | Not shown: by path only (V9). | Owner rule O5, J40. |
| MK7 | "Mark as book" on one disc folder whose sibling discs (same album tag) have no book signals | A disc folder's mark names its book folder too, so every disc of the book folder with that album tag joins the book. A sibling disc no piece holds is uncovered (G8), so a finished marked disc reads unfinished, at the first uncovered file (R6). | Only the marked folder is a book; its siblings stay music (Books.kt:172-173). | Deliberate change, B4 (one book), J32, J40. |

## Not in this table

- **J24** (the book folder is worked out only when needed), **J28** (a test lock) and **J30** (the matrix) change no behaviour.
- **J1 to J11** are grouping, playback-parking and folder-mark-volume rules outside the merge, except J4 (P1).
