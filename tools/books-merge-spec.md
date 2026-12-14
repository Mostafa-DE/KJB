# Books merge spec: 4.6.0 disc pieces read as one book

What a book shows when 4.6.0 kept its discs (or other folders) as separate books, after each kind of change to a file. One row per rule. The matrix oracle (tools/v460_disc_matrix.py) implements this table row by row, citing the row ids, and the code follows the table.

## Words

- **Piece:** a 4.6.0 entry in `books.json` for a book whose files are now all in today's one book: a disc folder, a part file, or a folder split since.
- **Kept file:** the file a piece's place is on: its saved path, or, in an entry 4.6.0 wrote with no path, its part number.
- **Played last:** the piece with the latest played time.
- **Free file:** a file of the book that no entry holds.
- **Book folder:** the folder the book's disc folders sit in, and where its loose files sit.
- **Start:** the first file of the book, at 0.

## 4.6.0, per book (`git show v4.6.0`)

- **V1** `BookStore.kt:85-100`: an entry is found by the book's id, then by its id before PF10, then by its files' paths.
- **V2a** `BookStore.kt:112`: the place is on the kept file, at its second, wherever that file now sorts.
- **V2b** `BookStore.kt:113-120`: the kept file is gone from the book. 4.6.0 takes the first file not yet passed:
  - the entry's own file, at its start (:118);
  - a file new to the entry, as the kept one renamed, at the same second (:119);
  - when none is left, the book's end (:117).
- **V2c** `BookStore.kt:122-123`: with no saved path, it uses the part number in today's files, or the last file's start when that number is out of range.
- **V3** `BookStore.kt:131-137`: playing sets the place, its path and the played time. A finished book becomes unfinished once the place is past the start.
- **V4** `BookStore.kt:140-147`: finished() and markFinished() keep a finished book at its start, with no path. bookStatus (`Books.kt:308-317`) shows Finished, Not started (no played time) or Listening.
- **V5** `Books.kt:161-182`: each folder and album is one book, and a lone file left of it is still that book. A file moved to another folder belongs to that folder's book, which has no entry.
- **V6** `Books.kt:320-321`: Continue shows the unfinished book played last.

## The owner's rules

- **O1:** place and speed come from the piece played most recently.
- **O2:** the book is finished only if every piece was.
- **O3:** a book with no piece played is not started.
- **O4 (split):** the place goes to the file it pointed into, the speed to every book, and finished carries over.
- **O5 (moved):** the state follows the files.
- **O6:** an entry that maps to no book is kept as it is.

## Matching and grouping

| id | Rule | Today | 4.6.0 | Verdict |
|---|---|---|---|---|
| M1 | Disc folders | A folder named CD, Disc, Disk or Part with a number (any case, any separator, e.g. "Disc 2", "Part 3", "CD1") sits under the book folder as one of its discs. "CD Collection" or "Disc Golf" is no disc. | Each folder is its own book (V5). | Deliberate change, B4: one book. |
| M2 | Found by id | A piece's file gone from its path is still its file when a free file has its id and either kept its name in another folder, or took a new name in the same folder. | No following (V5). | Deliberate change, J14, J18: the state follows (O5). |
| M3 | Renamed and moved, same id | The file is not found: the id rule refuses a new name in a new folder. It reads as deleted (E9, E10). | Same as deleted (V2b). | Same as 4.6.0. Accepted limit, J18. |
| M4 | Found by name and size | Only when exactly one file is free and it sits in the book folder itself: a file moved up out of its disc with a new id. Never a twin in another disc folder. | No following. | Deliberate change, J20, J27. |
| M5 | Never another entry's file | A file another entry holds is never a match. | n/a | Deliberate change, J16. |
| M6 | Joining by id alone | A piece found only by its ids joins a book only if its files came from the book folder or a disc folder directly in it. A disc folder inside a disc folder is another book. | n/a | Deliberate change, J17, J23. |
| M7 | Entries 4.6.0 wrote | They hold no ids or sizes. At a library read, they get them once all their files are where they were kept. Until then they match by path only. | Path only. | Deliberate change, B3. |
| M8 | The first 500 files | Finished and fresh are worked out over the first 500 files. | n/a | Deliberate change, J13. |
| M9 | Moved books | A whole entry whose files moved follows into the one book of exactly those files, by ids, or by name and size, or, with neither, by title, author and file names. It never follows onto an unmounted volume, and never when two entries would take the same book. | Lost. | Owner rule O5, with J5, J6 and J8. |

