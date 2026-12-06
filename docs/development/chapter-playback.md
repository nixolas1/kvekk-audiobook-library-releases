# Chapter playback — 0.6.0

The player reads embedded chapter titles and timestamps from local audio, including Audible M4B output, without copying or changing the file. Multi-file books retain playlist order; a file without embedded chapters becomes one chapter named after the file. Mixed books work too.

## Player controls

- Tap the current chapter to open the list, with chapter titles, starting times and lengths. Tap a row to jump directly, keeping playback paused or playing as it was.
- Next moves to the next chapter, including across files. Previous restarts the current chapter after three seconds; near its start it moves to the previous chapter. The last chapter disables Next.
- A thin full-book progress bar attaches beneath the cover. The main seek bar spans the current chapter and sits directly above playback controls. The default time row shows chapter elapsed, book remaining and chapter duration. Tap that row to choose each position independently (chapter/book elapsed, remaining, duration, or hidden), and optionally adjust remaining time for playback speed. Choices persist. Unknown times remain unknown.
- Transport, seeking and compact speed/sleep/EQ buttons are anchored together at the bottom. The chapter button has a left-hand icon and one ellipsized title line, without a chapter-count label. The full title remains in the chapter list; narrator text is omitted from the player. Existing skip-by-seconds, speed, sleep and equalizer controls remain available. Automatic advancement and saved file index/position use the existing Media3 service.

## Implementation

`AudioChapter` uses file-relative start/end times and a playlist index. `ChapterRepository` probes file and SAF content URIs on a background dispatcher, then caches bounded metadata by URI, current size, duration and acquisition ID. Results are sorted, deduplicated, clamped to known duration and supplied with readable fallback titles. No Room schema change is needed.

FFprobe allows only local file/pipe/SAF protocols, including nested reads, with bounded output and a 20-second timeout. HLS/DASH offline packages and network URIs are not probed. A shared native mutex prevents chapter probes and protected-audio conversion from interfering with FFmpegKit's global session cleanup. Cancelled or superseded chapter loads cannot overwrite the current book. If metadata cannot be read, playback still works using file-level chapters.

## Verification — October 17

- 498 JVM tests passed after the time-display additions; lint: zero errors, 57 warnings.
- 16 device tests passed on disposable emulator-5556: chapter parsing through file/SAF, generated containers, multi-file navigation, pause preservation, service reconnection, local-playlist network isolation and protected-audio conversion.
- A real Audible download of If This Isn't Nice, What Is? produced 14 named chapters with a 2:23:54 total. Playback advances, and the chapter list contains real titles including Opening Credits, Introduction and How to Make Money and Find Love!.
- Account emulator updated in place, preserving all 314 library records, saved sign-ins and existing audio. No instrumentation tests ran on that emulator.

Physical-device background playback and battery behaviour still need broader testing. Streaming packages fall back to file-level navigation unless chapter metadata is available locally.
