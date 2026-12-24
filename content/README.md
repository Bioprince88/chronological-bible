# Book texts the app downloads

The app checks `manifest.json` here whenever it has internet. To add or change a book:

1. Put its text in `books/<Book_Name>.json`, using underscores for spaces (e.g. `1_Enoch.json`).
   The file is a list of chapters, each a list of verses: `[["verse 1", "verse 2"], ["chapter 2 verse 1"]]`
2. Add or raise its number in `manifest.json`, e.g. `"1 Enoch": 1`. Raise it again after any change.

The phone downloads the new text, keeps it offline, and prepares its audio.

## Where each text comes from

- **1 Enoch**: R. H. Charles, *The Book of Enoch* (1917), via Project Gutenberg #77935. Public domain.
- **Jubilees**: R. H. Charles, *The Book of Jubilees* (1913/1917), via sacred-texts.com. Public domain.
  Margin dates (A.M.) and footnotes removed. A few verses whose numbers were missing in the source are joined to the verse before.
- **4 Baruch** (Paraleipomena Jeremiou, longer version): translated by Robert A. Kraft and Ann-Elizabeth Purintun (1972),
  CCAT, University of Pennsylvania, https://ccat.sas.upenn.edu/rak/publics/pseudepig/ParJer-Eng.html.
  Freely available for non-commercial use with credit to the translators and CCAT.
- **1 Meqabyan**: based on Feqade Selassie's English translation as published at
  https://www.pseudepigrapha.com/EtheopianBible/Etheopian1Meqabyan.html (the site presents it as public domain).
  Chapters 1 and 8–36 were rewritten into plain modern English for this app; chapters 2–7 come from the
  Wikisource translation (CC BY-SA 4.0), which was itself cleaned up from the same text.
- **2 and 3 Meqabyan**: Wikisource community translations (Translation:2_Meqabyan, Translation:3_Meqabyan),
  CC BY-SA 4.0, https://en.wikisource.org.
