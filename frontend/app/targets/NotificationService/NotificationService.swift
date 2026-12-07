// Notification service extension: shows the picture of the person a push is
// about (who liked your update, say) where the app icon would be, with the app
// icon badged small in its corner.
//
// The backend marks such a push `mutable-content` and names the person under
// `sender` (see apnsPayload in the backend's Apns.kt). iOS hands it here
// before showing it; this fetches their picture and turns the push into a
// communication notification from them. Without a picture, or if anything
// fails or takes too long, the push shows as it came, with the app icon.

import Intents
import UserNotifications

class NotificationService: UNNotificationServiceExtension {
    private var contentHandler: ((UNNotificationContent) -> Void)?
    private var original: UNNotificationContent?

    override func didReceive(
        _ request: UNNotificationRequest,
        withContentHandler contentHandler: @escaping (UNNotificationContent) -> Void
    ) {
        self.contentHandler = contentHandler
        original = request.content

        guard
            let sender = request.content.userInfo["sender"] as? [String: Any],
            let id = sender["id"] as? String,
            let avatar = (sender["avatar"] as? String).flatMap(URL.init(string:))
        else {
            return finish(request.content)
        }

        var fetch = URLRequest(url: avatar)
        fetch.timeoutInterval = 10
        URLSession.shared.dataTask(with: fetch) { [weak self] data, response, _ in
            guard
                let self,
                let data,
                (response as? HTTPURLResponse)?.statusCode == 200
            else {
                self?.finish(request.content)
                return
            }
            self.finish(Self.from(id: id, picture: data, content: request.content))
        }.resume()
    }

    /** iOS is about to give up on us: show the push as it came. */
    override func serviceExtensionTimeWillExpire() {
        if let original { finish(original) }
    }

    private func finish(_ content: UNNotificationContent) {
        contentHandler?(content)
        contentHandler = nil
    }

    /**
     * [content] as a message from the person with [picture]. A one-to-one
     * communication notification shows the sender's name in place of the title,
     * so the title ("alice liked your update") is the name it's shown under.
     */
    private static func from(
        id: String,
        picture: Data,
        content: UNNotificationContent
    ) -> UNNotificationContent {
        let image = INImage(imageData: picture)
        let person = INPerson(
            personHandle: INPersonHandle(value: id, type: .unknown),
            nameComponents: nil,
            displayName: content.title,
            image: image,
            contactIdentifier: nil,
            customIdentifier: id
        )
        let intent = INSendMessageIntent(
            recipients: nil,
            outgoingMessageType: .outgoingMessageText,
            content: content.body,
            speakableGroupName: nil,
            conversationIdentifier: content.threadIdentifier,
            serviceName: nil,
            sender: person,
            attachments: nil
        )
        intent.setImage(image, forParameterNamed: \.sender)

        let interaction = INInteraction(intent: intent, response: nil)
        interaction.direction = .incoming
        interaction.donate(completion: nil)

        return (try? content.updating(from: intent)) ?? content
    }
}
