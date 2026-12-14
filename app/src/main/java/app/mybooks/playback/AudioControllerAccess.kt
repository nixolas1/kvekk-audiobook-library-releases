package app.mybooks.playback

/** Caller UID comes from Media3; driving trust must come from DrivingHostTrust, never hints. */
internal class AudioControllerAccess(
    callerUid: Int,
    appUid: Int,
    platformTrusted: Boolean,
    verifiedDrivingHost: Boolean,
    callerPackage: String = "",
    appPackage: String = "",
    controllerVersion: Int = -1,
    interfaceVersion: Int = -1,
    currentMedia3Version: Int = -1,
    platformTrustedPackageOwned: Boolean = false,
) {
    val isAppController = callerUid >= 0 && callerUid == appUid
    val isDrivingController = callerUid >= 0 && verifiedDrivingHost
    // Media3 derives isTrusted from a package name the caller declares, so it only counts when
    // PackageManager confirms that package belongs to callerUid (see callerOwnsPackage).
    val accepted = isAppController || (callerUid >= 0 && platformTrusted && platformTrustedPackageOwned) || isDrivingController
    // Media3 1.8.0 uses this sentinel to route legacy browser binds and media-button
    // starts before the real caller reaches onConnect. Routing is not authorization.
    private val legacyRoutingCaller = callerUid == -1 &&
        callerPackage == "android.media.session.MediaController" &&
        controllerVersion == 0 && interfaceVersion == 0
    val canRouteToSession = accepted || legacyRoutingCaller

    // MediaSessionService.createFallbackMediaButtonCaller supplies this shape when
    // the notification controller is absent. Only permit resuming our saved queue;
    // it never gains connection, item-selection or private-event authority.
    private val fallbackMediaButtonCaller = callerUid == -1 &&
        (callerPackage == appPackage && appPackage.isNotEmpty() ||
            callerPackage == "androidx.media3.session.MediaSessionService") &&
        currentMedia3Version > 0 && controllerVersion == currentMedia3Version && interfaceVersion == 7
    val canResumeSavedPlayback = accepted || fallbackMediaButtonCaller

    // Platform transports may resume and control playback, but cannot pick a queue or start position.
    val canSetMediaItems = isAppController || isDrivingController
    val receivesPrivateEvents = isAppController
}

/** Media3 computes `isTrusted` from a package name the caller declares; it is the caller's only if PackageManager lists it under [uid]. A failed lookup is not owned. */
internal fun callerOwnsPackage(packageName: String, uid: Int, packagesForUid: (Int) -> Array<String>?): Boolean =
    uid >= 0 && runCatching { packagesForUid(uid)?.contains(packageName) == true }.getOrDefault(false)
