// Settings rows for the Apple and Google accounts that sign in to the user's:
// connect one, or disconnect it. A provider shows if this device can use it, or
// if it's connected, so it can always be disconnected.

import { Alert } from "react-native"
import { useAtom } from "jotai"
import {
    ApiError,
    connectSignIn,
    disconnectSignIn,
    getSelf,
    type SignInProvider,
    useApi
} from "@shared/index"
import { userAtom } from "../../auth"
import { confirm } from "../../ui/confirm"
import { showMenu } from "../../ui/menu"
import { Row } from "../../ui/SettingsList"
import {
    PROVIDER_LABEL,
    providerToken,
    useSignInProviders
} from "../auth/social"

const ALL: SignInProvider[] = ["APPLE", "GOOGLE"]

function failed(title: string, err: unknown) {
    Alert.alert(
        title,
        err instanceof ApiError
            ? err.messages.join("\n")
            : err instanceof Error
              ? err.message
              : "Something went wrong"
    )
}

export function SignInMethodRows() {
    const api = useApi()
    const [user, setUser] = useAtom(userAtom)
    const available = useSignInProviders()
    const methods = user?.signInMethods ?? []
    const shown = ALL.filter(
        (p) => available.includes(p) || methods.some((m) => m.provider === p)
    )

    async function connect(provider: SignInProvider) {
        try {
            const token = await providerToken(provider)
            if (!token) return
            await connectSignIn(
                api,
                provider,
                token.idToken,
                token.authorizationCode
            )
            setUser(await getSelf(api))
        } catch (err) {
            failed(`Couldn't connect ${PROVIDER_LABEL[provider]}`, err)
        }
    }

    async function disconnect(provider: SignInProvider) {
        const label = PROVIDER_LABEL[provider]
        const ok = await confirm(
            `Disconnect ${label}?`,
            `You won't be able to sign in with ${label} any more, until you connect it again.`,
            "Disconnect",
            true
        )
        if (!ok) return
        try {
            await disconnectSignIn(api, provider)
            setUser(await getSelf(api))
        } catch (err) {
            failed(`Couldn't disconnect ${label}`, err)
        }
    }

    return (
        <>
            {shown.map((provider) => {
                const label = PROVIDER_LABEL[provider]
                const method = methods.find((m) => m.provider === provider)
                return (
                    <Row
                        key={provider}
                        label={`Sign in with ${label}`}
                        value={
                            method ? (method.email ?? "Connected") : "Connect"
                        }
                        onPress={() =>
                            method
                                ? showMenu(`Sign in with ${label}`, [
                                      {
                                          label: "Disconnect",
                                          destructive: true,
                                          run: () => void disconnect(provider)
                                      }
                                  ])
                                : void connect(provider)
                        }
                    />
                )
            })}
        </>
    )
}
