#!/usr/bin/env python3
"""songs.py all <out.tar> <book.m4b>: 7,500 made-up songs as a phone's storage has them, silent MP3s with their tags.
songs.py again <folder> <paths> <word>: those songs with their album now "Small Shelf <word>", as 0.mp3, 1.mp3...

All in the folders a bench build lists. The six of BackupFixtures.kt and the book Fill460Test.kt adds, by the paths build.sh gives them and their lengths (the book of one file is the m4b given), the rest 40 seconds
each: 8 kbit/s, 8 kHz, so all of them are about 340 MB.
"""
import io
import pathlib
import re
import struct
import sys
import tarfile

SONGS = 7500
# MPEG 2.5 layer III, 8 kbit/s, 8 kHz, mono: 72 bytes and 72 ms a frame; no main data is silence.
FRAME = bytes([0xFF, 0xE3, 0x18, 0xC0]) + bytes(68)
FIXTURES = [
    ("Music/KJB test/Harbour Glass/01 Paper Lantern.mp3", "Paper Lantern", "Kit Calloway", "Harbour Glass", 201),
    ("Music/KJB test/Harbour Glass/02 Tide Bell.mp3", "Tide Bell", "Kit Calloway", "Harbour Glass", 185),
    ("Music/KJB test/Night Ferry/01 Low Water.mp3", "Low Water", "Mira Solen", "Night Ferry", 240),
    ("Audiobooks/KJB test/The Quiet Mill.mp3", "The Quiet Mill", "Ada Quill", "The Quiet Mill", 1200),
    ("Audiobooks/KJB test/Lantern Keeper/01.mp3", "The Keeper Wakes", "Ada Quill", "Lantern Keeper", 1800),
    ("Audiobooks/KJB test/Lantern Keeper/02.mp3", "The Long Stair", "Ada Quill", "Lantern Keeper", 2100),
]


def text_frame(name, text):
    data = b"\x00" + text.encode("latin-1")
    return name + struct.pack(">IH", len(data), 0) + data


def mp3(title, artist, album, track, seconds):
    frames = b"".join([text_frame(b"TIT2", title), text_frame(b"TPE1", artist), text_frame(b"TALB", album), text_frame(b"TRCK", str(track))])
    size = len(frames)
    syncsafe = bytes([size >> 21 & 127, size >> 14 & 127, size >> 7 & 127, size & 127])
    return b"ID3\x03\x00\x00" + syncsafe + frames + FRAME * (seconds * 1000 // 72)


def shelf_song(n, album):
    return mp3(f"Paper Boat {n}", f"Auk Harlow {n % 300}", album, n % 12 + 1, 40)


def again(folder, paths, word):
    pathlib.Path(folder).mkdir()
    for at, path in enumerate(pathlib.Path(paths).read_text().splitlines()):
        n = int(re.search(r"Paper Boat (\d+)\.mp3$", path)[1])
        pathlib.Path(folder, f"{at}.mp3").write_bytes(shelf_song(n, f"Small Shelf {word}"))


def all_songs(out, book):
    with tarfile.open(out, "w") as tar:
        def add(path, data):
            entry = tarfile.TarInfo(path)
            entry.size = len(data)
            entry.mtime = 1_799_000_000
            tar.addfile(entry, io.BytesIO(data))

        with open(book, "rb") as f:
            add("Audiobooks/KJB test/The Salt Archive.m4b", f.read())
        for at, (path, title, artist, album, seconds) in enumerate(FIXTURES):
            add(path, mp3(title, artist, album, at + 1, seconds))
        for n in range(SONGS - len(FIXTURES) - 1):
            add(f"Music/KJB test/Big Shelf {n // 12:03}/{n % 12 + 1:02} Paper Boat {n}.mp3", shelf_song(n, f"Big Shelf {n // 12}"))


{"all": all_songs, "again": again}[sys.argv[1]](*sys.argv[2:])
