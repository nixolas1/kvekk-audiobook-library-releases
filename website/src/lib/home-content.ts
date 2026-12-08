// Listener-facing Android catalog. README.md and linked area guides own implementation detail.
export const featureGroups = [
  {id:'library', title:'Library & series shelves', summary:'Keep your books and your place together.', items:[
    'Browse covers in a list or series shelves, search your library, and filter by source, saved books or audio on your device.',
    'Sort your books, track finished titles and open an ordered series overview to find the next unread book.',
    'Import a book folder or individual audio files, review the title and author, and keep your original files in place. Reimporting a folder preserves progress.',
    'Save bookmarks at the current position, then add names and notes. Reconnect missing audio without starting the book again.'
  ]},
  {id:'discovery', title:'Discovery, follows & releases', summary:'Find the next book in your series, or something different.', items:[
    'For you brings together upcoming recordings, next-in-series books and recommendations based on your library.',
    'Follow authors and series, browse their catalogs in reading order, and explore subjects and related tags.',
    'Pick books you liked to shape local recommendations. Like, Interested and Listened remain separate choices.',
    'Browse the Releases agenda and opt into release-day reminders on this device. Recording dates and confirmed availability stay separate.'
  ]},
  {id:'sources', title:'Source search & recording comparison', summary:'Compare the recording before choosing how to listen.', items:[
    'Search installed sources together by title, author or series, narrow by source, and sort by best match, title or series order.',
    'Compare narrator, duration, file size, format, quality and price when the source supplies them. Unknown details stay unknown.',
    'Manage supported accounts and their shelves in Sources. Catalogs include Audible, AudiobookBay, Audiobookshelf, Libby, Downpour, Kobo and LibriVox, with metadata and library-search sources alongside them.',
    'Add supported source plugins from the bundled catalog or a community catalog. Review a plugin and its permissions before installing.',
    'Account access and downloads depend on the provider, title and region. A search result, preview or store listing does not establish ownership or full-audio access.'
  ]},
  {id:'downloads', title:'Downloads & offline listening', summary:'Save supported audio to your chosen audiobook folder.', items:[
    'Use one Downloads queue for supported account downloads, file links, chapter sets and torrents. Choose files where needed, follow progress, cancel or retry, and play when ready.',
    'Download supported Audible recordings, owned Kobo books, active Libby loans and LibriVox chapter sets through their available account flows. Downpour delivery varies by edition; some titles require browser download and local import.',
    'Listen to downloaded audio and imported files offline. Remote audio needs its server or host until saved locally.',
    'Prefer unmetered downloads and optionally connect an existing TorBox account. Direct torrent downloads are also available.',
    'Remove downloaded audio separately from its saved library entry. Imported originals stay in place. Protected Audible audio is private to this installation and may need downloading again after reinstalling or changing devices.'
  ]},
  {id:'player', title:'Playback & chapters', summary:'Listen in the background, at your own pace.', items:[
    'Resume where you stopped, use the mini-player while browsing, or open full-screen playback. Multi-file books follow natural filename and disc order.',
    'Set playback speed from 0.50× to 2.00×, seek within a chapter or file, and use embedded chapter names and previous/next controls when available.',
    'Set rewind and forward intervals, and optionally rewind on resume according to how long playback was paused.',
    'Use bookmarks and the listening timeline to return to earlier positions. Android notification controls keep playback within reach.',
    'Long-press the player cover to edit its cutout with Keep and Remove brushes. Your original cover stays saved.'
  ]},
  {id:'sleep', title:'Sleep timer & nighttime settings', summary:'Let the story wind down with you.', items:[
    'Set a timer from 5 to 180 minutes, or stop at the end of a chapter when chapter information is available.',
    'Choose a fade-out and snooze near the end by shaking or turning your phone, with an optional quiet confirmation sound.',
    'Optionally apply sleep-mode EQ, speed and pitch while the timer runs. Schedule the black theme for your night hours.'
  ]},
  {id:'sound', title:'Sound for your output', summary:'Adjust the voice without changing your whole phone.', items:[
    'Use a five-band equalizer, independent pitch from −4 to +4 semitones, and left/right balance.',
    'Optionally remember EQ, balance and pitch for the active output, including identifiable Bluetooth devices. Phone-speaker loudness is a separate preference.'
  ]},
  {id:'history', title:'Listening activity & history', summary:'Look back at the time you spent listening.', items:[
    'See measured listening time by week, month or year, and browse dated sessions recorded on this device.',
    'Activity is retained for 365 days from local tracking, without backfilling earlier listening. The library finished count is separate from measured activity.',
    'Timer starts and timer-caused stops appear in listening history. Portable backups do not include activity history.'
  ]},
  {id:'care', title:'Backups, appearance & library care', summary:'Keep your library familiar and recoverable.', items:[
    'Save and restore portable library backups, then reconnect audio folders when needed. Backups do not transfer provider sign-ins or protected audio access.',
    'Choose parchment light, walnut dark or pure-black OLED themes, and decide whether the player shows the book title and author.',
    'Find About & Help, preview diagnostics before sharing them, and open support and license information from Profile.'
  ]}
];

// One source supplies the visible answers and FAQPage structured data.
export const faqs = [
  {id:'android', question:'Which devices can I use?', answer:'The public beta is for Android 8.0 or later. Download the APK above for all book sources and direct-install features, or join the Play Store internal test with an invited Google account. The iPhone app is not released; you can register interest through the iOS link above.'},
  {id:'cost', question:'Is Kvekk free? Are audiobooks included?', answer:'The current Android beta is free to download. Kvekk does not include a paid audiobook subscription or give access to books you do not own or have permission to borrow. Purchases, library cards and provider subscriptions have their own terms.'},
  {id:'account', question:'Do I need a Kvekk account or a server?', answer:'No Kvekk account or home server is required for local listening. Your library lives on your phone. Sign in separately to sources that need an account, or connect an Audiobookshelf server if you already use one.'},
  {id:'providers', question:'Can I use Audible, Libby, Kobo or my own files?', answer:'You can import local audio and connect supported source accounts. Audible, Kobo and active Libby audiobook loans have download flows for supported titles. Downpour support depends on the edition and delivery method. Account, title, region and provider restrictions can affect access; a catalog listing alone does not mean it can be downloaded.'},
  {id:'offline', question:'Can I listen without an internet connection?', answer:'Yes, once supported audio is downloaded or local files are imported. Searching sources, account checks, borrowing and downloading need a connection. Audio streamed from a remote server needs that server until you save it locally.'},
  {id:'backup', question:'What moves with a backup or a new phone?', answer:'Portable backups restore library information and listening progress, with audio folders reconnected separately. They do not transfer provider sessions, the local activity history or protected Audible audio access. Keep your original audio and backups; protected titles may need downloading again on a new installation.'},
  {id:'reminders', question:'Do release reminders sync between devices?', answer:'Release reminders are opt-in and local to this device. They do not establish that a recording is available from your provider. The gallery uses staged release dates and reminder choices, rather than publication announcements.'},
  {id:'feedback', question:'How do I report a problem or suggest a feature?', answer:'Use Send feedback beside the download links, or About & Help in the app. Include what you were doing, the app version and the source involved. Review the app’s diagnostics preview before sharing it, and keep account details private.'}
];
