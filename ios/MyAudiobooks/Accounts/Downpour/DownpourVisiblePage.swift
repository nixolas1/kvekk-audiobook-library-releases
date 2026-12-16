import Foundation

/// Runs only in WebKit's isolated client world, on the official shelf or a
/// product page. Return scoped facts, never the DOM, account JSON or form data.
enum DownpourVisiblePage {
    static let script = #"""
    (() => {
      const official = u => u.protocol === 'https:' && !u.port && !u.username && !u.password &&
        ['downpour.com','www.downpour.com'].includes(u.hostname);
      if (!official(location)) return;
      const libraryPath = '/pages/my-library';
      if (location.pathname !== libraryPath && !/^\/products\/book-[a-zA-Z0-9-]+\/?$/.test(location.pathname)) return;
      const normalize = s => String(s || '').replace(/\s+/g, ' ').trim();
      const text = e => normalize(e && e.innerText);
      const excluded = 'product-recommendations, [class*="recommend" i], [class*="related" i], [hidden], [aria-hidden="true"], [inert], template, noscript';
      const visible = e => {
        if (!e || e.closest(excluded) || !Array.from(e.getClientRects()).some(r => r.width > 0 && r.height > 0)) return false;
        for (let p = e; p; p = p.parentElement) {
          const style = getComputedStyle(p);
          if (style.display === 'none' || style.visibility !== 'visible' || Number(style.opacity) === 0) return false;
        }
        return true;
      };
      const all = (root, selector) => root ? Array.from(root.querySelectorAll(selector)).filter(visible) : [];
      const enabled = e => visible(e) && !e.matches(':disabled, [disabled]') &&
        !e.closest('[aria-disabled="true"]') && getComputedStyle(e).pointerEvents !== 'none';
      const excerpt = e => e.closest('[class*="sample" i], [class*="preview" i], [class*="excerpt" i]') ||
        /sample|preview|trailer|excerpt/i.test([text(e), e.title, e.getAttribute('aria-label'), e.getAttribute('data-action')].join(' '));
      const full = e => enabled(e) && !excerpt(e) && /^download(?: title| audiobook| full audiobook)?$/i.test(text(e) || normalize(e.getAttribute('aria-label')));
      const play = e => enabled(e) && !excerpt(e) && e.matches('button[data-action="play-book"]');
      const product = a => {
        try {
          const u = new URL(a.href);
          const id = u.pathname.match(/^\/products\/(book-[a-zA-Z0-9][a-zA-Z0-9-]{0,145})\/?$/);
          return official(u) && id ? id[1] : null;
        } catch (_) { return null; }
      };
      const rowSelector = 'product-item, article, li';
      const drawerSelector = 'quick-buy-drawer.drawer--library .download-container';
      function entry(row) {
        const links = all(row,'a[href]').filter(product);
        const handles = new Set(links.map(product));
        if (handles.size > 1) return null;
        const body = text(row);
        const isbns = new Set(Array.from(body.matchAll(/ISBN(?:-1[03])?\s*:?\s*([0-9Xx](?:[ -]?[0-9Xx]){9,12})(?![0-9Xx-])/gi), x => x[1].replace(/[ -]/g,'').toUpperCase()));
        if (/ISBN(?:-1[03])?\s*:?\s*[0-9]/i.test(body) && !isbns.size) return null;
        if (isbns.size > 1 || (!handles.size && !isbns.size)) return null;
        const marked = all(row, '[data-variant-title], [data-format], .variant-title, .format');
        if (row.matches('[data-variant-title], [data-format]')) marked.push(row);
        const formats = marked.map(e => normalize(e.getAttribute('data-variant-title') || e.getAttribute('data-format') || text(e))).filter(Boolean);
        const audio = s => /^(audio|audiobook)$/i.test(s);
        const controls = all(row, 'a,button');
        const title = links.map(text).find(Boolean) || text(all(row,'.product-item-meta__title,h2,h3,h4')[0]);
        return {
          handle: handles.size ? links.map(product)[0] : null,
          title: title.slice(0,1000), author: text(all(row, '.product-meta__author-link,.author,[data-author]')[0]).slice(0,500),
          isbn: isbns.size ? Array.from(isbns)[0] : null,
          audiobook: formats.some(audio) || /\bFormat\s*:\s*audiobook\b/i.test(body),
          conflictingFormat: formats.some(s => !audio(s)) || /\bFormat\s*:\s*(?:Audio CD|MP3 CD|eBook|Hardcover|Paperback)\b/i.test(body),
          play: controls.some(play), download: controls.some(full),
          appOnly: /This Title is App Exclusive|only available to stream or download on the Downpour app/i.test(body),
          unowned: /not in your library|you do not own this title/i.test(body)
        };
      }
      function roots() {
        const library = all(document, '.shopify-section--my-library, [data-section-id*="component_my_library"]')[0];
        const items = all(library, '.bookshelf-data-container product-item, .bookshelf-data-container article, .bookshelf-data-container li');
        // Do not associate a control from a nested card with its containing card.
        const rows = items.filter(e => !all(e,rowSelector).some(child => all(child,'a[href]').some(product)))
          .concat(all(document,drawerSelector));
        return {library, rows, items};
      }
      const busy = root => document.readyState !== 'complete' || root.matches('[aria-busy=true], [loading], .is-loading') ||
        all(root,'[aria-busy=true], [role=progressbar], .is-loading, .loading').length > 0;
      const signedOut = root => all(root,'.empty-state h5').some(e => /you must be signed in to access your library/i.test(text(e)));
      let observed, observer, changed, gesture;
      window.downpourSnapshot = () => {
        const result = {library:false, signedOut:false, empty:false, filtered:false, loading:document.readyState !== 'complete',
          settled:false, hasItems:false, entries:[], productPlay:false};
        const {library, rows, items} = roots();
        if (location.pathname === libraryPath && library) {
          if (observed !== library) {
            if (observer) observer.disconnect();
            observed = library;
            changed = performance.now();
            observer = new MutationObserver(() => { changed = performance.now(); });
            observer.observe(library, {subtree:true,childList:true,characterData:true,attributes:true,
              attributeFilter:['class','style','hidden','aria-busy','aria-hidden']});
          }
          result.library = true;
          result.signedOut = signedOut(library);
          result.loading = busy(library);
          result.hasItems = items.length > 0;
          result.settled = !result.loading && performance.now() - changed >= 5000;
          const unfiltered = v => /^(?:|all|any|all formats|all books|all titles)$/i.test(normalize(v));
          result.filtered = !!(location.search || location.hash) ||
            all(library,'input[type=search],input[name*=search i],input[name*=query i],input.main-search__input').some(e => !!e.value.trim()) ||
            all(library,'select').some(e => /format|filter|category|status/i.test([e.name,e.id,e.className,e.getAttribute('aria-label')].join(' ')) && !unfiltered(e.value)) ||
            all(library,'input[type=checkbox]:checked,input[type=radio]:checked').some(e => !unfiltered(e.value) && !Array.from(e.labels || []).some(l => unfiltered(text(l)))) ||
            all(library,'[data-filter][aria-pressed=true],[data-format][aria-selected=true],[role=tab][aria-selected=true]').some(e => !unfiltered(text(e)));
          if (!result.signedOut && !result.loading) {
            result.empty = !items.length && all(library,'.empty-state, h4, h5, p, span, div').some(e =>
              text(e) === 'Your library is empty. Find your next favorite book in the store!');
            result.entries = rows.slice(0,300).map(entry).filter(Boolean);
          }
        } else {
          const form = all(document,'main .product-form')[0];
          if (form && form.classList.contains('bookshelf-player--active') && !form.closest('quick-buy-drawer')) {
            const player = all(form, 'bookshelf-player')[0];
            if (player && /^audiobook$/i.test(normalize(player.getAttribute('data-variant-title'))) && normalize(player.getAttribute('data-variant-sku'))) {
              result.productPlay = all(player,'.bookshelf-player__container[role=region][aria-label="Audiobook Player"] button[data-action=play-book]').some(play);
            }
          }
        }
        return JSON.stringify(result);
      };
      document.addEventListener('click', event => {
        gesture = null;
        if (!event.isTrusted || location.pathname !== libraryPath || !event.target.closest) return;
        const control = event.target.closest('a,button');
        if (!control || !full(control)) return;
        const {library, rows} = roots();
        if (!library || busy(library) || signedOut(library)) return;
        const row = rows.find(e => e.contains(control));
        const item = row && entry(row);
        if (!item || !item.download || item.appOnly || item.unowned || item.conflictingFormat) return;
        gesture = {item, at:performance.now(), href:control.matches('a[href]') ? control.href : null};
      }, true);
      window.takeDownpourGesture = destination => {
        const selected = gesture;
        gesture = null;
        if (!selected || performance.now() - selected.at > 3000 || location.pathname !== libraryPath) return null;
        if (selected.href && selected.href !== destination) return null;
        return JSON.stringify(selected.item);
      };
    })();
    """#
}
