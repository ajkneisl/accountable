// Sheets for the account actions in Settings: change email, change password,
// and delete account, which each ask for the current password (or, for an
// account made with Apple or Google, a fresh sign-in to it), plus the color
// that stands for the user in competitions.

import { useState } from "react"
import { Text } from "react-native"
import { useAtomValue, useSetAtom } from "jotai"
import {
    ApiError,
    changeEmail,
    changePassword,
    deleteAccount,
    getSelf,
    type HabitColor,
    type IdentityProof,
    type SignInProvider,
    updateColor,
    useApi
} from "@shared/index"
import { tokenStore, useSignOut, userAtom } from "../../auth"
import { useAppData } from "../common/AppData"
import { ColorPicker } from "../habits/components/ColorPicker"
import {
    confirmingProvider,
    identityProof,
    PROVIDER_LABEL,
    useSignInProviders
} from "../auth/social"
import { Sheet, SheetField } from "../../ui/Sheet"
import { ErrorList, Input, PasswordInput } from "../../ui/primitives"

function messages(err: unknown): string[] {
    if (err instanceof ApiError) return err.messages
    if (err instanceof Error) return [err.message]
    return ["Something went wrong"]
}

/** Runs [action] with busy and error state for a sheet's submit button. */
function useSubmit(action: () => Promise<void>) {
    const [busy, setBusy] = useState(false)
    const [errors, setErrors] = useState<string[]>([])

    async function submit() {
        setErrors([])
        setBusy(true)
        try {
            await action()
        } catch (err) {
            setErrors(messages(err))
        } finally {
            setBusy(false)
        }
    }

    return { busy, errors, submit }
}

/**
 * How a sheet confirms it's the account's owner: by its current password, or,
 * for an account made with Apple or Google, by a fresh sign-in to that.
 */
function useConfirmation() {
    const user = useAtomValue(userAtom)
    const available = useSignInProviders()
    const usesPassword = user?.hasPassword !== false
    const provider = usesPassword ? null : confirmingProvider(user, available)

    /** [password], or a provider's proof; null if they cancel its sheet. */
    async function confirmation(
        password: string
    ): Promise<string | IdentityProof | null> {
        if (usesPassword) return password
        if (!provider)
            throw new Error(
                "This account has no password or connected sign-in to confirm with."
            )
        return identityProof(provider, available)
    }

    return { usesPassword, provider, confirmation }
}

/** In place of the current password: which provider will be asked. */
function ConfirmWith({ provider }: { provider: SignInProvider | null }) {
    if (!provider) return null
    return (
        <Text className="text-[14px] leading-[20px] text-ink-3">
            You'll confirm it's you with {PROVIDER_LABEL[provider]} when you
            save.
        </Text>
    )
}

function CurrentPassword({
    value,
    onChange,
    onSubmit,
    autoFocus = false
}: {
    value: string
    onChange: (v: string) => void
    onSubmit?: () => void
    autoFocus?: boolean
}) {
    return (
        <SheetField label="Current password">
            <PasswordInput
                autoCapitalize="none"
                autoComplete="current-password"
                textContentType="password"
                autoFocus={autoFocus}
                value={value}
                onChangeText={onChange}
                onSubmitEditing={onSubmit}
                returnKeyType={onSubmit ? "go" : "next"}
            />
        </SheetField>
    )
}

export function ChangeEmailSheet({
    current,
    onClose
}: {
    current: string
    onClose: () => void
}) {
    const api = useApi()
    const setUser = useSetAtom(userAtom)
    const [email, setEmail] = useState(current)
    const [password, setPassword] = useState("")
    const { usesPassword, provider, confirmation } = useConfirmation()
    const { busy, errors, submit } = useSubmit(async () => {
        const by = await confirmation(password)
        if (by === null) return
        await changeEmail(api, by, email)
        setUser(await getSelf(api))
        onClose()
    })

    return (
        <Sheet
            title="Change email"
            onClose={onClose}
            action={{
                label: "Save",
                onPress: submit,
                busy
            }}
        >
            <SheetField label="New email">
                <Input
                    autoFocus
                    autoCapitalize="none"
                    autoCorrect={false}
                    keyboardType="email-address"
                    autoComplete="email"
                    textContentType="emailAddress"
                    value={email}
                    onChangeText={setEmail}
                />
            </SheetField>
            {usesPassword ? (
                <CurrentPassword
                    value={password}
                    onChange={setPassword}
                    onSubmit={submit}
                />
            ) : (
                <ConfirmWith provider={provider} />
            )}
            <ErrorList errors={errors} />
        </Sheet>
    )
}

