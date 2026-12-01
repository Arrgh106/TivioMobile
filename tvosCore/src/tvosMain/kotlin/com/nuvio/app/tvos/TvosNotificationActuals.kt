// tvOS has no banner notifications (UserNotifications only badges the app icon there),
// so new-episode alerts are off; the SwiftUI app shows them in-app instead.
@file:Suppress("PackageDirectoryMismatch")

package com.nuvio.app.features.notifications

internal actual object EpisodeReleaseNotificationPlatform {
    actual suspend fun notificationsAuthorized(): Boolean = false
    actual suspend fun requestAuthorization(): Boolean = false
    actual suspend fun scheduleEpisodeReleaseNotifications(requests: List<EpisodeReleaseNotificationRequest>) = Unit
    actual suspend fun clearScheduledEpisodeReleaseNotifications() = Unit
    actual suspend fun showTestNotification(request: EpisodeReleaseNotificationRequest) = Unit
}
