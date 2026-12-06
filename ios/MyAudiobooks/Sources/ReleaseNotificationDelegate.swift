import UserNotifications

/// Installed once by App; this does not request notification authorization.
@MainActor final class ReleaseNotificationDelegate: NSObject, UNUserNotificationCenterDelegate {
    private let store: ReleaseAgendaStore
    init(store: ReleaseAgendaStore) { self.store = store; super.init(); UNUserNotificationCenter.current().delegate = self }
    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse, withCompletionHandler completionHandler: @escaping () -> Void) {
        let key = response.notification.request.content.userInfo["kvekkReleaseKey"] as? String
        let event = response.notification.request.content.userInfo["kvekkReleaseEvent"] as? String
        let workEvent = response.notification.request.content.userInfo["kvekkReleaseWorkEvent"] as? String
        Task { @MainActor [weak self] in
            if let event { self?.store.acknowledgeDelivery(event) }
            if let workEvent { self?.store.acknowledgeDelivery(workEvent) }
            if let key { self?.store.queueRoute(key) }
            completionHandler()
        }
    }
    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification, withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void) {
        let event = notification.request.content.userInfo["kvekkReleaseEvent"] as? String
        let workEvent = notification.request.content.userInfo["kvekkReleaseWorkEvent"] as? String
        Task { @MainActor [weak self] in if let event { self?.store.acknowledgeDelivery(event) }; if let workEvent { self?.store.acknowledgeDelivery(workEvent) }; self?.store.updateReveal(); completionHandler([]) }
    }
}