export function ChangePasswordSheet({ onClose }: { onClose: () => void }) {
    const api = useApi()
    const setUser = useSetAtom(userAtom)
    const [current, setCurrent] = useState("")
    const [next, setNext] = useState("")
    const [confirm, setConfirm] = useState("")
    // An account made with Apple or Google sets its first password here.
    const { usesPassword, provider, confirmation } = useConfirmation()
    const { busy, errors, submit } = useSubmit(async () => {
        if (next !== confirm) throw new Error("New passwords don't match")
        const by = await confirmation(current)
        if (by === null) return
        await tokenStore.set(await changePassword(api, by, next))
        setUser(await getSelf(api))
        onClose()
    })

    return (
        <Sheet
            title={usesPassword ? "Change password" : "Set a password"}
            description={
                usesPassword
                    ? "You'll be signed out on your other devices."
                    : "Then you can sign in with your username and password too. You'll be signed out on your other devices."
            }
            onClose={onClose}
            action={{
                label: "Save",
                onPress: submit,
                busy
            }}
        >
            {usesPassword ? (
                <CurrentPassword
                    value={current}
                    onChange={setCurrent}
                    autoFocus
                />
            ) : (
                <ConfirmWith provider={provider} />
            )}
            <SheetField
                label="New password"
                hint="At least 8 characters, with a letter and a number."
            >
                <PasswordInput
                    autoCapitalize="none"
                    autoComplete="new-password"
                    textContentType="newPassword"
                    value={next}
                    onChangeText={setNext}
                    returnKeyType="next"
                />
            </SheetField>
            <SheetField label="Confirm new password">
                <PasswordInput
                    autoCapitalize="none"
                    autoComplete="new-password"
                    textContentType="newPassword"
                    value={confirm}
                    onChangeText={setConfirm}
                    onSubmitEditing={submit}
                    returnKeyType="go"
                />
            </SheetField>
            <ErrorList errors={errors} />
        </Sheet>
    )
}

export function DeleteAccountSheet({ onClose }: { onClose: () => void }) {
    const api = useApi()
    const signOut = useSignOut()
    const [password, setPassword] = useState("")
    const { usesPassword, provider, confirmation } = useConfirmation()
    const { busy, errors, submit } = useSubmit(async () => {
        const by = await confirmation(password)
        if (by === null) return
        await deleteAccount(api, by)
        await signOut()
    })

    return (
        <Sheet
            title="Delete account"
            description="This permanently deletes your account, goals, habits, competitions, and connected integrations. It can't be undone."
            onClose={onClose}
            action={{
                label: "Delete",
                onPress: submit,
                busy,
                variant: "danger"
            }}
        >
            {usesPassword ? (
                <CurrentPassword
                    value={password}
                    onChange={setPassword}
                    onSubmit={submit}
                    autoFocus
                />
            ) : (
                <ConfirmWith provider={provider} />
            )}
            <ErrorList errors={errors} />
        </Sheet>
    )
}

export function ChangeColorSheet({
    current,
    onClose
}: {
    current: HabitColor
    onClose: () => void
}) {
    const api = useApi()
    const setUser = useSetAtom(userAtom)
    const { reload } = useAppData()
    const [color, setColor] = useState<HabitColor>(current)
    const { busy, errors, submit } = useSubmit(async () => {
        await updateColor(api, color)
        setUser(await getSelf(api))
        // Competition data on the tabs shows it too.
        reload()
        onClose()
    })

    return (
        <Sheet
            title="Your color"
            onClose={onClose}
            action={{ label: busy ? "Saving…" : "Save", onPress: submit, busy }}
        >
            <ColorPicker value={color} onChange={setColor} />
            <ErrorList errors={errors} />
        </Sheet>
    )
}
