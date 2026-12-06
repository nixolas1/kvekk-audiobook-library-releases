// Static release pointers. `/api/download` resolves the newest APK from the
// latest public release manifest, and `sourceUrl` points at the immutable
// corresponding-source archive so releases do not need to re-upload it.
export const release: { apkUrl: string; releaseUrl: string; sourceUrl: string } = {
  apkUrl: "/api/download",
  releaseUrl: "https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/latest",
  sourceUrl: "https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/download/v2026.12.06.2/FFmpegKit-6.0.4-kvekk-audio-corresponding-source.tar.gz"
};
export const community: { url: string; label: string } | null = { url: 'https://github.com/nixolas1/kvekk-audiobook-library-releases', label: 'Community' };
export const feedbackUrl: string | null = 'https://github.com/nixolas1/kvekk-audiobook-library-releases/issues/new/choose';

export const pluginGuideUrl: string | null = 'https://github.com/nixolas1/kvekk-audiobook-library-releases/blob/main/marketplace/docs/creating-addons.md';
