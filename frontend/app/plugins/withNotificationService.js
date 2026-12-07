// Adds the NotificationService extension, which shows the picture of who a
// push is about (who liked your update) in place of the app icon (see
// targets/NotificationService):
//   - the app gets the Communication Notifications entitlement and declares
//     INSendMessageIntent, which iOS requires before it shows a push as being
//     from a person;
//   - the extension's Swift is copied from targets/NotificationService into
//     ios/NotificationService next to a generated Info.plist and entitlements;
//   - the Xcode target is added with expo-widgets' own target helper, as the
//     ScreenTimeMonitor extension is.
//
// Automatic signing provisions both; the entitlement needs no approval.

const fs = require("fs")
const path = require("path")
const {
    withDangerousMod,
    withEntitlementsPlist,
    withInfoPlist
} = require("expo/config-plugins")
const withTargetXcodeProject =
    require("expo-widgets/plugin/build/ios/xcode/withTargetXcodeProject").default

const TARGET = "NotificationService"
const SOURCE_DIR = path.join(__dirname, "..", "targets", TARGET)
const COMMUNICATION = "com.apple.developer.usernotifications.communication"
const SEND_MESSAGE = "INSendMessageIntent"

const INFO_PLIST = `<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>NSExtension</key>
    <dict>
        <key>NSExtensionPointIdentifier</key>
        <string>com.apple.usernotifications.service</string>
        <key>NSExtensionPrincipalClass</key>
        <string>$(PRODUCT_MODULE_NAME).${TARGET}</string>
    </dict>
    <key>NSUserActivityTypes</key>
    <array>
        <string>${SEND_MESSAGE}</string>
    </array>
</dict>
</plist>
`

const ENTITLEMENTS = `<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict/>
</plist>
`

const swiftSources = () =>
    fs.readdirSync(SOURCE_DIR).filter((file) => file.endsWith(".swift"))

module.exports = function withNotificationService(config) {
    const bundleID = config.ios?.bundleIdentifier
    if (!bundleID)
        throw new Error(
            "withNotificationService: ios.bundleIdentifier is required"
        )

    config = withEntitlementsPlist(config, (config) => {
        config.modResults[COMMUNICATION] = true
        return config
    })

    config = withInfoPlist(config, (config) => {
        const types = config.modResults.NSUserActivityTypes ?? []
        if (!types.includes(SEND_MESSAGE)) types.push(SEND_MESSAGE)
        config.modResults.NSUserActivityTypes = types
        return config
    })

    config = withDangerousMod(config, [
        "ios",
        (config) => {
            const dir = path.join(config.modRequest.platformProjectRoot, TARGET)
            fs.mkdirSync(dir, { recursive: true })
            for (const file of swiftSources())
                fs.copyFileSync(
                    path.join(SOURCE_DIR, file),
                    path.join(dir, file)
                )
            fs.writeFileSync(path.join(dir, "Info.plist"), INFO_PLIST)
            fs.writeFileSync(
                path.join(dir, `${TARGET}.entitlements`),
                ENTITLEMENTS
            )
            return config
        }
    ])

    return withTargetXcodeProject(config, {
        targetName: TARGET,
        bundleIdentifier: `${bundleID}.${TARGET}`,
        deploymentTarget: config.ios?.deploymentTarget ?? "16.4",
        appleTeamId: config.ios?.appleTeamId,
        // Where the dangerous mod above copies them; modRequest isn't set yet here.
        getFileUris: () =>
            swiftSources().map((file) =>
                path.join(config._internal.projectRoot, "ios", TARGET, file)
            )
    })
}
