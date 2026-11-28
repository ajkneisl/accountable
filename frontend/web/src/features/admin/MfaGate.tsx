// Moderating takes a two-factor code. This stands in front of the moderation
// queue: it sets up an authenticator app the first time, and asks for a code
// whenever the session hasn't entered one in the last 12 hours. The server
// enforces the same thing on every admin request.

import { useEffect, useState, type ReactNode, type SubmitEvent } from "react"
import qrcode from "qrcode-generator"
import {
    type MfaAccess,
    type MfaSetup,
    enableMfa,
    getMfaStatus,
    setupMfa,
    useApi,
    verifyMfa
} from "@shared/index"
import { tokenStore } from "../../auth"
import {
    FormErrors,
    errorMessages,
    inputClass,
    labelClass
} from "../auth/AuthCard"

type Step =
    | { kind: "loading" }
    | { kind: "failed"; errors: string[] }
    | { kind: "password" }
    | { kind: "scan"; setup: MfaSetup }
    | { kind: "verify" }
    | { kind: "ready" }

/** A QR code drawn as SVG squares, so no markup is injected. */
function QrCode({ text }: { text: string }) {
    const qr = qrcode(0, "M")
    qr.addData(text)
    qr.make()
    const count = qr.getModuleCount()
    const margin = 4
    const size = count + margin * 2
    const cells: ReactNode[] = []
    for (let r = 0; r < count; r++)
        for (let c = 0; c < count; c++)
            if (qr.isDark(r, c))
                cells.push(
                    <rect
                        key={`${r}-${c}`}
                        x={c + margin}
                        y={r + margin}
                        width={1.02}
                        height={1.02}
                    />
                )
    return (
        <svg
            viewBox={`0 0 ${size} ${size}`}
            role="img"
            aria-label="QR code for your authenticator app"
            className="size-48 rounded-[10px] bg-white"
            shapeRendering="crispEdges"
        >
            <g fill="#111">{cells}</g>
        </svg>
    )
}

/** A Base32 secret in groups of four, easier to type into an app. */
function grouped(secret: string): string {
    return secret.match(/.{1,4}/g)?.join(" ") ?? secret
}

function Card({
    title,
    subtitle,
    children
}: {
    title: string
    subtitle: string
    children: ReactNode
}) {
    return (
        <div className="card w-full max-w-[460px] p-8">
            <h2 className="mb-1 mt-0 text-[22px] font-bold tracking-[-0.02em]">
                {title}
            </h2>
            <p className="mb-[22px] mt-0 text-[13px] leading-[1.5] text-ink-3">
                {subtitle}
            </p>
            {children}
        </div>
    )
}

/** The six-digit code field and its submit button. */
function CodeForm({
    label,
    submitLabel,
    onCode
}: {
    label: string
    submitLabel: string
    onCode: (code: string) => Promise<void>
}) {
    const [code, setCode] = useState("")
    const [busy, setBusy] = useState(false)
    const [errors, setErrors] = useState<string[]>([])

    async function onSubmit(e: SubmitEvent<HTMLFormElement>) {
        e.preventDefault()
        setErrors([])
        setBusy(true)
        try {
            await onCode(code)
        } catch (err) {
            setErrors(errorMessages(err))
            setCode("")
        } finally {
            setBusy(false)
        }
    }

    return (
        <form onSubmit={onSubmit}>
            <label className={labelClass} htmlFor="mfa-code">
                {label}
            </label>
            <input
                id="mfa-code"
                inputMode="numeric"
                autoComplete="one-time-code"
                pattern="[0-9 ]*"
                maxLength={7}
                autoFocus
                required
                value={code}
                onChange={(e) => setCode(e.target.value)}
                className={`${inputClass} mono tracking-[0.3em]`}
                placeholder="123456"
            />
            <FormErrors errors={errors} />
            <button
                type="submit"
                disabled={busy || code.replace(/\s/g, "").length !== 6}
                className="btn btn-primary mt-[18px] w-full"
            >
                {busy ? "Checking…" : submitLabel}
            </button>
        </form>
    )
}