## No file changed

| id | Pieces | The book shows | 4.6.0, per disc | Verdict |
|---|---|---|---|---|
| R1 | No piece played | Not started: no place, no speed. | Every disc Not started. | Owner rule O3. |
| R2 | One piece played, unfinished; the rest never played | That piece's place and speed. Unfinished. Its played time. | That disc Listening, the rest Not started. | Owner rules O1, O2. |
| R3 | Two or more unfinished; one played last | The place and speed of the one played last. The latest played time. | Each disc at its own place. | Owner rule O1. |
| R4 | The unfinished piece played earlier; a finished one played last | The place of the unfinished piece, the speed of the one played last, the latest played time. Unfinished. | One Listening, one Finished. | Deliberate change, J2: a finished disc's start is no place to resume. |
| R5 | Every piece finished and holding every file | Finished, at the start, no path. The speed of the one played last. | Each Finished at its start (V4). | Owner rule O2, with J31. |
| R6 | The played pieces all finished; another never played | Unfinished, at the start of the first file no finished piece holds. The speed and played time of the one played last. | Finished discs, plus one Not started. | Deliberate change, J2: O1 would point at a finished disc. |
| R7 | Three or more pieces | The place comes from the unfinished piece played last. Older pieces play no part, whatever the order. | Each its own. | Owner rule O1, J26. |
| R8 | Continue shelf, equal played times | The book with a place (not the start) wins. Shelf order breaks the remaining ties. | Played time only (V6). | Deliberate change, J25. |

## A change to the file the place is on (that piece unfinished, played last)

| id | Event | The book shows | 4.6.0, that disc | Verdict |
|---|---|---|---|---|
| E1 | Nothing changed | Its place. | V2a. | Same as 4.6.0. |
| E2 | Renamed in its folder, same id | The renamed file, at the same second. | V2b: new to the entry, at the same second. | Same as 4.6.0. |
| E3 | Renamed in its folder, new id | The renamed file, at the same second, wherever it now sorts. Files another entry holds are passed over. | V2b, :119. | Same as 4.6.0, J29. |
| E4 | Replaced in place, new id | Its place: the path is unchanged. | V2a. | Same as 4.6.0. |
| E5 | Moved to another disc folder, same id | The file in its new folder, at the same second. | V2b in the old folder: the next own file at its start, or the disc's end. The moved file is a Not started book. | Deliberate change, J14 (O5). |
| E6 | Moved to another disc folder, new id | Not found. Read as deleted (E9, E10). | V2b. | Same as 4.6.0. |
| E7 | Moved up into the book folder, same id | The moved file, at the same second. | V2b, as E5. | Deliberate change, J17, J14. |
| E8 | Moved up, new id, the only free file | The moved file, at the same second (M4). | V2b, as E5. | Deliberate change, J20. |
| E9 | Moved up, new id, other free files too (e.g. a disc never played) | Not found. Read as deleted (E10, E11). | V2b. | Same as 4.6.0. J20 accepted, Grok r8 N1. |
| E10 | Deleted, with a file after it in its folder | That piece's next file at its start, or a file new to it, at the same second. | V2b, :118-119. | Same as 4.6.0. |
| E11 | Deleted, and it was the last file of its disc | The book's start, still played (played time kept), the speed kept. Never an older unfinished disc's place. | V2b, :117: that disc's end. Other discs unchanged. | Deliberate change, J21(c), J22, J33: start fresh, not at a disc's end. |
| E12 | Deleted, with a file of its name and size in another disc folder | Never that twin. Read as E10 or E11. | V2b. | Same as 4.6.0, J27. |
| E13 | Deleted, with a file of its name and size in the book folder, the only free file | Taken as the file moved up: that file, at the same second. | V2b. | Deliberate change, J20 (accepted: a copy is possible). |
| E14 | Moved into a disc folder inside its own disc folder | That file is in another book now. Read as E10 or E11. | V2b. | Same as 4.6.0, J23. |
| E15 | The kept file now in another book of the same folder (a regroup by tag or by mark), and a new file sorts first there | The new file never takes the kept file's second. The piece's next own file, at its start. The other book has the place (O4). | V2b, :119: a hidden kept file makes a new file the renamed one, at the same second. | Deliberate change, J34: a file still in the library is not gone, so no new file is it renamed. |
| E16 | The kept file in another book's folder, outside this book | This book takes no place from that piece. It takes the next unfinished piece played before it, else the start, still played. | That piece's book still holds the file. | Owner rule O4, J19, J21(a). |

