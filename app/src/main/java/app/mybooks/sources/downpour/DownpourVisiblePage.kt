package app.mybooks.sources.downpour

import app.mybooks.sources.CatalogBook
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Reads only visible matching-edition controls. No hidden shelf JSON, account records, cookies or traffic are read. */
internal object DownpourVisiblePage {
    fun script(book: CatalogBook): String {
        val handle = Json.encodeToString(book.id)
        val isbn = Json.encodeToString(book.isbn.orEmpty())
        return """
            (function() {
              const handle = $handle, isbn = $isbn;
              if (!window.__kvekkDownloadGestureListener) {
                window.__kvekkDownloadGestureListener=true;
                document.addEventListener('click',e=>{ if(e.isTrusted) window.__kvekkDownloadGesture={element:e.target.closest('a,button'),at:Date.now()}; },true);
              }
              const visible = e => e && !e.hidden && e.getClientRects().length > 0 && getComputedStyle(e).visibility !== 'hidden' && getComputedStyle(e).display !== 'none';
              const allowed = new Set(['class','id','href','role','aria-label','aria-disabled','disabled','data-variant-title','data-format','data-action','data-variant-sku']);
              function clean(e) {
                if (!visible(e) || ['SCRIPT','STYLE','INPUT','TEXTAREA','SELECT','IFRAME','TEMPLATE'].includes(e.tagName)) return '';
                const n = document.createElement(e.tagName);
                for (const a of e.attributes) if (allowed.has(a.name)) {
                  if (a.name==='href') { try { const u=new URL(a.value,location.href); if (['downpour.com','www.downpour.com'].includes(u.hostname) && u.pathname.startsWith('/products/')) n.setAttribute('href',u.origin+u.pathname); } catch (_) {} }
                  else n.setAttribute(a.name,a.value);
                }
                for (const child of e.childNodes) {
                  if (child.nodeType === 3) n.appendChild(document.createTextNode(child.textContent));
                  else if (child.nodeType === 1) { const h=clean(child); if(h) n.insertAdjacentHTML('beforeend',h); }
                }
                return n.outerHTML;
              }
              function exact(e) {
                return Array.from(e.querySelectorAll('a[href]')).some(a => { try { const u=new URL(a.href); return ['downpour.com','www.downpour.com'].includes(u.hostname) && u.pathname.replace(/\/$/,'') === '/products/'+handle; } catch (_) { return false; } }) || (isbn && e.innerText && e.innerText.includes(isbn));
              }
              const library = document.querySelector('.shopify-section--my-library, [data-section-id*="component_my_library"]');
              let html='', activeExactDownload=false;
              if (library && visible(library)) {
                const empty=library.querySelector('.empty-state');
                let body=empty && visible(empty) ? clean(empty) : '';
                const normalize=t=>String(t || '').replace(/\s+/g,' ').trim();
                const emptyNotice=${Json.encodeToString(DownpourAccessStore.EMPTY_LIBRARY_NOTICE)};
                let explicitEmpty=false;
                const walker=document.createTreeWalker(library,NodeFilter.SHOW_TEXT,{acceptNode:n=>n.parentElement && visible(n.parentElement) && !n.parentElement.closest('script,style,template,noscript,[hidden],[aria-hidden=true]') ? NodeFilter.FILTER_ACCEPT : NodeFilter.FILTER_REJECT});
                while(walker.nextNode()) {
                  const node=walker.currentNode;
                  if(!node.nodeValue.includes('Your library is empty.')) continue;
                  let parent=node.parentElement;
                  for(let depth=0;parent && depth<3 && library.contains(parent);depth++,parent=parent.parentElement) {
                    if(visible(parent) && normalize(parent.innerText)===emptyNotice) explicitEmpty=true;
                  }
                  if(explicitEmpty) break;
                }
                const defaultFilter=v=>/^(?:|all|any|all formats|all books|all titles)$/i.test(normalize(v));
                const searchActive=Array.from(library.querySelectorAll('input[type=search], input[name*=search i], input[name*=query i], input.main-search__input')).some(e=>visible(e) && e.value.trim()!=='');
                const formatActive=Array.from(library.querySelectorAll('select')).some(e=>visible(e) && /format|filter|category|status/i.test([e.name,e.id,e.className,e.getAttribute('aria-label')].join(' ')) && !defaultFilter(e.value));
                const checkedFilter=Array.from(library.querySelectorAll('input[type=checkbox]:checked, input[type=radio]:checked')).some(e=>visible(e) && !defaultFilter(e.value) && !Array.from(e.labels || []).some(l=>defaultFilter(l.innerText)));
                const selectedFilter=Array.from(library.querySelectorAll('[data-filter][aria-pressed=true], [data-format][aria-selected=true], [role=tab][aria-selected=true]')).some(e=>visible(e) && !defaultFilter(e.innerText));
                const filtered=searchActive || formatActive || checkedFilter || selectedFilter;
                const loading=document.readyState!=='complete' || library.matches('[aria-busy=true], [loading], .is-loading') || Array.from(library.querySelectorAll('[aria-busy=true], [role=progressbar], .is-loading, .loading')).some(visible);
                if(explicitEmpty) {
                  const notice=document.createElement('p');
                  notice.setAttribute('data-kvekk-empty-library','true');
                  notice.textContent=emptyNotice;
                  body+=notice.outerHTML;
                }
                const allEntries=Array.from(library.querySelectorAll('.bookshelf-data-container product-item, .bookshelf-data-container article, .bookshelf-data-container li')).filter(visible);
                const hasItems=allEntries.length>0;
                const loadedItems=allEntries.filter(e=>!e.closest('product-recommendations, .recommendations, .related-products')).some(e=>Array.from(e.querySelectorAll('a[href]')).some(a=>{
                  try { const u=new URL(a.href); return visible(a) && u.protocol==='https:' && !u.username && !u.password && (!u.port || u.port==='443') && ['downpour.com','www.downpour.com'].includes(u.hostname) && /^\/products\/[a-zA-Z0-9-]+\/?$/.test(u.pathname); } catch (_) { return false; }
                }));
                const entries=allEntries.filter(exact);
                if (!window.__kvekkLibrarySettling || window.__kvekkLibrarySettling.root!==library) {
                  if(window.__kvekkLibrarySettling) window.__kvekkLibrarySettling.observer.disconnect();
                  const settling={root:library,lastChange:performance.now()};
                  settling.observer=new MutationObserver(()=>{settling.lastChange=performance.now();});
                  settling.observer.observe(library,{childList:true,subtree:true,characterData:true,attributes:true,attributeFilter:['class','style','hidden','aria-busy']});
                  window.__kvekkLibrarySettling=settling;
                }
                const settled=!loading && performance.now()-window.__kvekkLibrarySettling.lastChange>=5000;
                const drawers=Array.from(document.querySelectorAll('quick-buy-drawer.drawer--library .download-container')).filter(e => visible(e) && exact(e));
                const gesture=window.__kvekkDownloadGesture;
                const active=gesture && Date.now()-gesture.at<15000 ? gesture.element : document.activeElement && document.activeElement.closest('a,button');
                const full = e => e && !e.disabled && e.getAttribute('aria-disabled')!=='true' && /^download(?: title| audiobook| full audiobook)?$/i.test(e.innerText.trim());
                activeExactDownload=full(active) && entries.concat(drawers).some(e => e.contains(active));
                body += '<div class="bookshelf-data-container">'+entries.map(clean).join('')+'</div>';
                html='<div class="shopify-section--my-library" data-kvekk-library-filtered="'+filtered+'" data-kvekk-library-loading="'+loading+'" data-kvekk-library-settled="'+settled+'" data-kvekk-library-has-items="'+hasItems+'" data-kvekk-library-loaded-items="'+loadedItems+'">'+body+'</div>'+drawers.map(e=>'<quick-buy-drawer class="drawer--library">'+clean(e)+'</quick-buy-drawer>').join('');
              }
              const primaryForm=document.querySelector('main .product-form');
              const player=primaryForm && primaryForm.classList.contains('bookshelf-player--active') && !primaryForm.closest('product-recommendations, .product-recommendations, .related-products, quick-buy-drawer') ? primaryForm.querySelector('bookshelf-player') : null;
              if (location.pathname.replace(/\/$/,'')==='/products/'+handle && player && visible(player)) {
                const form=player.closest('.product-form');
                if (form && visible(form)) {
                  const holder=document.createElement('bookshelf-player');
                  holder.setAttribute('data-variant-sku',String(player.variantSKU || player.getAttribute('data-variant-sku') || ''));
                  holder.setAttribute('data-variant-title',String(player.variantTitle || player.getAttribute('data-variant-title') || ''));
                  holder.innerHTML=Array.from(player.children).map(clean).join('');
                  html+='<main><div class="product-form bookshelf-player--active">'+holder.outerHTML+'</div></main>';
                }
              }
              return JSON.stringify({url:location.href, html:html, activeExactDownload:activeExactDownload});
            })()
        """.trimIndent()
    }
}
