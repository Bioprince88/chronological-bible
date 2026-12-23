# Chronological Bible (Android)

An offline Android app that reads the Bible aloud in historical, event-by-event order: 209 days of about 30 minutes, 4 days a week, from Jan 1 to Dec 31, 2027. The Ethiopian Old Testament books are included.

## What's in the app

- **Home:** progress, today's reading with Listen and Mark done, and the whole plan as a checklist. Settings is at the top right.
- **Listening:** hands-free by default, so the whole day plays straight through, starting with "Day 12. David and Goliath." Every screen has a Home button at the top. There's a speed button, a sleep timer, a chapter list, and verse-by-verse highlighting.
- **Settings:** start date, reading days, daily minutes goal (the plan rebuilds itself to fit), extra books on or off, hands-free, continue into the next day, playback speed, daily reminder, voice swap, phone backup voice, light, dark or follow-the-phone theme, updates, import, and reset to defaults. Defaults: Mon, Tue, Thu, Fri, 30 minutes, starting Jan 1, 2027, extras on, hands-free on.

## How the audio works

- **Neural voices on the phone:** two Piper voices are bundled and run offline by sherpa-onnx. By default the Bible uses *en_US-ryan-high* and books outside the 66 use *en_US-kusal-medium*. You can swap them in Settings.
- **Rolling 5-day buffer:** the app prepares audio for the current day and the 4 after it. Finishing a day starts preparing the next one.
- **Cleanup:** a finished day's audio is kept for 2 days after you mark it done, then deleted to free space. The buffer uses about 70–100 MB.
- **Spoken navigation:** the narrator (Bible voice) opens each day with "Day N" and its events, and announces every book and chapter switch, e.g. "First Samuel, chapter 17" or "Psalm 151". The book's own voice then reads the text.
- **Verse highlighting:** the reading screen highlights each verse as it's read. Playback speed (0.8–1.5×) changes instantly without re-making audio.
- **If a chapter isn't ready yet**, playback waits while it's prepared. Settings can switch this to the phone's built-in voice instead.
- **Preparation speed:** on a modern phone, a 30-minute day takes a few minutes to prepare. It runs in the background with a quiet notification, starting when you open the app or finish a day.

Everything else is offline too. All text and the plan ship inside the app and load into memory at startup.

## Get the APK (GitHub builds it)

1. Create a GitHub repository and upload everything in this folder, including the hidden `.github` folder.
2. GitHub Actions downloads the voice engine and the two voices, then builds the app (about 10 minutes). See the **Actions** tab.
3. On your phone, open **Releases → Latest build** and download `ChronologicalBible.apk` (about 200 MB, since it includes the voices).
4. Open it to install. Android will ask once to allow installs from your browser or file manager.

To change voices, edit `BIBLE_VOICES` and `EXTRA_VOICES` at the top of `.github/workflows/build.yml`. Any Piper voice name works, such as `en_US-lessac-high` or `en_GB-cori-high`.

The app includes both 64-bit and 32-bit ARM versions of the voice engine, so it also installs on budget phones that run 32-bit Android (like the Galaxy A13).

## Updates

- **App updates:** every build is signed with the same key (`app/chronobible.keystore`), so a new APK installs over the old one and keeps your progress. When you open the app with internet, it checks the latest GitHub release and offers the download. You can also use Settings → Check for updates.
- **Book texts:** books in `content/` are downloaded by the app without a new build. See `content/README.md`.

## Texts

| Books | Source |
| --- | --- |
| 66-book Bible | World English Bible, British Edition (WEBBE): modern English, public domain, uses "the LORD" |
| Tobit, Judith, Wisdom, Sirach, Baruch, Letter of Jeremiah, 1–2 Esdras, Additions to Esther, Prayer of Azariah, Susanna, Bel, Prayer of Manasseh, Psalm 151 | WEBBE deuterocanon (public domain) |
| 1 Enoch, Jubilees, 1–3 Meqabyan, 4 Baruch | **Not included yet.** Import them in the app: Settings → Import text for a book. Their audio is then made automatically. |

The import feature takes a plain `.txt` file with `Chapter 1` headings and numbered verses, or lines like `1:1 text`.

## Optional: make audio on a computer

`tools/make_audio.py` makes MP3s for the whole Bible on a PC with the same kind of voices, for anyone who would rather not prepare audio on the phone. Point the app at that folder under Settings → Pre-made audio folder.

## Credits

Voice engine: [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) (Apache-2.0); `Tts.kt` is included from v1.13.8. Voices: [Piper](https://github.com/rhasspy/piper) models; see each voice's model card for its license.
