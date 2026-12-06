#!/usr/bin/env python3
"""Read-only production website checks. Never follows the download endpoint."""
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


def request(url, method='GET'):
    opener = urllib.request.build_opener(NoRedirect)
    req = urllib.request.Request(url, method=method, headers={'User-Agent': 'Kvekk-release-verifier', 'Cache-Control': 'no-cache'})
    try:
        response = opener.open(req, timeout=25)
    except urllib.error.HTTPError as error:
        response = error
    with response:
        return response.status, dict(response.headers.items()), response.read()


def identity(defaults, dist, version):
    url = defaults['website']['url']
    parsed = urlsplit(url)
    if parsed.scheme != 'https' or not parsed.hostname or parsed.username or parsed.password or parsed.port or parsed.path not in ('', '/') or parsed.query or parsed.fragment:
        raise ValueError('Website target must be a canonical HTTPS origin.')
    if not re.fullmatch(r'\d{4}\.\d{2}\.\d{2}(?:\.\d+)?', version):
        raise ValueError('Invalid release version.')
    expected_dist = (ROOT / defaults['website']['dist']).resolve()
    if Path(dist).resolve() != expected_dist:
        raise ValueError('Prepared dist must match the saved deployment defaults.')
    if not (expected_dist / 'index.html').is_file():
        raise ValueError('Prepared dist/index.html is missing.')
    repo = defaults['publicRepository']
    if not re.fullmatch(r'[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+', repo):
        raise ValueError('Invalid public repository.')
    return url.rstrip('/'), f'https://github.com/{repo}/releases/download/v{version}/Kvekk-v{version}.apk'


def verify_http(url, dist, version, download, fetch=request):
    routes = {}
    homepage = None
    for path, expected in [('/', 200), ('/about', 200), ('/privacy', 200), ('/index.md', 200), ('/backend/backend.test.mjs', 404), ('/package.json', 404), ('/.env.local', 404), ('/.env', 404)]:
        status, _, body = fetch(url + path)
        routes[path] = status
        if status != expected:
            raise ValueError(f'{path}: expected HTTP {expected}, received {status}')
        if path == '/':
            homepage = body
    digest = hashlib.sha256(homepage).hexdigest()
    if digest != hashlib.sha256((Path(dist) / 'index.html').read_bytes()).hexdigest():
        raise ValueError('Live homepage differs from prepared dist/index.html.')
    status, headers, _ = fetch(url + '/api/download', method='HEAD')
    location = next((v for k, v in headers.items() if k.lower() == 'location'), None)
    if status != 302 or location != download:
        raise ValueError('HEAD /api/download does not redirect to the exact immutable APK.')
    return {'homepageSha256': digest, 'routes': routes, 'download': {'method': 'HEAD', 'status': status, 'location': location}}


def browser_check(url=None, version=None, screenshot=None):
    args = ['node', str(ROOT / 'scripts/verify_website_release.mjs')]
    if url:
        args += [url, version, str(screenshot)]
    result = subprocess.run(args, capture_output=True, text=True, timeout=90)
    if result.returncode:
        # Browser exceptions can contain remote text. Keep logs private and output bounded.
        raise ValueError('Browser verification failed: ' + result.stderr[-1200:])
    return json.loads(result.stdout)


def verify(defaults, dist, version, output, fetch=request, capture=browser_check):
    url, download = identity(defaults, dist, version)
    output = Path(output)
    output.mkdir(parents=True, exist_ok=True)
    screenshot = output / 'website-production.png'
    screenshot.unlink(missing_ok=True)
    report = {'url': url, 'version': version, 'dist': str(Path(dist).resolve()), 'passed': False}
    try:
        report.update(verify_http(url, dist, version, download, fetch))
        report['browser'] = capture(url, version, screenshot)
        if not screenshot.is_file() or screenshot.stat().st_size < 100:
            raise ValueError('Browser did not produce a screenshot.')
        report['screenshot'] = str(screenshot.resolve())
        report['passed'] = True
    except Exception as error:
        report['error'] = str(error)
        raise
    finally:
        (output / 'website-verification.json').write_text(json.dumps(report, indent=2) + '\n')
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--defaults', type=Path, default=DEFAULTS)
    parser.add_argument('--dist', type=Path)
    parser.add_argument('--version')
    parser.add_argument('--output', type=Path)
    parser.add_argument('--preflight', action='store_true')
    args = parser.parse_args()
    if args.preflight:
        print(json.dumps(browser_check()))
        return
    if not all((args.dist, args.version, args.output)):
        parser.error('--dist, --version and --output are required unless --preflight is used')
    verify(json.loads(args.defaults.read_text()), args.dist, args.version, args.output)
    print(f'Website verified; evidence: {args.output / "website-verification.json"}')


if __name__ == '__main__':
    try:
        main()
    except (ValueError, OSError, subprocess.SubprocessError) as error:
        print(str(error), file=sys.stderr)
        sys.exit(1)
