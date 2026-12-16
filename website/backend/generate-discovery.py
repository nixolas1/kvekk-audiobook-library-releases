#!/usr/bin/env python3
"""Generate plain Markdown mirrors from the final rendered HTML, without network access."""
from html.parser import HTMLParser
from pathlib import Path
from urllib.parse import urljoin, urlparse
import re

ROOT = Path(__file__).resolve().parents[1]
SITE = 'https://kvekk.no'
PAGES = [('index', '/', 'index.html'), ('ios', '/ios/', 'ios/index.html'), ('about', '/about/', 'about/index.html'), ('privacy', '/privacy/', 'privacy/index.html'), ('play-privacy', '/play-privacy/', 'play-privacy/index.html')]
VOID = {'area', 'base', 'br', 'col', 'embed', 'hr', 'img', 'input', 'link', 'meta', 'param', 'source', 'track', 'wbr'}
IGNORE = {'script', 'style', 'svg', 'dialog', 'canvas', 'noscript'}

class Markdown(HTMLParser):
    def __init__(self, canonical):
        super().__init__(convert_charrefs=True)
        self.canonical, self.parts, self.frames = canonical, [], []
        self.in_main = self.in_title = False
        self.title = ''

    def emit(self, text):
        self.parts.append(text)

    def handle_starttag(self, tag, attrs):
        a = dict(attrs)
        if tag == 'title':
            self.in_title = True
        if tag == 'main':
            self.in_main = True
        if not self.in_main:
            return
        ignored = bool(self.frames and self.frames[-1][1]) or tag in IGNORE or 'hidden' in a or a.get('aria-hidden') == 'true'
        href = None
        if not ignored:
            if tag in {'p', 'section', 'figure', 'figcaption', 'ul', 'ol', 'details'}:
                self.emit('\n\n')
            elif re.fullmatch(r'h[1-6]', tag):
                self.emit('\n\n' + '#' * int(tag[1]) + ' ')
            elif tag == 'summary':
                self.emit('\n\n### ')
            elif tag == 'span' and a.get('class') == 'disclosure-hint':
                self.emit('\n\n')
            elif tag == 'li':
                self.emit('\n- ')
            elif tag == 'br':
                self.emit('\n')
            elif tag == 'a' and a.get('href'):
                candidate = urljoin(self.canonical, a['href'])
                if urlparse(candidate).scheme in {'https', 'obtainium', 'sidestore'}:
                    href = candidate
                    self.emit('[')
            elif tag == 'img' and a.get('alt') and a.get('src'):
                source = a['srcset'].split(',')[-1].strip().split()[0] if a.get('srcset') else a['src']
                self.emit('\n\n![' + a['alt'] + '](' + urljoin(self.canonical, source) + ')\n\n')
        if tag not in VOID:
            self.frames.append((tag, ignored, href))

    def handle_endtag(self, tag):
        if tag == 'title':
            self.in_title = False
        if not self.in_main:
            return
        matches = [i for i, frame in enumerate(self.frames) if frame[0] == tag]
        if matches:
            frame = self.frames[matches[-1]]
            del self.frames[matches[-1]:]
            if not frame[1]:
                if tag == 'a' and frame[2]:
                    self.emit('](' + frame[2] + ') ')
                elif tag in {'p', 'section', 'figure', 'figcaption', 'li', 'summary'} or re.fullmatch(r'h[1-6]', tag):
                    self.emit('\n\n')
        if tag == 'main':
            self.in_main = False

    def handle_data(self, text):
        if self.in_title:
            self.title += text
        if self.in_main and not (self.frames and self.frames[-1][1]):
            self.emit(re.sub(r'\s+', ' ', text))

    def render(self):
        content = ''.join(self.parts)
        content = re.sub(r' *\n *', '\n', content)
        content = re.sub(r'\n{3,}', '\n\n', content).strip()
        # A list item that starts with a heading already has a block marker.
        content = re.sub(r'(?m)^-\n\n(?=#{1,6} )', '', content)
        return f'# {self.title.strip()}\n\nCanonical page: [{self.canonical}]({self.canonical})\n\n{content}\n'


def generate():
    for name, path, source in PAGES:
        html = ROOT / 'dist' / source
        parser = Markdown(SITE + path)
        parser.feed(html.read_text())
        markdown = parser.render()
        if not parser.title or len(markdown) < 200:
            raise ValueError(f'Missing rendered content: {source}')
        for target in [ROOT / 'public' / f'{name}.md', ROOT / 'dist' / f'{name}.md']:
            target.write_text(markdown)
    homepage = (ROOT / 'dist/index.html').read_text()
    for name, title in [('features', 'Kvekk Android features'), ('faq', 'Kvekk frequently asked questions')]:
        section = re.search(r'<section\b[^>]*\bid="' + name + r'"[^>]*>.*?</section>', homepage, re.S)
        if not section:
            raise ValueError(f'Missing homepage section: {name}')
        parser = Markdown(SITE + '/#' + name)
        parser.feed(f'<title>{title}</title><main>{section.group()}</main>')
        for directory in ['public', 'dist']:
            (ROOT / directory / f'{name}.md').write_text(parser.render())
    full = '\n\n'.join((ROOT / 'public' / f'{name}.md').read_text() for name, _, _ in PAGES)
    for directory in ['public', 'dist']:
        (ROOT / directory / 'llms-full.txt').write_text(full)
    print('Generated page and section Markdown mirrors plus llms-full.txt from rendered HTML.')

if __name__ == '__main__':
    generate()
