"""Regression checks for sourceable cloud setup, without builds or network."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

REPO = Path(__file__).resolve().parents[1]
ENV = REPO / 'scripts/cloud-env.sh'


class CloudSetupTest(unittest.TestCase):
    def test_defaults_idempotence_and_quoted_paths(self):
        with tempfile.TemporaryDirectory(prefix='cloud tools ') as temporary:
            root = Path(temporary)
            (root / 'jdk/bin').mkdir(parents=True)
            java = root / 'jdk/bin/java'
            java.touch()
            java.chmod(0o755)
            (root / 'android-sdk/platforms').mkdir(parents=True)
            (root / 'android-sdk/emulator').mkdir()
            emulator = root / 'android-sdk/emulator/emulator'
            emulator.touch()
            emulator.chmod(0o755)
            (root / '.gradle').mkdir()
            env = dict(os.environ, MYAUDIOBOOKS_TOOL_ROOT=str(root))
            for key in ('JAVA_HOME', 'ANDROID_HOME', 'ANDROID_SDK_ROOT', 'GRADLE_USER_HOME', 'JAVA_TOOL_OPTIONS', 'JDK_JAVA_OPTIONS'):
                env.pop(key, None)
            env['GRADLE_OPTS'] = '-Xmx256m'
            subprocess.run(['sh', '-eu', '-c', '''
. "$1"
first_path=$PATH
first_opts=$GRADLE_OPTS
. "$1"
[ "$PATH" = "$first_path" ]
[ "$GRADLE_OPTS" = "$first_opts" ]
[ "$JAVA_HOME" = "$MYAUDIOBOOKS_TOOL_ROOT/jdk" ]
[ "$ANDROID_HOME" = "$MYAUDIOBOOKS_TOOL_ROOT/android-sdk" ]
[ "$GRADLE_USER_HOME" = "$MYAUDIOBOOKS_TOOL_ROOT/.gradle" ]
case :$PATH: in *:"$ANDROID_HOME/emulator":*) ;; *) exit 1 ;; esac
case $GRADLE_OPTS in -Xmx256m*) ;; *) exit 1 ;; esac
''', 'test', str(ENV)], env=env, check=True)

    def test_device_option_requires_exact_serial_argument(self):
        result = subprocess.run(['sh', str(REPO / 'scripts/setup_cloud.sh'), '--device-serial'], capture_output=True, text=True)
        self.assertEqual(2, result.returncode)
        self.assertIn('needs a serial', result.stderr)

    def test_preserves_valid_overrides_and_truststore(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / 'bin').mkdir()
            (root / 'platforms').mkdir()
            java = root / 'bin/java'
            java.touch()
            java.chmod(0o755)
            env = dict(os.environ, JAVA_HOME=str(root), ANDROID_HOME=str(root),
                       ANDROID_SDK_ROOT='/invalid', GRADLE_USER_HOME=str(root),
                       GRADLE_OPTS='-Xmx512m -Djavax.net.ssl.trustStore=/custom')
            subprocess.run(['sh', '-eu', '-c', '''
expected_java=$JAVA_HOME
expected_gradle=$GRADLE_USER_HOME
expected_opts=$GRADLE_OPTS
. "$1"
[ "$JAVA_HOME" = "$expected_java" ]
[ "$GRADLE_USER_HOME" = "$expected_gradle" ]
[ "$ANDROID_SDK_ROOT" = "$ANDROID_HOME" ]
[ "$GRADLE_OPTS" = "$expected_opts" ]
''', 'test', str(ENV)], env=env, check=True)

    def test_installed_hooks_are_scoped_and_idempotent(self):
        paths = [Path.home() / name for name in ('.profile', '.bashrc')]
        if not all(path.exists() and '# My Audiobooks managed cloud tools' in path.read_text() for path in paths):
            self.skipTest('Optional managed-workspace hooks are not installed')
        before = [path.read_bytes() for path in paths]
        subprocess.run(['sh', str(REPO / 'scripts/setup_cloud.sh'), '--install-shell-hook'],
                       check=True, capture_output=True)
        self.assertEqual(before, [path.read_bytes() for path in paths])
        block = paths[0].read_text().split('# My Audiobooks managed cloud tools\n', 1)[1]
        self.assertEqual(paths[0].read_text().count('# My Audiobooks managed cloud tools'), 1)
        env = dict(os.environ)
        for key in ('JAVA_HOME', 'ANDROID_HOME', 'ANDROID_SDK_ROOT', 'GRADLE_USER_HOME'):
            env.pop(key, None)
        env.pop('MYAUDIOBOOKS_TOOL_ROOT', None)
        for cwd, expected in ((REPO.parent, True), (REPO, True), (Path('/tmp'), False)):
            check = '[ "$JAVA_HOME" = /workspace/jdk ]' if expected else '[ -z "${JAVA_HOME:-}" ]'
            subprocess.run(['sh', '-eu', '-c', block + '\n' + check],
                           cwd=cwd, env=env, check=True)

    def test_default_preflight_never_runs_gradle(self):
        # A minimal project fixture makes an unexpected Gradle call fail visibly.
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            for directory in ('scripts', 'app', 'gradle/wrapper', 'tools/jdk/bin',
                              'tools/android-sdk/platforms/android-36',
                              'tools/android-sdk/platform-tools',
                              'tools/.gradle/wrapper/dists/gradle-8.13-bin/hash/gradle-8.13/bin'):
                (root / directory).mkdir(parents=True)
            for name in ('cloud-env.sh', 'setup_cloud.sh'):
                (root / 'scripts' / name).write_text((REPO / 'scripts' / name).read_text())
            (root / 'app/build.gradle.kts').write_text('compileSdk = 36\n')
            (root / 'gradle/wrapper/gradle-wrapper.properties').write_text('distributionUrl=gradle-8.13-bin.zip\n')
            for name in ('tools/jdk/bin/java', 'tools/android-sdk/platform-tools/adb', 'gradlew'):
                path = root / name
                path.write_text('#!/bin/sh\nexit 97\n')
                path.chmod(0o755)
            (root / 'tools/android-sdk/platforms/android-36/android.jar').touch()
            (root / 'tools/.gradle/wrapper/dists/gradle-8.13-bin/hash/gradle-8.13/bin/gradle').touch()
            env = dict(os.environ, MYAUDIOBOOKS_TOOL_ROOT=str(root / 'tools'))
            for key in ('JAVA_HOME', 'ANDROID_HOME', 'ANDROID_SDK_ROOT', 'GRADLE_USER_HOME'):
                env.pop(key, None)
            result = subprocess.run(['sh', str(root / 'scripts/setup_cloud.sh')], env=env, capture_output=True, text=True)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertIn('have not been checked', result.stdout)


if __name__ == '__main__':
    unittest.main()
