# Kvekk for iPhone · SideStore setup

Canonical page: [https://kvekk.no/ios/](https://kvekk.no/ios/)

# Kvekk for iPhone

Requires iOS 26 or later and SideStore.

Plan on about 45 minutes for the first setup. After that, refreshing takes a few minutes a week.

Kvekk is available as an IPA for SideStore. It isn’t listed on the App Store.

[Download IPA](https://github.com/nixolas1/kvekk-audiobook-library-releases/releases/download/ios-v0.7.0/Kvekk-iOS-0.7.0-27.ipa)  [Add to SideStore](sidestore://source?url=https%3A%2F%2Fkvekk.no%2Fios%2Fsource.json)

Kvekk 0.7.0 (build 27) · 22.0 MB

### Release notes and file details

Kvekk 0.7.0 (27) for iPhone Import audiobooks from Files, browse your library, listen by chapter and customize your frog. Requires iOS 26 or later. Open the IPA in SideStore to sign and install it. Back up your library first. Keep the same Apple Account and app ID when updating. Tested on iPhone simulators. Physical devices and live service accounts are still unverified. CarPlay requires separate Apple approval. The source ZIP includes the app code, FFmpeg source, third-party notices and instructions for rebuilding and relinking. Android users should use the Android release. This release contains no APK. Kvekk source and relinking instructions https://github.com/nixolas1/kvekk-audiobook-library-releases/tree/a8f7a525979dd57fa57b91a05adc9d25fef03406 Unmodified FFmpeg source https://github.com/FFmpeg/FFmpeg/archive/946fcce07b6dcd0331c8cc609192aeff5e1924f8.tar.gz

SHA-256 54f927076b3224507c6fe386172e1efeef963f3bfb327fe6d549d23258c576eb

SideStore source
[https://kvekk.no/ios/source.json](https://kvekk.no/ios/source.json)

[Already have SideStore? Skip to installation](https://kvekk.no/ios/#install)

## Set up SideStore

About 30–45 minutes the first time

You’ll need Wi-Fi, an Apple Account, a computer and a USB cable for the first setup.

Follow [SideStore’s prerequisites](https://docs.sidestore.io/docs/installation/prerequisites)  to get iloader on your computer and LocalDevVPN on your iPhone.

Use the [official installation guide](https://docs.sidestore.io/docs/installation/install)  to install SideStore, trust your developer profile and enable Developer Mode. Connect LocalDevVPN, then refresh SideStore once in My Apps.

Only sign in through iloader and SideStore. Kvekk never needs your Apple Account password or pairing file.

## Install Kvekk

About 5 minutes

With SideStore installed, tap Add to SideStore, review the source and install Kvekk from it. Or use the IPA directly.

Save the Kvekk .ipa in Files on your iPhone. You can transfer it from a computer with AirDrop or iCloud Drive.

On Wi-Fi with LocalDevVPN connected, open SideStore, go to My Apps and tap +. Choose Files if prompted, select the IPA and let SideStore sign and install it.

## Keep it running

About 2 minutes a week

With a free Apple Account, apps expire after seven days. In My Apps, check the days left for both Kvekk and SideStore. Connect to Wi-Fi and LocalDevVPN and tap each countdown to refresh before it reaches zero.

Refreshing renews the signature. To update Kvekk, install the newer version with the same account and app ID. Keep the existing app and back up your library first.

### What changes when I use SideStore?

A free Apple Account allows three active apps, including SideStore. See the [SideStore FAQ](https://docs.sidestore.io/docs/faq)  for limits and help.

SideStore signs Kvekk for your account and may change its app ID. If iOS can’t schedule transfers or weekly backups, keep Kvekk open to finish them.

CarPlay requires Apple’s approval and a matching provisioning profile. Installing this IPA doesn’t grant CarPlay access.
