# Book texts the app downloads

The app checks `manifest.json` here whenever it has internet. To add or change a book:

1. Put its text in `books/<Book_Name>.json`, using underscores for spaces (e.g. `1_Enoch.json`).
   The file is a list of chapters, each a list of verses: `[["verse 1", "verse 2"], ["chapter 2 verse 1"]]`
2. Add or raise its number in `manifest.json`, e.g. `"1 Enoch": 1`. Raise it again after any change.

The phone downloads the new text, keeps it offline, and prepares its audio.
