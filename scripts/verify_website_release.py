#!/usr/bin/env python3
"""Read-only production website checks. Never follows the download endpoint.

The website is version-independent: it links the stable
`releases/latest/download/Kvekk-latest.apk` alias, so these checks never take
an app version and never compare against a locally built dist.
"""
import argparse
import hashlib
import json
import re
import subprocess
import sys
import urllib.error
import urllib.request
from pathlib import Path
from urllib.parse import urlsplit

ROOT = Path(__file__).resolve().parents[1]
DEFAULTS = ROOT / 'scripts/deploy-defaults.json'


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def request(url, method='GET', follow_redirects=False):
    opener = urllib.request.build_opener() if follow_redirects else urllib.request.build_opener(NoRedirect)
    req = urllib.request.Request(url, method=method, headers={'User-Agent': 'Kvekk-release-verifier', 'Cache-Control': 'no-cache'})
    try:
        response = opener.open(req, timeout=25)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        return response.status, dict(response.headers.items()), response.read()


def identity(defaults):
    url = defaults['website']['url']
    parsed = urlsplit(url)
    if parsed.scheme != 'https' or not parsed.hostname or parsed.username or parsed.password or parsed.port or parsed.path not in ('', '/') or parsed.query or parsed.fragment:
        raise ValueError('Website target must be a canonical HTTPS origin.')
    repo = defaults['publicRepository']
    if not re.fullmatch(r'[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+', repo):
        raise ValueError('Invalid public repository.')
    download_prefix = f'https://github.com/{repo}/releases/download/'
    return url.rstrip('/'), download_prefix


def verify_http(url, download_prefix, fetch=request):
    routes = {}
    homepage = None
    for path, expected in [('/', 200), ('/about', 200), ('/privacy', 200), ('/index.md', 200), ('/backend/backend.test.mjs', 404), ('/package.json', 404), ('/.env.local', 404), ('/.env', 404)]:
        status, _, body = fetch(url + path)
        routes[path] = status
        if status != expected:
            raise ValueError(f'{path}: expected HTTP {expected}, received {status}')
        if path == '/':
            homepage = body
    status, headers, _ = fetch(url + '/api/download', method='HEAD')
    location = next((v for k, v in headers.items() if k.lower() == 'location'), None)
    if status != 302 or not location or not location.startswith(download_prefix) or not location.endswith('.apk'):
        raise ValueError(f'HEAD /api/download did not redirect to a public release APK (got {status}, {location!r}).')
    asset_status, _, _ = fetch(location, method='HEAD', follow_redirects=True)
    if asset_status != 200:
        raise ValueError(f'The download APK URL {location} resolved to HTTP {asset_status}; expected HTTP 200.')
    return {'homepageSha256': hashlib.sha256(homepage).hexdigest(), 'routes': routes,
            'download': {'method': 'HEAD', 'status': status, 'location': location, 'assetStatus': asset_status}}


def browser_check(url=None, screenshot=None):
    args = ['node', str(ROOT / 'scripts/verify_website_release.mjs')]
    if url:
        args.append(url)
        if screenshot is not None:
            args.append(str(screenshot))
    result = subprocess.run(args, capture_output=True, text=True, timeout=90)
    if result.returncode:
        # Browser exceptions can contain remote text. Keep logs private and output bounded.
        raise ValueError('Browser verification failed: ' + result.stderr[-1200:])
    return json.loads(result.stdout)


def verify(defaults, output=None, fetch=request, capture=browser_check):
    url, download = identity(defaults)
    output = Path(output) if output else None
    report = {'url': url, 'download': download, 'passed': False}
    screenshot = None
    if output is not None:
        output.mkdir(parents=True, exist_ok=True)
        screenshot = output / 'website-production.png'
        screenshot.unlink(missing_ok=True)
    try:
        report.update(verify_http(url, download, fetch))
        report['browser'] = capture(url, screenshot)
        if screenshot is not None:
            if not screenshot.is_file() or screenshot.stat().st_size < 100:
                raise ValueError('Browser did not produce a screenshot.')
            report['screenshot'] = str(screenshot.resolve())
        report['passed'] = True
    except Exception as error:
        report['error'] = str(error)
        raise
    finally:
        if output is not None:
            (output / 'website-verification.json').write_text(json.dumps(report, indent=2) + '\n')
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--defaults', type=Path, default=DEFAULTS)
    parser.add_argument('--output', type=Path)
    parser.add_argument('--preflight', action='store_true')
    args = parser.parse_args()
    if args.preflight:
        print(json.dumps(browser_check()))
        return
    verify(json.loads(args.defaults.read_text()), args.output)
    evidence = f'; evidence: {args.output / "website-verification.json"}' if args.output else ''
    print(f'Website verified{evidence}')


if __name__ == '__main__':
    try:
        main()
    except (ValueError, OSError, subprocess.SubprocessError) as error:
        print(str(error), file=sys.stderr)
        sys.exit(1)
