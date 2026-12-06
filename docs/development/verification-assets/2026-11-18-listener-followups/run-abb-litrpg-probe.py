#!/usr/bin/env python3
"""Rerun constructed metadata cases against an existing shared-core JVM compilation; no Gradle/network."""
import os
from pathlib import Path
import subprocess
import tempfile

here = Path(__file__).resolve().parent
root = here.parents[3]
cache = Path(os.environ.get('GRADLE_USER_HOME', '/workspace/.gradle')) / 'caches/modules-2/files-2.1'
jdk = Path(os.environ.get('JAVA_HOME', '/workspace/jdk')) / 'bin'
classpath = str(root / 'shared-core/build/classes/kotlin/jvm/main') + ':' + ':'.join(
    str(jar) for module in ['org.jetbrains.kotlin/kotlin-stdlib', 'org.jetbrains.kotlinx/kotlinx-serialization-core-jvm']
    for jar in (cache / module).glob('**/*.jar'))
with tempfile.TemporaryDirectory(prefix='abb-litrpg-') as target:
    subprocess.run([str(jdk / 'javac'), '-cp', classpath, '-d', target, str(here / 'AbbLitrpgProbe.java')], check=True)
    result = subprocess.run([str(jdk / 'java'), '-cp', target + ':' + classpath, 'AbbLitrpgProbe', str(here / 'abb-litrpg-constructed-input.tsv')], check=True, capture_output=True, text=True)
    print(result.stdout, end='')
