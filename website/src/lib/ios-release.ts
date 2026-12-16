import { readFileSync } from 'node:fs';
import { z } from 'astro/zod';
import { community } from '../config';

// This one reviewed public file drives both the web controls and the iOS notice.
// No placeholder feed or network lookup is needed to build the pending page.
const sourceURL = 'https://kvekk.no/ios/source.json';
const release = z.object({
  version: z.string().regex(/^(?:0|[1-9]\d*)(?:\.(?:0|[1-9]\d*)){2}$/),
  minOSVersion: z.literal('26.0'),
  size: z.number().int().positive().safe(),
  sha256: z.string().regex(/^[0-9a-f]{64}$/),
  date: z.string().datetime().refine(date => Date.parse(date) <= Date.now()),
  localizedDescription: z.string().trim().min(1).refine(notes => Buffer.byteLength(notes) <= 4096),
  downloadURL: z.string().url(),
}).strict();
const source = z.object({
  name: z.literal('Kvekk'),
  identifier: z.literal('no.kvekk.sidestore'),
  sourceURL: z.literal(sourceURL),
  apps: z.tuple([z.object({
    name: z.literal('Kvekk'),
    developerName: z.literal('Nixo'),
    iconURL: z.literal('https://kvekk.no/ios/kvekk.png'),
    bundleIdentifier: z.literal('app.mybooks.ios'),
    localizedDescription: z.string().min(1),
    appPermissions: z.object({
      entitlements: z.tuple([]),
      privacy: z.object({ NSLocalNetworkUsageDescription: z.string().trim().min(1) }).catchall(z.string().min(1)),
    }).strict(),
    versions: z.tuple([release]),
  }).strict()]),
}).strict();

export function readIOSRelease(file = 'public/ios/source.json') {
  let content: Buffer;
  try {
    content = readFileSync(file);
  } catch (error) {
    if ((error as NodeJS.ErrnoException).code === 'ENOENT') return null;
    throw error;
  }
  if (content.length > 65536) throw new Error('Oversized SideStore source');
  const item = source.parse(JSON.parse(content.toString('utf8'))).apps[0].versions[0];
  const prefix = `${community?.url}/releases/download/ios-v${item.version}/Kvekk-iOS-${item.version}-`;
  const build = /^([1-9]\d*)\.ipa$/.exec(item.downloadURL.slice(prefix.length))?.[1];
  if (!item.downloadURL.startsWith(prefix) || !build) throw new Error('Unexpected Kvekk iOS asset');
  return { ...item, build, sourceURL, addURL: `sidestore://source?url=${encodeURIComponent(sourceURL)}` };
}
