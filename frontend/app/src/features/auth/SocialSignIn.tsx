// "Continue with Apple" and "Continue with Google" above the sign-in and
// sign-up forms. A provider account that already signs in to one goes straight
// in; a new one picks a username first, and the account takes the provider's
// email.

import { useState } from "react"
import { Pressable, Text, View } from "react-native"
import { router } from "expo-router"
import { useSetAtom } from "jotai"
import Svg, { Path } from "react-native-svg"
import {
    ApiError,
    getSelf,
    type SignInProvider,
    socialSignIn,
    syncTimezone,
    type TokenResponse,
    useApi
} from "@shared/index"
import { tokenStore, userAtom } from "../../auth"
import { useScheme } from "../../theme"
import { Sheet, SheetField } from "../../ui/Sheet"
import { ErrorList, Input, Spinner } from "../../ui/primitives"
import { homeAfterSignIn } from "../competition/pendingJoin"
import {
    appleAuthentication,
    PROVIDER_LABEL,
    type ProviderToken,
    providerToken,
    useSignInProviders
} from "./social"

function messages(err: unknown): string[] {
    if (err instanceof ApiError) return err.messages
    if (err instanceof Error) return [err.message]
    return ["Something went wrong"]
}

/** Signed in: store the session and go in, as the password forms do. */
function useFinishSignIn() {
    const api = useApi()
    const setUser = useSetAtom(userAtom)
    return async (tokens: TokenResponse) => {
        await tokenStore.set(tokens)
        const me = await getSelf(api)
        setUser(me)
        await syncTimezone(api, me.timezone)
        router.replace(homeAfterSignIn())
    }
}

/** The buttons, then "or" over the form below; nothing where neither is available. */
export function SocialSignIn() {
    const api = useApi()
    const providers = useSignInProviders()
    const finish = useFinishSignIn()
    const [busy, setBusy] = useState<SignInProvider | null>(null)
    const [errors, setErrors] = useState<string[]>([])
    // A new account, waiting on a username.
    const [pending, setPending] = useState<
        (ProviderToken & { email: string }) | null
    >(null)

    async function start(provider: SignInProvider) {
        if (busy) return
        setErrors([])
        setBusy(provider)
        try {
            const token = await providerToken(provider)
            if (!token) return
            const answer = await socialSignIn(api, provider, token.idToken, {
                authorizationCode: token.authorizationCode
            })
            if (answer.tokens) await finish(answer.tokens)
            else if (answer.needsUsername)
                setPending({ ...token, email: answer.email ?? "" })
        } catch (err) {
            setErrors(messages(err))
        } finally {
            setBusy(null)
        }
    }

    if (providers.length === 0) return null

    return (
        <View className="gap-3">
            {providers.includes("APPLE") && (
                <AppleButton
                    disabled={busy !== null}
                    onPress={() => void start("APPLE")}
                />
            )}
            {providers.includes("GOOGLE") && (
                <GoogleButton
                    busy={busy === "GOOGLE"}
                    disabled={busy !== null}
                    onPress={() => void start("GOOGLE")}
                />
            )}
            <ErrorList errors={errors} />

            <View className="mt-2 flex-row items-center gap-3">
                <View className="h-px flex-1 bg-line" />
                <Text className="text-[13px] text-ink-3">or</Text>
                <View className="h-px flex-1 bg-line" />
            </View>

            {pending && (
                <ChooseUsernameSheet
                    pending={pending}
                    onClose={() => setPending(null)}
                    onSignedIn={finish}
                />
            )}
        </View>
    )
}

/** Apple's own button, as its guidelines ask: black, or white in dark mode. */
function AppleButton({
    disabled,
    onPress
}: {
    disabled: boolean
    onPress: () => void
}) {
    const scheme = useScheme()
    const apple = appleAuthentication
    if (!apple) return null
    return (
        <View
            pointerEvents={disabled ? "none" : "auto"}
            style={{ opacity: disabled ? 0.6 : 1 }}
        >
            <apple.AppleAuthenticationButton
                buttonType={apple.AppleAuthenticationButtonType.CONTINUE}
                buttonStyle={
                    scheme === "dark"
                        ? apple.AppleAuthenticationButtonStyle.WHITE
                        : apple.AppleAuthenticationButtonStyle.BLACK
                }
                cornerRadius={14}
                style={{ height: 52 }}
                onPress={onPress}
            />
        </View>
    )
}

