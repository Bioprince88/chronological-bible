#!/usr/bin/env python3
"""
Makes the year's audio on GitHub's servers, in the layout the app uses:
    bundle_000.zip -> u_0000.m4a, u_0000.json ... u_0009.*, meta.json   (10 chapters in chronological order)
    clips.zip      -> clip_day_1.m4a ... and clip_ev_<event>.m4a        (spoken "Day N." and event titles)
Each u_NNNN.m4a is one chapter (narrator announcement, then the text); the .json lists the start time
(ms) of every verse, for highlighting. Because audio is per chapter, it fits any plan the app builds.

Usage (the workflow runs this):
    python tools/cloud_audio.py --bundles 0-9 --clips --bible voices/bible --extra voices/extra --out out
Each voice folder holds model.onnx, tokens.txt and espeak-ng-data/ (from a sherpa-onnx Piper package).
"""
import argparse
import json
import os
import re
import subprocess
import sys
import wave
import zipfile

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.join(HERE, "..")
ASSETS = os.path.join(ROOT, "app", "src", "main", "assets")
CONTENT = os.path.join(ROOT, "content")
ORD = {"1": "First", "2": "Second", "3": "Third", "4": "Fourth"}
CAPS = re.compile(r"\b([A-Z])([A-Z]+)\b")
BUNDLE = 10  # chapters per bundle; must match Fetcher.BUNDLE in the app


def spoken_book(b):
    m = re.match(r"^([1-4]) (.*)$", b)
    return f"{ORD[m.group(1)]} {m.group(2)}" if m else b


def announcement(book, chapter, nchapters):
    if nchapters == 1:
        return spoken_book(book) + "."
    if book == "Psalms":
        return f"Psalm {chapter}."
    return f"{spoken_book(book)}, chapter {chapter}."


def speakable(s):
    """Same cleanup as the app: 'LORD' -> 'Lord', drop pilcrows and brackets."""
    s = s.replace("¶", " ").replace("[", "").replace("]", "")
    s = CAPS.sub(lambda m: m.group(1) + m.group(2).lower(), s)
    return re.sub(r"\s+", " ", s).strip()


def parse_days(spec, total):
    days = set()
    for part in spec.replace(" ", "").split(","):
        if not part:
            continue
        if "-" in part:
            a, b = part.split("-", 1)
            days.update(range(int(a), int(b) + 1))
        else:
            days.add(int(part))
    return sorted(d for d in days if 1 <= d <= total)


def load_books():
    data = json.load(open(os.path.join(ASSETS, "bible.json"), encoding="utf-8"))
    books = data["books"]
    manifest = os.path.join(CONTENT, "manifest.json")
    if os.path.exists(manifest):
        for name in json.load(open(manifest, encoding="utf-8")).get("books", {}):
            f = os.path.join(CONTENT, "books", name.replace(" ", "_") + ".json")
            if name in books and os.path.exists(f):
                books[name]["ch"] = json.load(open(f, encoding="utf-8"))
                books[name].pop("p", None)
    return books


class Voices:
    def __init__(self, bible_dir, extra_dir, threads):
        import sherpa_onnx
        self.so = sherpa_onnx
        self.tts = {"bible": self._make(bible_dir, threads), "extra": self._make(extra_dir, threads)}
        self.rate = self.tts["bible"].sample_rate

    def _make(self, d, threads):
        so = self.so
        cfg = so.OfflineTtsConfig(
            model=so.OfflineTtsModelConfig(
                vits=so.OfflineTtsVitsModelConfig(
                    model=os.path.join(d, "model.onnx"),
                    tokens=os.path.join(d, "tokens.txt"),
                    data_dir=os.path.join(d, "espeak-ng-data"),
                ),
                num_threads=threads,
                provider="cpu",
            ),
        )
        return so.OfflineTts(cfg)

    def say(self, text, which):
        tts = self.tts[which]
        try:
            g = self.so.GenerationConfig()
            g.sid = 0
            g.speed = 1.0
            audio = tts.generate(text, g)
        except (AttributeError, TypeError):
            audio = tts.generate(text, sid=0, speed=1.0)
        a = np.asarray(audio.samples, dtype=np.float32)
        if audio.sample_rate != self.rate and len(a):
            n = int(len(a) * self.rate / audio.sample_rate)
            a = np.interp(np.linspace(0, len(a) - 1, n), np.arange(len(a)), a).astype(np.float32)
        return a


def slug(s):
    """Must match Data.slug in the app."""
    return re.sub(r"^_+|_+$", "", re.sub(r"[^a-z0-9]+", "_", s.lower()))


def encode(voices, parts, path_m4a, tmp_wav):
    rate = voices.rate
    pcm = np.clip(np.concatenate(parts) if parts else np.zeros(1, np.float32), -1, 1)
    with wave.open(tmp_wav, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(rate)
        w.writeframes((pcm * 32767).astype("<i2").tobytes())
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", tmp_wav, "-c:a", "aac", "-b:a", "48k",
                    "-ac", "1", "-movflags", "+faststart", path_m4a], check=True)
    return len(pcm) / rate


