// Signing in with Apple (on iOS) or Google (on iOS and Android). Each hands the
// app an identity token, which the server checks with Apple or Google before
// trusting who it names. The native modules load only once needed, so a build
// from before they were added still opens, just without the buttons.
//
// Google needs its OAuth client IDs in the environment at build time:
// EXPO_PUBLIC_GOOGLE_WEB_CLIENT_ID (the token's audience, which the server's
// GOOGLE_CLIENT_IDS must include), and on iOS EXPO_PUBLIC_GOOGLE_IOS_CLIENT_ID.

import { useEffect, useState } from "react"
import { Platform } from "react-native"
import type { IdentityProof, SelfResponse, SignInProvider } from "@shared/index"

type AppleModule = typeof import("expo-apple-authentication")
type GoogleModule = typeof import("@react-native-google-signin/google-signin")

function load<T>(get: () => T): T | null {
    try {
        return get()
    } catch {
        return null
    }
}

const WEB_CLIENT_ID = process.env.EXPO_PUBLIC_GOOGLE_WEB_CLIENT_ID
const IOS_CLIENT_ID = process.env.EXPO_PUBLIC_GOOGLE_IOS_CLIENT_ID

const apple: AppleModule | null =
    Platform.OS === "ios"
        ? load(() => require("expo-apple-authentication") as AppleModule)
        : null

const google: GoogleModule | null =
    WEB_CLIENT_ID &&
    (Platform.OS === "android" || (Platform.OS === "ios" && IOS_CLIENT_ID))
        ? load(
              () =>
                  require("@react-native-google-signin/google-signin") as GoogleModule
          )
        : null

let googleConfigured = false

export const PROVIDER_LABEL: Record<SignInProvider, string> = {
    APPLE: "Apple",
    GOOGLE: "Google"
}

/** The Apple Sign In module, for its native button; null where it's unavailable. */
export const appleAuthentication = apple

/** The providers this device can sign in with, Apple first. */
export function useSignInProviders(): SignInProvider[] {
    const [appleReady, setAppleReady] = useState(false)
    useEffect(() => {
        apple?.isAvailableAsync().then(setAppleReady, () => {})
    }, [])
    const providers: SignInProvider[] = []
    if (appleReady) providers.push("APPLE")
    if (google) providers.push("GOOGLE")
    return providers
}

/** A provider's answer: who's signing in, and Apple's authorization code. */
export type ProviderToken = {
    provider: SignInProvider
    idToken: string
    authorizationCode?: string | null
}

function hasCode(err: unknown, ...codes: string[]): boolean {
    return (
        typeof err === "object" &&
        err !== null &&
        "code" in err &&
        codes.includes(String((err as { code: unknown }).code))
    )
}

/** Ask [provider] who's signing in, with its own sheet. Null if they cancel. */
export async function providerToken(
    provider: SignInProvider
): Promise<ProviderToken | null> {
    if (provider === "APPLE") {
        if (!apple)
            throw new Error(
                "Sign in with Apple isn't available on this device."
            )
        try {
            const credential = await apple.signInAsync({
                requestedScopes: [apple.AppleAuthenticationScope.EMAIL]
            })
            if (!credential.identityToken)
                throw new Error("Apple didn't say who you are. Try again.")
            return {
                provider,
                idToken: credential.identityToken,
                authorizationCode: credential.authorizationCode
            }
        } catch (err) {
            if (hasCode(err, "ERR_REQUEST_CANCELED")) return null
            // Apple's catch-all (ASAuthorizationError 1000), with nothing more
            // to go on: most often no Apple Account signed in on the device.
            if (hasCode(err, "ERR_REQUEST_UNKNOWN"))
                throw new Error(
                    "Apple couldn't finish signing in. Check that you're signed in to your Apple Account in the Settings app, then try again."
                )
            throw err
        }
    }

    if (!google)
        throw new Error("Signing in with Google isn't set up in this build.")
    const { GoogleSignin, statusCodes } = google
    if (!googleConfigured) {
        GoogleSignin.configure({
            webClientId: WEB_CLIENT_ID,
            iosClientId: IOS_CLIENT_ID
        })
        googleConfigured = true
    }
    try {
        await GoogleSignin.hasPlayServices({
            showPlayServicesUpdateDialog: true
        })
        const response = await GoogleSignin.signIn()
        if (response.type !== "success") return null
        if (!response.data.idToken)
            throw new Error("Google didn't say who you are. Try again.")
        return { provider, idToken: response.data.idToken }
    } catch (err) {
        if (
            hasCode(err, statusCodes.SIGN_IN_CANCELLED, statusCodes.IN_PROGRESS)
        )
            return null
        throw err
    } finally {
        // Beacc keeps its own session. Forgetting Google's shows the account
        // picker next time, rather than silently reusing this account.
        GoogleSignin.signOut().catch(() => {})
    }
}

/**
 * For an account with no password: the connected provider it confirms changes
 * with, preferring one this device can use.
 */
export function confirmingProvider(
    user: SelfResponse | null,
    available: SignInProvider[]
): SignInProvider | null {
    const connected = user?.signInMethods?.map((m) => m.provider) ?? []
    return connected.find((p) => available.includes(p)) ?? connected[0] ?? null
}

/**
 * A fresh identity token from [provider], to confirm a change in place of a
 * password. Null if they cancel.
 */
export async function identityProof(
    provider: SignInProvider,
    available: SignInProvider[]
): Promise<IdentityProof | null> {
    if (!available.includes(provider))
        throw new Error(
            `Confirming with ${PROVIDER_LABEL[provider]} isn't available on this device. Try on another, or set a password with "Forgot password?" on the sign-in screen.`
        )
    const token = await providerToken(provider)
    return token && { provider, idToken: token.idToken }
}
