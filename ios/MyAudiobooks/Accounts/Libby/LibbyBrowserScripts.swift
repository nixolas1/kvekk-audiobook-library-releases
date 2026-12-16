import Foundation

/// Values are supplied via WebKit's structured arguments, never interpolated
/// into JavaScript. The app identity stays in native code. Each attempt has a
/// fresh document and handle, so late callbacks cannot advance its successor.
enum LibbyBrowserScripts {
    static let contentRules = #"""
    [{"trigger":{"url-filter":".*"},"action":{"type":"block"}},
     {"trigger":{"url-filter":"^https://libbyapp\\.com(:443)?/"},"action":{"type":"ignore-previous-rules"}},
     {"trigger":{"url-filter":"^https://[a-z0-9.-]+\\.libbyapp\\.com(:443)?/"},"action":{"type":"ignore-previous-rules"}},
     {"trigger":{"url-filter":"^https://[a-z0-9.-]+\\.listen\\.libbyshelf\\.com(:443)?/"},"action":{"type":"ignore-previous-rules"}},
     {"trigger":{"url-filter":"^https://[a-z0-9.-]+\\.overdrive\\.com(:443)?/"},"action":{"type":"ignore-previous-rules"}}]
    """#

    static let connect = #"""
    if (location.origin !== 'https://libbyapp.com' || window !== top) return {state: 'changed'};
    let s = window[handle];
    if (!s) {
        if (action !== 'start') return {state: 'changed'};
        s = window[handle] = {state: 'loading', triedSync: false, triedClone: false};
    }
    const active = () => window[handle] === s && !s.closed;
    const set = state => { if (active()) s.state = state; };
    if (!window.APP?.patron?.loans || !APP.sentry || !APP.nav || !APP.router?.route) return {state: 'loading'};
    const loan = APP.patron.loans.find({'title.titleId': titleID, 'card.cardId': cardID});
    const keys = [loan?.card?.advantageKey, loan?.library?.baseKey, loan?.library?.preferredKey];
    const libraryKey = keys.find(key => key && libraries.includes(key));
    const site = String(loan?.library?.websiteId || '');
    const exact = loan && loan.card.cardId === cardID && loan.title.titleId === titleID &&
                  libraryKey && (!website || site === website);
    if (exact) {
        delete s.code;
        const route = 'open/loan/' + cardID + '/' + titleID;
        const path = (APP.router.route.path || '').replace(/^\/+/, '');
        const onRoute = path === route || path.startsWith(route + '/');
        if (!s.opens || (!onRoute && Date.now() - s.openedAt >= 8000 && s.opens < 4)) {
            s.opens = (s.opens || 0) + 1;
            s.openedAt = Date.now();
            APP.nav.go(route);
            return {state: 'opening'};
        }
        if (!onRoute) return {state: 'opening'};
        const frames = Array.from(document.querySelectorAll('iframe')).filter(frame => {
            const r = frame.getBoundingClientRect(), style = getComputedStyle(frame);
            if (!(r.width > 0 && r.height > 0 && r.bottom > 0 && r.right > 0 &&
                  r.top < innerHeight && r.left < innerWidth && style.display !== 'none' &&
                  style.visibility !== 'hidden' && Number(style.opacity) > 0)) return false;
            try {
                const u = new URL(frame.src, location.href);
                return u.protocol === 'https:' && !u.port && !u.username && !u.password &&
                    ['.listen.libbyapp.com', '.listen.libbyshelf.com', '.listen.overdrive.com'].some(x => u.hostname.endsWith(x));
            } catch (_) { return false; }
        });
        if (frames.length !== 1) return {state: 'opening'};
        const frame = frames[0], origin = new URL(frame.src, location.href).origin;
        if (s.reader && s.reader !== frame) return {state: 'changed'};
        s.reader = frame;
        if (action === 'handshake') frame.contentWindow.postMessage({type: 'kvekk-loan', handle}, origin);
        return {state: 'ready', cardID: loan.card.cardId, titleID: loan.title.titleId, libraryKey,
                websiteID: site, origin};
    }
    if (s.opens) return {state: 'changed'};
    const sync = next => {
        set('syncing');
        const done = () => { if (active() && s.state === 'syncing') set(next); };
        if (APP.patron.sync?.commence) {
            setTimeout(done, 15000);
            APP.patron.sync.commence({freshness: 0, syncTags: 'coordinate', syncJourneys: false,
                                      onSuccess: done, onFailure: done});
        } else { done(); }
    };
    if (action === 'signIn') {
        delete s.code;
        set('signingIn');
        APP.nav.go('interview/authenticate/recover');
    } else if (action === 'declined') {
        delete s.code;
        set('login');
    } else if (action === 'approved' && s.state === 'code') {
        set('polling');
    }
    if (s.state === 'loading' && !s.triedSync && APP.patron.cards?.all?.length) {
        s.triedSync = true;
        sync('refreshed');
    } else if (['loading', 'refreshed'].includes(s.state) && !s.triedClone) {
        s.triedClone = true;
        set('requesting');
        APP.sentry.get('chip/clone/code', {role: 'pointer'}, r => {
            if (active() && s.state === 'requesting') { s.code = String(r.code || ''); set('code'); }
        }, () => set('login'));
    } else if (s.state === 'polling') {
        set('checking');
        APP.sentry.get('chip/clone/code', {role: 'pointer', code: s.code}, r => {
            if (!active() || s.state !== 'checking') return;
            if (r.result !== 'fulfilled') { set(String(r.code) === s.code ? 'polling' : 'login'); return; }
            delete s.code;
            set('cloning');
            APP.sentry.post('chip/clone', {blessing: r.blessing}, () => {
                if (!active() || s.state !== 'cloning') return;
                APP.sentry.forgetIdentity();
                sync('login');
            }, () => set('login'));
        }, () => set('login'));
    }
    return {state: s.state, code: s.state === 'code' ? s.code : ''};
    """#

    static let listen = #"""
    (() => {
        if (window === top || location.protocol !== 'https:' || location.port ||
            !['.listen.libbyapp.com', '.listen.libbyshelf.com', '.listen.overdrive.com'].some(x => location.hostname.endsWith(x))) return;
        addEventListener('message', event => {
            if (event.source !== parent || event.origin !== 'https://libbyapp.com' ||
                event.data?.type !== 'kvekk-loan' || typeof event.data.handle !== 'string') return;
            window.webkit.messageHandlers.kvekkReader.postMessage(event.data.handle);
        });
    })();
    """#

    static let snapshot = #"""
    if (location.origin !== origin || window === top) return null;
    const m = window.BIF?.map;
    if (!m || !Array.isArray(m.spine) || m.spine.length > 1000 || !BIF.objects?.compass) return null;
    const snapshot = { page: location.href, title: m.title?.main || '',
        reserveID: String(m['-odread-crid'] || ''), titleID: String(m['-odread-title-id'] || ''),
        loanKey: String(m['-odread-loan-key'] || ''),
        book: {spine: m.spine.map(x => ({path: x.path, '-odread-original-path': x['-odread-original-path'],
            'audio-duration': x['audio-duration'], '-odread-spine-position': x['-odread-spine-position'],
            '-odread-file-bytes': x['-odread-file-bytes']})), nav: m.nav || {},
            '-odread-cmpt-params': m['-odread-cmpt-params'] || []}};
    const json = JSON.stringify(snapshot);
    return json.length <= 4 * 1024 * 1024 ? json : null;
    """#

    static let seek = #"""
    if (location.origin !== origin || window === top || !window.BIF?.objects?.compass) return null;
    const mute = () => Array.from(document.querySelectorAll('audio,video')).forEach(a => {a.muted = true; a.pause();});
    mute();
    const since = performance.now();
    BIF.objects.compass.at({floc: index + 0.1}).seek();
    for (let i = 0; i < 12; ++i) {
        await new Promise(done => setTimeout(done, 100));
        mute();
        if (Math.floor(Number(BIF.objects.spool?.focus?.floc)) !== index) continue;
        const urls = performance.getEntriesByType('resource').filter(e => e.startTime >= since).map(e => e.name);
        document.querySelectorAll('audio,video').forEach(a => {if (a.currentSrc) urls.push(a.currentSrc);});
        if (urls.length || i >= 5) return urls.slice(-48).filter(x => x.length <= 16384);
    }
    return null;
    """#
}