def make_unit(voices, unit, books, path_m4a, path_json, tmp_wav):
    """One chapter: the narrator announces it, then the book's own voice reads it."""
    book_name, chapter = unit["b"], unit["c"]
    book = books.get(book_name)
    extra = book is not None and book.get("c") == "extra"
    rate = voices.rate
    parts = []
    length = 0

    def add(samples):
        nonlocal length
        parts.append(samples)
        length += len(samples)

    def silence(ms):
        add(np.zeros(int(rate * ms / 1000), dtype=np.float32))

    def say(text, which):
        t = speakable(text)
        if t:
            add(voices.say(t, which))

    nch = len(book["ch"]) if book else 1
    say(announcement(book_name, chapter, nch), "bible")
    silence(600)
    verses = book["ch"][chapter - 1] if book and chapter - 1 < len(book["ch"]) else []
    times = []
    if not verses or (book and book.get("p")):
        say(f"The text of {spoken_book(book_name)} is not loaded yet.", "bible")
    else:
        for v in verses:
            times.append(int(length * 1000 / rate))
            say(v, "extra" if extra else "bible")
            silence(350)
    silence(500)
    secs = encode(voices, parts, path_m4a, tmp_wav)
    with open(path_json, "w") as f:
        json.dump(times, f)
    return secs


def make_clip(voices, text, path_m4a, tmp_wav):
    parts = [voices.say(speakable(text), "bible"), np.zeros(int(voices.rate * 0.4), dtype=np.float32)]
    encode(voices, parts, path_m4a, tmp_wav)


def content_versions():
    m = os.path.join(CONTENT, "manifest.json")
    return json.load(open(m, encoding="utf-8")).get("books", {}) if os.path.exists(m) else {}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--bundles", help='bundle numbers, e.g. "0-9" or "3,7" (10 chapters each)')
    ap.add_argument("--clips", action="store_true", help="make clips.zip (Day N and event titles)")
    ap.add_argument("--max-days", type=int, default=700)
    ap.add_argument("--bible", required=True)
    ap.add_argument("--extra", required=True)
    ap.add_argument("--out", default="out")
    ap.add_argument("--threads", type=int, default=os.cpu_count() or 2)
    a = ap.parse_args()

    units = json.load(open(os.path.join(ASSETS, "units.json"), encoding="utf-8"))
    books = load_books()
    versions = content_versions()
    os.makedirs(a.out, exist_ok=True)
    work = os.path.join(a.out, "work")
    os.makedirs(work, exist_ok=True)
    voices = Voices(a.bible, a.extra, a.threads)
    tmp = os.path.join(work, "x.wav")

    if a.clips:
        files = []
        for d in range(1, a.max_days + 1):
            f = os.path.join(work, f"clip_day_{d}.m4a")
            make_clip(voices, f"Day {d}.", f, tmp)
            files.append(f)
        for ev in dict.fromkeys(u["v"] for u in units):
            f = os.path.join(work, f"clip_ev_{slug(ev)}.m4a")
            make_clip(voices, ev + ".", f, tmp)
            files.append(f)
        z = os.path.join(a.out, "clips.zip")
        with zipfile.ZipFile(z, "w", zipfile.ZIP_STORED) as zf:
            for f in files:
                zf.write(f, os.path.basename(f))
                os.remove(f)
        print(f"clips: {len(files)} files, {os.path.getsize(z) / 1e6:.1f} MB", flush=True)

    if a.bundles:
        total = (len(units) + BUNDLE - 1) // BUNDLE
        for b in parse_range(a.bundles, total):
            idxs = range(b * BUNDLE, min(len(units), (b + 1) * BUNDLE))
            files, secs, meta = [], 0.0, {}
            for i in idxs:
                u = units[i]
                name = f"u_{i:04d}"
                m4a, js = os.path.join(work, name + ".m4a"), os.path.join(work, name + ".json")
                secs += make_unit(voices, u, books, m4a, js, tmp)
                files += [m4a, js]
                meta[u["b"]] = int(versions.get(u["b"], 0))
            mf = os.path.join(work, "meta.json")
            with open(mf, "w") as f:
                json.dump(meta, f)
            files.append(mf)
            z = os.path.join(a.out, f"bundle_{b:03d}.zip")
            with zipfile.ZipFile(z, "w", zipfile.ZIP_STORED) as zf:
                for f in files:
                    zf.write(f, os.path.basename(f))
                    os.remove(f)
            print(f"bundle {b}: chapters {idxs[0]}-{idxs[-1]}, {secs / 60:.1f} min, "
                  f"{os.path.getsize(z) / 1e6:.1f} MB", flush=True)


def parse_range(spec, total):
    """Bundle numbers from 0 to total-1, e.g. "0-9,15" or "all"."""
    if spec.strip().lower() == "all":
        return list(range(total))
    out = set()
    for part in spec.replace(" ", "").split(","):
        if "-" in part:
            x, y = part.split("-", 1)
            out.update(range(int(x), int(y) + 1))
        elif part:
            out.add(int(part))
    return sorted(n for n in out if 0 <= n < total)


if __name__ == "__main__":
    sys.exit(main())
