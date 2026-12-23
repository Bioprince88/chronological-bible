#!/usr/bin/env python3
"""
Make MP3 audio for every chapter in the Chronological Bible app, with two voices:
one for the 66-book Bible and another for the extra-biblical books.

Runs on your own computer (Windows, Mac or Linux), fully offline once voices are downloaded.

Setup (once):
    pip install piper-tts
    # download two voices (each is a .onnx file plus a .onnx.json file), for example:
    python -m piper.download_voices en_US-ryan-high en_GB-alan-medium
    # and install ffmpeg (https://ffmpeg.org) so it's on your PATH

Run:
    python make_audio.py --bible-voice en_US-ryan-high.onnx --extra-voice en_GB-alan-medium.onnx --out audio_out

Options:
    --books "Genesis" "1 Enoch"     only these books
    --import "1 Enoch=enoch.txt"    use your own text file for a book that ships without text
    --bitrate 48k                   MP3 bitrate (48k mono is about 22 MB per hour)

Then copy the audio_out folder to your phone and pick it in the app:
Settings > Pre-made audio folder. Files are named like Genesis_001.mp3 and 1_Enoch_001.mp3.
Every file starts by saying the book and chapter, the same as the app's built-in voices do.
"""
import argparse
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
BIBLE = os.path.join(HERE, "..", "app", "src", "main", "assets", "bible.json")
ORD = {"1": "First", "2": "Second", "3": "Third", "4": "Fourth"}


def spoken_book(b):
    m = re.match(r"^([1-4]) (.*)$", b)
    return f"{ORD[m.group(1)]} {m.group(2)}" if m else b


def announcement(book, chapter, nchapters):
    if nchapters == 1:
        return spoken_book(book) + "."
    if book == "Psalms":
        return f"Psalm {chapter}."
    return f"{spoken_book(book)}, chapter {chapter}."


def audio_name(book, chapter):
    return f"{book.replace(' ', '_')}_{chapter:03d}.mp3"


def roman(s):
    if s.isdigit():
        return int(s)
    vals = {"i": 1, "v": 5, "x": 10, "l": 50, "c": 100, "d": 500, "m": 1000}
    total = prev = 0
    for ch in reversed(s.lower()):
        v = vals.get(ch, 0)
        if v < prev:
            total -= v
        else:
            total += v
            prev = v
    return total


def parse_text(text):
    """Same rules as the app's importer."""
    lines = text.replace("\r", "").split("\n")
    cv = re.compile(r"^\s*(\d+)\s*[:.]\s*(\d+)\s+(.+)$")
    if sum(1 for l in lines if cv.match(l)) > 5:
        out = []
        for l in lines:
            m = cv.match(l)
            if m:
                c = int(m.group(1))
                while len(out) < c:
                    out.append([])
                out[c - 1].append(m.group(3).strip())
            elif out and out[-1] and l.strip():
                out[-1][-1] += " " + l.strip()
        return [c for c in out]
    head = re.compile(r"^\s*(?:chapter|ch\.?)\s+([0-9]+|[ivxlcdm]+)\b.*$", re.I)
    verse = re.compile(r"^\s*(\d{1,3})[.)]?\s+(.+)$")
    out, cur, para, numbered = [], None, [], False

    def flush():
        if cur is not None and para:
            cur.append(" ".join(para).strip())
        para.clear()

    for raw in lines:
        l = raw.strip()
        h = head.match(l)
        if h:
            flush()
            c = max(1, roman(h.group(1)))
            while len(out) < c:
                out.append([])
            cur = out[c - 1]
            numbered = False
            continue
        if cur is None:
            continue
        if not l:
            if not numbered:
                flush()
            continue
        v = verse.match(l)
        if v:
            flush()
            numbered = True
            para.append(v.group(2).strip())
        else:
            para.append(l)
    flush()
    while out and not out[-1]:
        out.pop()
    return out


def synth(model, text, wav):
    # The piper command reads text on stdin and writes a WAV file.
    exe = shutil.which("piper") or [sys.executable, "-m", "piper"]
    cmd = ([exe] if isinstance(exe, str) else exe) + ["-m", model, "-f", wav]
    subprocess.run(cmd, input=text.encode("utf-8"), check=True,
                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


def to_mp3(wav, mp3, bitrate):
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", wav, "-ac", "1",
                    "-b:a", bitrate, mp3], check=True)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--bible-voice", required=True, help="piper .onnx voice for the 66 books")
    ap.add_argument("--extra-voice", required=True, help="piper .onnx voice for extra-biblical books")
    ap.add_argument("--out", default="audio_out")
    ap.add_argument("--books", nargs="*", help="only these books")
    ap.add_argument("--import", dest="imports", nargs="*", default=[], help='"Book=file.txt"')
    ap.add_argument("--bitrate", default="48k")
    a = ap.parse_args()

    if not shutil.which("ffmpeg"):
        sys.exit("ffmpeg was not found. Install it and make sure it's on your PATH.")
    data = json.load(open(BIBLE, encoding="utf-8"))
    books = data["books"]
    for spec in a.imports:
        name, _, path = spec.partition("=")
        if name not in books:
            sys.exit(f"Unknown book for import: {name}")
        chs = parse_text(open(path, encoding="utf-8").read())
        if not chs:
            sys.exit(f"No chapters found in {path}")
        books[name]["ch"] = chs
        books[name].pop("p", None)
        print(f"Imported {name}: {len(chs)} chapters")

    os.makedirs(a.out, exist_ok=True)
    order = [b for b in data["order"] if not a.books or b in a.books]
    todo = []
    for b in order:
        info = books[b]
        if info.get("p"):
            print(f"Skipping {b}: no text (use --import)")
            continue
        for i, verses in enumerate(info["ch"], 1):
            if verses:
                todo.append((b, i, len(info["ch"]), verses, info["c"] == "extra"))
    print(f"{len(todo)} chapters to make")
    with tempfile.TemporaryDirectory() as tmp:
        for n, (b, c, nch, verses, extra) in enumerate(todo, 1):
            mp3 = os.path.join(a.out, audio_name(b, c))
            if os.path.exists(mp3):
                continue
            text = announcement(b, c, nch) + "\n\n" + "\n".join(verses)
            wav = os.path.join(tmp, "x.wav")
            synth(a.extra_voice if extra else a.bible_voice, text, wav)
            to_mp3(wav, mp3, a.bitrate)
            print(f"[{n}/{len(todo)}] {os.path.basename(mp3)}")
    print("Done. Copy the folder to your phone and choose it in Settings > Pre-made audio folder.")


if __name__ == "__main__":
    main()
