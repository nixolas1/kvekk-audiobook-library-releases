// Native captures and sample-data provenance: website/screenshot-provenance.md.
export const gallerySampleNote = 'Sample library. Library connections, recording details, availability, listening activity, release dates and reminders are staged.';

export interface GalleryScreen { file: string; title: string; description: string; alt: string }

export const galleryScreens: GalleryScreen[] = [
  {file:'library.webp',title:'Your library',description:'Keep saved books together and see where you left off.',alt:'Kvekk Library list with sample science fiction and fantasy books and listening progress'},
  {file:'library-lists.webp',title:'Lists that overlap',description:'Organize books into your own lists, or find unfiled books in Default.',alt:'Kvekk Library list selector showing All lists, Default and two sample custom lists over the original book list'},
  {file:'library-shelves.webp',title:'Series on shelves',description:'Switch the library to series shelves and browse each series as a row of covers.',alt:'Kvekk Library series shelves with sample science fiction books in horizontal rows'},
  {file:'for-you.webp',title:'Picks for you',description:'See what’s coming up, the next book in each of your series and suggestions based on your library.',alt:'Kvekk For you with a staged upcoming release and next-in-series suggestions'},
  {file:'explore.webp',title:'Find your next listen',description:'Choose how far to stray from your taste, from close to home to far afield, and get picks with a reason for each.',alt:'Kvekk Explore recommendation picker with Close to home selected and sample picks'},
  {file:'new-releases.webp',title:'Releases & reminders',description:'See upcoming recordings and choose which release days get a reminder on this device.',alt:'Kvekk Releases agenda with staged future recording dates and reminder choices'},
  {file:'following.webp',title:'Follow authors & series',description:'Keep authors and series you want to hear more from together in Following.',alt:'Kvekk Following with sample science fiction and fantasy authors and series'},
  {file:'series.webp',title:'A series, in order',description:'See the main sequence, track finished books and resume listening.',alt:'Kvekk ordered series overview with sample reading progress and a Resume action'},
  {file:'player.webp',title:'Playback at your pace',description:'Change playback speed, set a sleep timer and pick up where you stopped.',alt:'Kvekk light audiobook player with sample progress, speed and sleep controls'},
  {file:'source-comparison.webp',title:'Your libraries, one recording',description:'See each library’s availability and choose where to borrow or place a hold.',alt:'Kvekk native book details with one Libby recording card and separate staged Oslo Public Library and Queer Liberation Library rows'},
  {file:'source-comparison-more.webp',title:'More recording options',description:'Check a recording’s account access before choosing how to listen.',alt:'Kvekk native recording details with Downpour ownership unverified, Sign in / check and Open edition on Downpour actions'},
  {file:'search.webp',title:'Search your sources',description:'Search by title, author or series, then narrow the results by source.',alt:'Kvekk Explore with staged audiobook search results across populated sources'},
  {file:'sources.webp',title:'Manage your sources',description:'Choose catalogs and manage supported account connections in one place.',alt:'Kvekk Sources with native provider cards for Audible, AudiobookBay, Soulseek and Audiobookshelf and catalog switches'},
  {file:'profile.webp',title:'Your listening, over time',description:'See your listening time by week, month or year, alongside your finished-book count.',alt:'Kvekk Profile with staged listening totals and finished-book counts'},
  {file:'listening-history.webp',title:'Look back at your activity',description:'Review finished books, days to finish and listening activity for the selected period.',alt:'Kvekk Listening history with staged daily listening graph, finished books, days to finish and per-book activity'},
  {file:'player-dark.webp',title:'After dark',description:'Keep familiar playback controls in Kvekk’s warm dark theme.',alt:'Kvekk dark audiobook player with sample science fiction listening progress'},
];

// iPhone 16 Pro simulator captures at 1206×2622, published at 1080×2348.
export const iosGalleryScreens: GalleryScreen[] = [
  {file:'ios-library.webp',title:'Your library',description:'Keep saved books together and see where you left off.',alt:'Kvekk for iPhone Library list with fifteen sample science fiction and fantasy books, Continue listening covers and Finished and On device labels'},
  {file:'ios-library-lists.webp',title:'Lists that overlap',description:'Organize books into your own lists, or find unfiled books in Default.',alt:'Kvekk for iPhone Lists sheet over the library with All lists, Default, Weekend picks, Epic fantasy and a New list button'},
  {file:'ios-library-shelves.webp',title:'Lists on shelves',description:'Switch the library to shelves and browse each list as a row of covers.',alt:'Kvekk for iPhone Library shelves with Weekend picks, Epic fantasy and In orbit rows of sample covers'},
  {file:'ios-library-named.webp',title:'A named list',description:'Open Weekend picks to see only its five books, grouped by series.',alt:'Kvekk for iPhone Library filtered to the Weekend picks list with Dungeon Crawler Carl and Red Rising series rows'},
  {file:'ios-series.webp',title:'Grouped by series',description:'Books sit together under their series, with Play on each cover.',alt:'Kvekk for iPhone Library with Dungeon Crawler Carl and Red Rising grouped as series rows under Continue listening'},
  {file:'ios-equalizer.webp',title:'Sound, shaped',description:'Turn on the equalizer and adjust bass, treble, low mids and voice bands.',alt:'Kvekk for iPhone Sound sheet with the equalizer enabled and expanded band sliders'},
  {file:'ios-profile-frog.webp',title:'Profile',description:'Preferences, playback, storage, backups, and the frog pond.',alt:'Kvekk for iPhone Profile with download rows, the Frog pond and the frog mascot above the tab bar'},
  {file:'ios-library-dark.webp',title:'Library after dark',description:'The same library in Kvekk’s warm dark theme.',alt:'Kvekk for iPhone dark Library list with sample books, Finished and On device labels'},
  {file:'ios-library-shelves-dark.webp',title:'Shelves after dark',description:'Keep your lists on shelves in the dark theme too.',alt:'Kvekk for iPhone dark Library shelves with Weekend picks, Epic fantasy and In orbit rows'},
  {file:'ios-series-dark.webp',title:'Series after dark',description:'Series rows keep Play on each cover in the dark theme.',alt:'Kvekk for iPhone dark Library with Dungeon Crawler Carl and Red Rising series rows'},
];
