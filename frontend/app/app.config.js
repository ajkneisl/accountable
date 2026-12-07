// app.json holds the config; this adds what has to come from the environment.
//
// Google Sign-In on iOS needs its URL scheme, the iOS OAuth client ID reversed,
// built into the app. It comes from EXPO_PUBLIC_GOOGLE_IOS_CLIENT_ID; without
// it the plugin is left out, and the app hides the Google button on iOS.

module.exports = ({ config }) => {
    const iosClientId = process.env.EXPO_PUBLIC_GOOGLE_IOS_CLIENT_ID
    if (!iosClientId) return config
    const id = iosClientId.replace(/\.apps\.googleusercontent\.com$/, "")
    return {
        ...config,
        plugins: [
            ...(config.plugins ?? []),
            [
                "@react-native-google-signin/google-signin",
                { iosUrlScheme: `com.googleusercontent.apps.${id}` }
            ]
        ]
    }
}
