# Google Cast dynamic binary

This package uses Google's unchanged 4.8.6 dynamic XCFramework, fetched from the official SDK URL and verified against the checksum in Google's 4.8.6 Package.swift. The embedded framework retains its resource bundle and PrivacyInfo.xcprivacy. Notices are included in the app's GoogleCast-LICENSES.txt.

The official dynamic framework contains Objective-C definitions for GTMSessionFetcher and GTMSessionFetcherService. The upstream Swift package additionally links the separate GTMSessionFetcher product into the executable, producing duplicate-class warnings at launch. This wrapper omits that redundant module and exports only the same verified framework. It does not modify SDK code or suppress runtime diagnostics.