/** Google's standard button: its "G" on white, or on near-black in dark mode. */
function GoogleButton({
    busy,
    disabled,
    onPress
}: {
    busy: boolean
    disabled: boolean
    onPress: () => void
}) {
    const dark = useScheme() === "dark"
    return (
        <Pressable
            accessibilityRole="button"
            accessibilityLabel="Continue with Google"
            accessibilityState={{ busy, disabled }}
            disabled={disabled}
            onPress={onPress}
            style={{
                height: 52,
                borderRadius: 14,
                borderWidth: 1,
                borderColor: dark ? "#8E918F" : "#747775",
                backgroundColor: dark ? "#131314" : "#FFFFFF",
                opacity: disabled && !busy ? 0.6 : 1
            }}
            className="flex-row items-center justify-center gap-2.5 active:opacity-80"
        >
            {busy ? (
                <Spinner size={18} />
            ) : (
                <Svg width={18} height={18} viewBox="0 0 48 48">
                    <Path
                        fill="#EA4335"
                        d="M24 9.5c3.54 0 6.71 1.22 9.21 3.6l6.85-6.85C35.9 2.38 30.47 0 24 0 14.62 0 6.51 5.38 2.56 13.22l7.98 6.19C12.43 13.72 17.74 9.5 24 9.5z"
                    />
                    <Path
                        fill="#4285F4"
                        d="M46.98 24.55c0-1.57-.15-3.09-.38-4.55H24v9.02h12.94c-.58 2.96-2.26 5.48-4.78 7.18l7.73 6c4.51-4.18 7.09-10.36 7.09-17.65z"
                    />
                    <Path
                        fill="#FBBC05"
                        d="M10.53 28.59c-.48-1.45-.76-2.99-.76-4.59s.27-3.14.76-4.59l-7.98-6.19C.92 16.46 0 20.12 0 24c0 3.88.92 7.54 2.56 10.78l7.97-6.19z"
                    />
                    <Path
                        fill="#34A853"
                        d="M24 48c6.48 0 11.93-2.13 15.89-5.81l-7.73-6c-2.15 1.45-4.92 2.3-8.16 2.3-6.26 0-11.57-4.22-13.47-9.91l-7.98 6.19C6.51 42.62 14.62 48 24 48z"
                    />
                </Svg>
            )}
            <Text
                style={{ color: dark ? "#E3E3E3" : "#1F1F1F" }}
                className="text-[17px] font-medium"
            >
                Continue with Google
            </Text>
        </Pressable>
    )
}

/** A starting username from the email, unless it's one of Apple's relay addresses. */
function suggestUsername(email: string): string {
    const [local, domain] = email.split("@")
    if (!local || domain === "privaterelay.appleid.com") return ""
    return local.replace(/[^A-Za-z0-9_-]/g, "").slice(0, 32)
}

function ChooseUsernameSheet({
    pending,
    onClose,
    onSignedIn
}: {
    pending: ProviderToken & { email: string }
    onClose: () => void
    onSignedIn: (tokens: TokenResponse) => Promise<void>
}) {
    const api = useApi()
    const [username, setUsername] = useState(() =>
        suggestUsername(pending.email)
    )
    const [busy, setBusy] = useState(false)
    const [errors, setErrors] = useState<string[]>([])

    async function submit() {
        setErrors([])
        setBusy(true)
        try {
            const answer = await socialSignIn(
                api,
                pending.provider,
                pending.idToken,
                {
                    authorizationCode: pending.authorizationCode,
                    username: username.trim()
                }
            )
            if (!answer.tokens) throw new Error("Something went wrong")
            onClose()
            await onSignedIn(answer.tokens)
        } catch (err) {
            setErrors(messages(err))
        } finally {
            setBusy(false)
        }
    }

    return (
        <Sheet
            title="Choose a username"
            description={`It's how friends find you and what they see. Your account uses ${pending.email} from ${PROVIDER_LABEL[pending.provider]}.`}
            onClose={onClose}
            action={{ label: "Create account", onPress: submit, busy }}
        >
            <SheetField
                label="Username"
                hint="3 to 32 letters, numbers, underscores or hyphens."
            >
                <Input
                    autoFocus
                    autoCapitalize="none"
                    autoCorrect={false}
                    autoComplete="username-new"
                    textContentType="username"
                    value={username}
                    onChangeText={setUsername}
                    onSubmitEditing={submit}
                    returnKeyType="go"
                />
            </SheetField>
            <ErrorList errors={errors} />
        </Sheet>
    )
}
