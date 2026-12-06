# Website gallery fixtures

`books.json` records real titles, authors, series, and official author/publisher cover image URLs. The cover files are test-only reference artwork for native screenshots; they are not audio files or evidence of a particular available recording. Print cover artwork may differ from audiobook edition artwork.

`WebsiteGalleryCaptureTest` renders current production Compose components inside a full native window using `app.mybooks.screensqa`, a separate task-only package. Its library membership, audio-file references, playback positions, durations, source ownership/availability, activity, and reminder state are constructed sample data. No account sign-in, download, full playback, or reminder delivery is established by these captures. Goodreads and Open Library appear only as metadata sources in the source directory, never as audiobook acquisition offers.

The Releases fixture uses the announced forthcoming books *Floralinda*, *Alecto the Ninth*, and *Ghostbloods 1*. Its dates are illustrative recording dates relative to capture day, not verified audiobook release dates. Floralinda art comes from the author's site; the other forthcoming books use native no-cover fallbacks. Matching authors and series are included in fixture follows.

Floralinda cover: https://images.squarespace-cdn.com/content/v1/679b84228ef4343aba3eb1d5/545de056-2dc4-4f02-88e4-2bdfd0338225/Floralinda+cover.jpg

Forthcoming title references: https://tamsynmuir.com/ , https://tamsynmuir.com/about , https://www.brandonsanderson.com/blogs/blog/state-of-the-sanderson-2025

Use a task-local Gradle init override for application/test IDs and a task-local androidTest manifest with unique provider authorities. Do not replace the real app or another QA package to obtain these images. Preserve the complete original device PNGs and artifact/source hashes in the external capture manifest. Website gallery copy must disclose sample state.

`recommendations.json` lists six real books that are deliberately not in the sample library, so the For you capture has something to recommend. Each record names the URL its cover came from: an author site, the publisher's cover service, or Open Library where no official image URL was found. As above, print cover artwork may differ from the audiobook edition.
