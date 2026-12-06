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
        self.dist = self.root / 'website/dist'
        self.dist.mkdir(parents=True)
        (self.dist / 'index.html').write_text('<html>fixture</html>')
        self.defaults = {'website': {'url': 'https://site.example', 'dist': 'website/dist'}, 'publicRepository': 'owner/releases'}
        self.version = '2026.11.14.1'
        self.download = 'https://github.com/owner/releases/releases/download/v2026.11.14.1/Kvekk-v2026.11.14.1.apk'
        self.calls = []

    def fetch(self, url, method='GET'):
        self.calls.append((url, method))
        path = url.removeprefix('https://site.example')
        if path == '/api/download':
            self.assertEqual(method, 'HEAD')
            return 302, {'Location': self.download}, b''
        return (200 if path in ['/', '/about', '/privacy', '/index.md'] else 404), {}, (self.dist / 'index.html').read_bytes()

    def capture(self, url, version, screenshot):
        self.assertEqual(url, 'https://site.example')
        self.assertEqual(version, self.version)
        screenshot.write_bytes(b'fixture image' * 20)
        return {'visibleVersion': version, 'jsonLdVersion': version}

    def run_verify(self, **kwargs):
        with patch.object(site, 'ROOT', self.root):
            return site.verify(self.defaults, self.dist, self.version, self.root / 'evidence', fetch=kwargs.get('fetch', self.fetch), capture=kwargs.get('capture', self.capture))

    def test_success_identity_and_no_download_get(self):
        report = self.run_verify()
        self.assertTrue(report['passed'])
        self.assertEqual(report['download']['location'], self.download)
        self.assertIn(('https://site.example/api/download', 'HEAD'), self.calls)
        self.assertEqual(len(self.calls), 9)

    def test_homepage_hash_failure_records_failed_evidence(self):
        def changed(url, method='GET'):
            status, headers, body = self.fetch(url, method)
            return status, headers, b'changed' if url.endswith('/') else body
        with self.assertRaisesRegex(ValueError, 'differs'):
            self.run_verify(fetch=changed)
        self.assertFalse(json.loads((self.root / 'evidence/website-verification.json').read_text())['passed'])

    def test_wrong_redirect_and_route_fail(self):
        for target in ['/api/download', '/.env']:
            with self.subTest(target=target):
                def bad(url, method='GET'):
                    status, headers, body = self.fetch(url, method)
                    return (200, {}, body) if url.endswith(target) else (status, headers, body)
                with self.assertRaises(ValueError):
                    self.run_verify(fetch=bad)

    def test_wrong_dist_and_noncanonical_origins(self):
        with patch.object(site, 'ROOT', self.root):
            with self.assertRaisesRegex(ValueError, 'dist'):
                site.identity(self.defaults, self.root, self.version)
            for url in ['http://site.example', 'https://site.example/path', 'https://user:password@site.example', 'https://site.example?x=1']:
                self.defaults['website']['url'] = url
                with self.assertRaisesRegex(ValueError, 'HTTPS'):
                    site.identity(self.defaults, self.dist, self.version)

    def test_browser_failure_and_missing_screenshot_fail(self):
        def broken(*args):
            raise ValueError('JSON-LD release version differs.')
        with self.assertRaisesRegex(ValueError, 'JSON-LD'):
            self.run_verify(capture=broken)
        with self.assertRaisesRegex(ValueError, 'screenshot'):
            self.run_verify(capture=lambda *args: {})


if __name__ == '__main__':
    unittest.main()