function PasswordStep({ onSetup }: { onSetup: (setup: MfaSetup) => void }) {
    const api = useApi()
    const [password, setPassword] = useState("")
    const [busy, setBusy] = useState(false)
    const [errors, setErrors] = useState<string[]>([])

    async function onSubmit(e: SubmitEvent<HTMLFormElement>) {
        e.preventDefault()
        setErrors([])
        setBusy(true)
        try {
            onSetup(await setupMfa(api, password))
        } catch (err) {
            setErrors(errorMessages(err))
        } finally {
            setBusy(false)
        }
    }

    return (
        <Card
            title="Set up two-factor authentication"
            subtitle="Moderating needs a code from an authenticator app (1Password, Google Authenticator, Authy…) as well as your password. Confirm your password to start."
        >
            <form onSubmit={onSubmit}>
                <label className={labelClass} htmlFor="mfa-password">
                    Password
                </label>
                <input
                    id="mfa-password"
                    type="password"
                    autoComplete="current-password"
                    autoFocus
                    required
                    value={password}
                    onChange={(e) => setPassword(e.target.value)}
                    className={inputClass}
                />
                <FormErrors errors={errors} />
                <button
                    type="submit"
                    disabled={busy}
                    className="btn btn-primary mt-[18px] w-full"
                >
                    {busy ? "Please wait…" : "Continue →"}
                </button>
            </form>
        </Card>
    )
}

/**
 * Shows [children] once this session can moderate. They get a callback to
 * call when the server refuses an admin request, since the code only counts
 * for a while; the gate then checks again and asks for a new one.
 */
export function MfaGate({
    children
}: {
    children: (onLostAccess: () => void) => ReactNode
}) {
    const api = useApi()
    const [check, setCheck] = useState(0)
    const [step, setStep] = useState<Step>({ kind: "loading" })

    useEffect(() => {
        let cancelled = false
        getMfaStatus(api).then(
            (status) => {
                if (cancelled) return
                if (!status.required) {
                    setStep({
                        kind: "failed",
                        errors: ["Only admins can moderate."]
                    })
                } else if (!status.enabled) {
                    setStep({ kind: "password" })
                } else if (!status.verified) {
                    setStep({ kind: "verify" })
                } else if (check > 0) {
                    // A verified session the server still refused: showing the
                    // queue again would only be refused again, so stop here.
                    setStep({
                        kind: "failed",
                        errors: [
                            "The server refused this session. Try signing in again."
                        ]
                    })
                } else {
                    setStep({ kind: "ready" })
                }
            },
            (err: unknown) => {
                if (!cancelled)
                    setStep({ kind: "failed", errors: errorMessages(err) })
            }
        )
        return () => {
            cancelled = true
        }
    }, [api, check])

    function upgrade(access: MfaAccess) {
        tokenStore.setAccess(access.accessToken, access.accessTokenExpiresAt)
        setStep({ kind: "ready" })
    }

    const recheck = () => {
        setStep({ kind: "loading" })
        setCheck((n) => n + 1)
    }

    switch (step.kind) {
        case "loading":
            return <p className="text-ink-3">Loading…</p>
        case "failed":
            return <FormErrors errors={step.errors} />
        case "ready":
            return <>{children(recheck)}</>
        case "password":
            return (
                <PasswordStep
                    onSetup={(setup) => setStep({ kind: "scan", setup })}
                />
            )
        case "scan":
            return (
                <Card
                    title="Scan with your authenticator app"
                    subtitle="Add this QR code in your app, then enter the six-digit code it shows to finish. If you can't scan it, type in the key instead."
                >
                    <div className="mb-5 flex flex-col items-center gap-3">
                        <QrCode text={step.setup.uri} />
                        <code className="mono select-all rounded-[8px] bg-bg-sunken px-3 py-2 text-center text-[13px] text-ink-2">
                            {grouped(step.setup.secret)}
                        </code>
                    </div>
                    <CodeForm
                        label="Code from the app"
                        submitLabel="Turn on two-factor →"
                        onCode={async (code) =>
                            upgrade(await enableMfa(api, code))
                        }
                    />
                </Card>
            )
        case "verify":
            return (
                <Card
                    title="Enter your two-factor code"
                    subtitle="Moderating needs a code from your authenticator app. It's good for 12 hours on this browser."
                >
                    <CodeForm
                        label="Code from the app"
                        submitLabel="Continue →"
                        onCode={async (code) =>
                            upgrade(await verifyMfa(api, code))
                        }
                    />
                    <p className="mb-0 mt-5 text-center text-xs leading-[1.5] text-ink-3">
                        Lost your authenticator app? Ask the site owner to reset
                        your two-factor setup.
                    </p>
                </Card>
            )
    }
}
