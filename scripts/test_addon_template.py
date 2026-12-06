import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

TEMPLATE = Path(__file__).resolve().parents[1] / 'marketplace/templates/community-source'

class AddonTemplateTests(unittest.TestCase):
    def run_checker(self, root, *args):
        return subprocess.run([sys.executable, '-I', str(TEMPLATE / 'check_addon.py'), '--root', str(root), *args], capture_output=True, text=True)

    def test_template_valid_but_not_publishable_until_placeholders_replaced(self):
        self.assertEqual(0, self.run_checker(TEMPLATE).returncode)
        result = self.run_checker(TEMPLATE, '--strict')
        self.assertNotEqual(0, result.returncode)
        self.assertIn('placeholder', result.stdout)

    def test_fixture_fallback_paths_are_alternatives(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp) / 'addon'
            shutil.copytree(TEMPLATE, root)
            path = root / 'plugins/replace-me.source.json'
            package = json.loads(path.read_text())
            package['search']['fields']['title'] = ['missing', 'title']
            path.write_text(json.dumps(package))
            result = self.run_checker(root, '--write-sha')
            self.assertEqual(0, result.returncode, result.stdout + result.stderr)

    def test_invalid_auth_and_undeclared_host_fail(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp) / 'addon'
            shutil.copytree(TEMPLATE, root)
            path = root / 'plugins/replace-me.source.json'
            package = json.loads(path.read_text())
            package['authentication']['type'] = 'bearer'
            package['search']['url'] = 'https://other.example.org/search?q={query}'
            path.write_text(json.dumps(package))
            result = self.run_checker(root, '--write-sha')
            self.assertNotEqual(0, result.returncode)
            self.assertIn('authentication must be none', result.stdout)
            self.assertIn('not in domains', result.stdout)
