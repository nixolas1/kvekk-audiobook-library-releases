import { expect, test } from 'bun:test';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { readIOSRelease } from './ios-release';

function fixture() {
  return {
    name: 'Kvekk', identifier: 'no.kvekk.sidestore', sourceURL: 'https://kvekk.no/ios/source.json',
    apps: [{
      name: 'Kvekk', developerName: 'Nixo', iconURL: 'https://kvekk.no/ios/kvekk.png',
      bundleIdentifier: 'app.mybooks.ios', localizedDescription: 'An audiobook library.',
      appPermissions: { entitlements: [], privacy: { NSLocalNetworkUsageDescription: 'Find Cast devices.' } },
      versions: [{
        version: '1.2.3', minOSVersion: '26.0', size: 1234, sha256: 'c'.repeat(64),
        date: '2025-01-01T12:00:00Z', localizedDescription: 'Resume your current chapter.',
        downloadURL: 'https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/download/ios-v1.2.3/Kvekk-iOS-1.2.3-41.ipa',
      }],
    }],
  };
}

function read(source?: unknown) {
  const directory = mkdtempSync(join(tmpdir(), 'kvekk-source-'));
  const path = join(directory, 'source.json');
  try {
    if (source !== undefined) writeFileSync(path, JSON.stringify(source));
    return readIOSRelease(path);
  } finally {
    rmSync(directory, { recursive: true, force: true });
  }
}

test('a missing feed keeps download and source actions out of the guide', () => {
  expect(read()).toBeNull();
  expect(() => read({})).toThrow();
});

test('the file, checksum and add-source link come from one pinned iPhone release', () => {
  const data = fixture();
  const result = read(data);
  expect(result?.build).toBe('41');
  expect(result?.downloadURL).toBe(data.apps[0].versions[0].downloadURL);
  expect(result?.sha256).toBe('c'.repeat(64));
  expect(result?.addURL).toBe('sidestore://source?url=https%3A%2F%2Fkvekk.no%2Fios%2Fsource.json');
});

test('untrusted links, drafts, non-iPhone and notarized fields fail the build', () => {
  const data = fixture();
  const app = data.apps[0];
  const item = app.versions[0];
  for (const change of [
    { downloadURL: item.downloadURL.replace('github.com', 'github.example') },
    { downloadURL: item.downloadURL + '?token=test' }, { downloadURL: item.downloadURL.replace('ios-v1', 'ios-v2') },
    { size: 0 }, { sha256: 'abc' }, { date: '2099-01-01T00:00:00Z' }, { localizedDescription: '' },
    { localizedDescription: 'é'.repeat(2049) },
    { version: '1.2.3-beta' }, { minOSVersion: '16.0' }, { buildVersion: '41' }, { draft: true },
  ]) {
    expect(() => read({ ...data, apps: [{ ...app, versions: [{ ...item, ...change }] }] })).toThrow();
  }
  for (const change of [{ marketplaceID: '99' }, { bundleIdentifier: 'other' }, { appPermissions: {} }]) {
    expect(() => read({ ...data, apps: [{ ...app, ...change }] })).toThrow();
  }
  expect(() => read({ ...data, sourceURL: 'https://other.example/source.json' })).toThrow();
});
