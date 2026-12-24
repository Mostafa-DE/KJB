#!/usr/bin/env python3
"""Makes the iPhone player's test fixtures: one 441 Hz sine cut into pieces of 0.3 s, a song each.

    FFMPEG=/path/to/ffmpeg python3 tools/make_player_fixtures.py

The pieces are cut from one tone counted in seconds, so two of them played gapless are that tone again whatever their
rates, and a silent, lost or doubled frame at the boundary is a break in it. first-* is 0 to 0.3 s, second-* 0.3 to
0.6 s, 48 and 44 the rate (48 and 44.1 kHz); a centre one is 5.1 with the tone in the centre alone. ffmpeg encodes them, bit-exact and with no encoder tag, so a rerun with the
same ffmpeg gives the same bytes; SHA256SUMS holds their hashes, which AvNodeGraphIosTest checks as it opens them.

Made with ffmpeg n9.0.2. Output: shared/src/iosTest/resources/player/.
"""
import hashlib
import math
import os
import struct
import subprocess

FFMPEG = os.environ.get("FFMPEG", "ffmpeg")
OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "shared", "src", "iosTest", "resources", "player")
TONE_HZ = 441
LEVEL = 0.5
SECONDS = 0.3

WAV = ["-c:a", "pcm_s16le"]
FLAC = ["-c:a", "flac"]
AAC = ["-c:a", "aac", "-b:a", "128k", "-f", "ipod"]
LAME = ["-c:a", "libmp3lame", "-b:a", "128k"]
# (name, the piece, rate, channels, codec)
FILES = [
    ("first-48-mono.wav", 0, 48000, 1, WAV),
    ("second-48-mono.wav", 1, 48000, 1, WAV),
    ("first-44-stereo.wav", 0, 44100, 2, WAV),
    ("second-44-stereo.wav", 1, 44100, 2, WAV),
    ("first-44-stereo.flac", 0, 44100, 2, FLAC),
    ("second-44-stereo.flac", 1, 44100, 2, FLAC),
    ("first-44-mono.m4a", 0, 44100, 1, AAC),
    ("second-44-mono.m4a", 1, 44100, 1, AAC),
    ("first-44-mono.mp3", 0, 44100, 1, LAME),
    ("second-44-mono.mp3", 1, 44100, 1, LAME),
    ("second-48-centre.flac", 1, 48000, 6, FLAC),
    ("second-44-centre.m4a", 1, 44100, 6, AAC),
]


def pcm(piece, rate, channels):
    count = round(SECONDS * rate)
    samples = [round(LEVEL * 32767 * math.sin(2 * math.pi * TONE_HZ * n / rate)) for n in range(piece * count, (piece + 1) * count)]
    # ffmpeg reads six channels as 5.1: front left, front right, centre, bass, back left, back right.
    heard = [0, 0, 1, 0, 0, 0] if channels == 6 else [1] * channels
    return b"".join(struct.pack("<h", sample * on) for sample in samples for on in heard)


def main():
    os.makedirs(OUT, exist_ok=True)
    sums = []
    for name, piece, rate, channels, codec in FILES:
        path = os.path.join(OUT, name)
        subprocess.run([FFMPEG, "-hide_banner", "-loglevel", "error", "-y", "-f", "s16le", "-ar", str(rate), "-ac", str(channels),
                        "-i", "-", "-map_metadata", "-1", *codec, "-fflags", "+bitexact", "-flags:a", "+bitexact",
                        "-metadata:s:a:0", "encoder=", path], input=pcm(piece, rate, channels), check=True)
        with open(path, "rb") as f:
            sums.append(f"{hashlib.sha256(f.read()).hexdigest()}  {name}\n")
    with open(os.path.join(OUT, "SHA256SUMS"), "w") as f:
        f.writelines(sums)


main()
