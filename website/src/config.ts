// Static release pointers. `releases/latest/download/...` resolves to the newest
// public release, so the website never needs a redeploy when the app updates.
export const release: { apkUrl: string; releaseUrl: string; sourceUrl: string } = {
  apkUrl: "https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/latest/download/Kvekk-latest.apk",
  releaseUrl: "https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/latest",
  sourceUrl: "https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/latest/download/FFmpegKit-6.0.4-kvekk-audio-corresponding-source.tar.gz"
};
export const community: { url: string; label: string } | null = { url: 'https://github.com/nixolas1/kvekk-audiobook-library-releases', label: 'Community' };
export const feedbackUrl: string | null = 'https://github.com/nixolas1/kvekk-audiobook-library-releases/issues/new/choose';

export const pluginGuideUrl: string | null = 'https://github.com/nixolas1/kvekk-audiobook-library-releases/blob/main/marketplace/docs/creating-addons.md';
