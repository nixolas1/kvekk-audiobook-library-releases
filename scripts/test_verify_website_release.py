import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch
import verify_website_release as site


class WebsiteVerificationTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.defaults = {'website': {'url': 'https://site.example'}, 'publicRepository': 'owner/releases'}
        self.download = 'https://github.com/owner/releases/releases/download/v2026.12.06.2/Kvekk-v2026.12.06.2.apk'
        self.calls = []

    def fetch(self, url, method='GET', follow_redirects=False):
        self.calls.append((url, method, follow_redirects))
        path = url.removeprefix('https://site.example')
        if url == self.download:
            self.assertTrue(follow_redirects)
            return 200, {}, b''
        if path == '/api/download':
            self.assertEqual(method, 'HEAD')
            return 302, {'Location': self.download}, b''
        return (200 if path in ['/', '/about', '/privacy', '/index.md'] else 404), {}, b'<html>site</html>'

    def capture(self, url, screenshot):
        self.assertEqual(url, 'https://site.example')
        screenshot.write_bytes(b'fixture image' * 20)
        return {'url': url}

    def run_verify(self, **kwargs):
        with patch.object(site, 'ROOT', self.root):
            return site.verify(self.defaults, self.root / 'evidence', fetch=kwargs.get('fetch', self.fetch), capture=kwargs.get('capture', self.capture))

    def test_success_routes_and_stable_download_without_download_get(self):
        report = self.run_verify()
        self.assertTrue(report['passed'])
        self.assertEqual(report['download']['location'], self.download)
        self.assertEqual(report['download']['assetStatus'], 200)
        self.assertIn(('https://site.example/api/download', 'HEAD', False), self.calls)
        self.assertIn((self.download, 'HEAD', True), self.calls)
        self.assertFalse(any('GET' == m and '/api/download' in u for u, m, _ in self.calls))

    def test_failure_records_failed_evidence_without_version_or_dist(self):
        def broken(url, method='GET', follow_redirects=False):
            status, headers, body = self.fetch(url, method, follow_redirects)
            return (404, {}, body) if url.endswith('/about') else (status, headers, body)
        with self.assertRaisesRegex(ValueError, '/about'):
            self.run_verify(fetch=broken)
        report = json.loads((self.root / 'evidence/website-verification.json').read_text())
        self.assertFalse(report['passed'])
        self.assertNotIn('version', report)
        self.assertNotIn('dist', report)

    def test_wrong_redirect_and_route_fail(self):
        for target in ['/api/download', '/.env']:
            with self.subTest(target=target):
                def bad(url, method='GET', follow_redirects=False):
                    status, headers, body = self.fetch(url, method, follow_redirects)
                    return (200, {}, body) if url.endswith(target) else (status, headers, body)
                with self.assertRaises(ValueError):
                    self.run_verify(fetch=bad)

    def test_noncanonical_origins_rejected(self):
        for url in ['http://site.example', 'https://site.example/path', 'https://user:password@site.example', 'https://site.example?x=1']:
            self.defaults['website']['url'] = url
            with self.assertRaisesRegex(ValueError, 'HTTPS'):
                site.identity(self.defaults)

    def test_browser_failure_and_missing_screenshot_fail(self):
        def broken(url, screenshot):
            raise ValueError('Browser verification failed: crashed.')
        with self.assertRaisesRegex(ValueError, 'crashed'):
            self.run_verify(capture=broken)
        with self.assertRaisesRegex(ValueError, 'screenshot'):
            self.run_verify(capture=lambda url, screenshot: {})


if __name__ == '__main__':
    unittest.main()