## A change to another file

| id | Event | The book shows | 4.6.0 | Verdict |
|---|---|---|---|---|
| F1 | A file the piece passed: deleted, renamed or moved | Its place: the kept file is still there. | V2a. | Same as 4.6.0. |
| F2 | A later file of the piece: deleted, renamed or moved | Its place. | V2a. | Same as 4.6.0. |
| F3 | A file of an older unfinished piece | The place of the piece played last. | Each disc its own. | Owner rule O1. |
| F4 | A file of a piece never played | The place of the piece played last. | Not started disc. | Owner rule O1. |
| F5 | A new file added to the book | The place kept. Unfinished, if it was finished (see G5). | V2a. | See G5. |

## Finished

| id | Pieces and event | The book shows | 4.6.0, per disc | Verdict |
|---|---|---|---|---|
| G1 | Every piece finished; a file renamed or moved and found (M2, M4) | Finished, at the start. | Finished. The moved file is a new Not started book when it left its folder. | Deliberate change, J12 ("when unsure, keep the state"). |
| G2 | Every piece finished; a file renamed in its folder with a new id | Finished, at the start: one file gone, one new. | Finished (the flag stays). | Same as 4.6.0, J15. |
| G3 | Every piece finished; a file deleted | Finished, at the start. | Finished. | Same as 4.6.0. |
| G4 | Every piece finished; a file gone and not found, and a new file in the book folder (a move-up nothing matched) | Finished, at the start: the new file may be the gone one moved up. | Finished disc, plus a Not started book in the book folder. | Deliberate change, J15, J32. |
| G5a | Every piece finished; a file gone and not found, and a new file in another disc folder (a twin there; renamed and moved) | Unfinished, at the start of the first file no finished piece holds. The speed and played time of the one played last. | Finished disc, plus a Not started book in the new folder. | Owner rule O2, J32. |
| G5 | Every piece finished; a file added with none gone | Unfinished, at the start of the first file no finished piece holds. | Finished (in its folder) or a Not started book. | Deliberate change, J15: a file never heard unfinishes. |
| G6 | One piece finished, another never played (any number of files); a file of the finished one deleted, or rewritten with a new id | Unfinished, at the start of the first file no finished piece holds. The speed and played time of the finished one. | Finished disc plus a Not started disc. | Owner rule O2, J32: a never-played disc's files sit in another disc folder. |
| G7 | J32, the rule | The book stays finished, with a file gone and not found, only while every file no finished piece holds sits in a gone file's folder or in the book folder, each standing in for a different gone file. Any other such file leaves it unfinished. | Each disc its own flag; a new folder is a Not started book. | Deliberate change, J32 (replaces J15's "some file found nowhere" and r8's count). |
| G8 | A finished book, any change | At the start, no path, never on a later file. | V4. | Same as 4.6.0, J31. |
| G9 | A finished book played past its start | Unfinished. | V3. | Same as 4.6.0. |

## Played time, speed, entries 4.6.0 wrote

| id | Rule | The book shows | 4.6.0 | Verdict |
|---|---|---|---|---|
| H1 | Speed | Always the speed of the piece played last, finished or not. | Per disc. | Owner rule O1. |
| H2 | Played time | The latest of the pieces. A reset to the start never clears it. | V3. | Owner rule O1, J22. |
| H3 | Not started | Only when no piece was ever played. A book reset to its start stays Listening. | V4: no played time. | Owner rule O3, J22. |
| K1 | An entry with no saved path | The place is on its part number in its own file list, so on that file, as if the path were saved; when that file is gone, as E10 or E11. | V2c: that number in today's files, which shifts when an earlier file is gone. | Deliberate change, J35: the stored list is what 4.6.0 pointed at when it wrote. |
| K2 | An entry with no ids or sizes | No match by id or by name and size until a library read notes them (M7). A rename reads by 4.6.0's rule (E2, E3). | Same. | Same as 4.6.0. |
| S1 | A 4.6.0 book now split in two (tags, marks) | The book holding the kept file has the place. The other starts at its start, still played. Both keep the speed. Each finished as the entry was. | One book. | Owner rule O4, J22. |
| S2 | An entry no book reads | Kept as it is. | Kept. | Owner rule O6. |

## Not in this table

- **J24** (the book folder is worked out only when needed), **J28** (a test lock) and **J30** (the matrix) change no behaviour.
- **J1 to J11** are grouping, playback-parking and folder-mark rules outside the merge.
