# Download Kobo audiobooks

Connect your Kobo account on Android to download supported audiobooks you own. Kobo handles sign-in in your browser. Kvekk keeps account authorization encrypted on the device and uses the normal Downloads queue for audio.

## Connect your account

1. Open Kobo in **Profile → Sources** and choose **Connect Kobo account**.
2. Complete Kobo's browser sign-in and enter the displayed activation code if requested.
3. Return to Kvekk and choose **Check Kobo connection**. If activation is pending, finish the browser step and check again. Start sign-in again if the code expires.
4. Your supported owned audiobooks appear after connection. Choose **Sync Kobo library** to refresh them. An empty supported list does not establish that your account owns no audiobooks.

Sources manages connections and existing account libraries. Find new titles in **Explore**, using the Kobo source filter.

## Download and listen

Choose **Download audio** beside an owned title in the Kobo account library, or open a recording in Explore or your saved Library and choose its Kobo download action. Public store metadata alone does not establish download access; Kvekk checks the connected account's recording identity.

The download reuses your configured audiobook folder. If none is configured, choose a writable folder when prompted. Each audiobook gets its own folder, and progress, pause, cancellation and retry appear in **Library → Downloads**. The queue continues after you leave the source page.

When ready, choose **Play**. Audio attaches to the intended saved book without a separate import. Existing playable audio is kept, and downloads preserve that book's details and listening history.

Provider cover art is cached on the device for offline use. Chapter names come from Kobo's matching navigation metadata, with **Chapter N** as the fallback. File ordering prefixes stay on disk; they are not chapter display names. Normal account sync also repairs older Kobo records with technical chapter labels and missing provider artwork, without renaming their files, changing audio URIs or resetting progress. Chosen and imported local covers remain unchanged.

## Retry or disconnect

If a download fails, check your connection and folder access, then retry in Downloads. Retry resolves fresh delivery access from the connected account. Sync the Kobo account library or reconnect if authorization expired.

Only supported unprotected audio uses this file-download route. Use Kobo's app or website for unsupported or protected editions; Kvekk does not decrypt them.

**Disconnect Kobo account** removes Kvekk's saved authorization. Downloaded audio and Library books remain on the device. Your browser may remain signed in to Kobo.

## Verification

[Android verification on 14 November 2026](verification-2026-11-14-kobo-downloads.md) covers the real owned recording of *Automatic Noodle*: the normal queue, configured destination, 25 named audio parts, cached cover and chapter list offline, and advancing local playback. A reconstructed older-record case confirmed metadata repair preserved audio URIs and progress; the 25 original audio file hashes stayed unchanged. These results describe the tested Android emulator and recording, not every Kobo edition or iOS behavior.
