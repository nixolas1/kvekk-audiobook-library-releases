// Activate only after the public repository and signed APK are verified.
export const release: { version: string; apkUrl: string; releaseUrl: string; sourceUrl: string } | null = {
  version: "2026.12.06",
  apkUrl: "https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/download/v2026.12.06/Kvekk-v2026.12.06.apk",
  releaseUrl: "https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/tag/v2026.12.06",
  sourceUrl: "https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/download/v2026.12.06/FFmpegKit-6.0.4-kvekk-audio-corresponding-source.tar.gz"
};
export const community: { url: string; label: string } | null = { url: 'https://github.com/nixolas1/kvekk-audiobook-library-releases', label: 'Community' };
export const feedbackUrl: string | null = 'https://github.com/nixolas1/kvekk-audiobook-library-releases/issues/new/choose';

export const pluginGuideUrl: string | null = 'https://github.com/nixolas1/kvekk-audiobook-library-releases/blob/main/docs/plugins.md';
