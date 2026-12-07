import { useState, type InputHTMLAttributes, type ReactNode } from "react"
import { Link } from "react-router-dom"
import { LogoLink } from "../common/primitives"

export const labelClass = "block text-xs font-medium text-ink-2 mb-1.5"
export const inputClass =
    "w-full border border-line rounded-[10px] px-3.5 py-[11px] text-sm outline-0 text-ink bg-bg-card mb-3.5 font-[inherit]"

/**
 * A password field with an eye button that reveals what's typed. [className]
 * goes on the wrapper, for its spacing below; it defaults to inputClass's.
 */
export function PasswordInput({
    className = "mb-3.5",
    ...rest
}: Omit<InputHTMLAttributes<HTMLInputElement>, "type">) {
    const [visible, setVisible] = useState(false)
    return (
        <div className={`relative ${className}`}>
            <input
                {...rest}
                type={visible ? "text" : "password"}
                className={`${inputClass} !mb-0 !pr-11 [&::-ms-reveal]:hidden`}
            />
            <button
                type="button"
                onClick={() => setVisible((v) => !v)}
                aria-label={visible ? "Hide password" : "Show password"}
                aria-pressed={visible}
                className="absolute inset-y-0 right-0 flex w-11 cursor-pointer items-center justify-center border-0 bg-transparent p-0 text-ink-3 hover:text-ink"
            >
                <svg
                    viewBox="0 0 24 24"
                    width={18}
                    height={18}
                    fill="none"
                    stroke="currentColor"
                    strokeWidth={1.9}
                    strokeLinecap="round"
                    strokeLinejoin="round"
                    aria-hidden
                >
                    {visible ? (
                        <path d="M9.9 5.8A9.6 9.6 0 0 1 12 5.5c6 0 9.5 6.5 9.5 6.5a17 17 0 0 1-2.6 3.4M14.1 14.2a3 3 0 0 1-4.3-4.3M6.6 6.7C3.9 8.4 2.5 12 2.5 12S6 18.5 12 18.5c1.9 0 3.6-.6 5-1.5M3.5 3.5l17 17" />
                    ) : (
                        <>
                            <path d="M2.5 12S6 5.5 12 5.5 21.5 12 21.5 12 18 18.5 12 18.5 2.5 12 2.5 12z" />
                            <circle cx={12} cy={12} r={3} />
                        </>
                    )}
                </svg>
            </button>
        </div>
    )
}

/** A single centered card under the site header, for the password reset pages. */
export function AuthCard({
    title,
    subtitle,
    children
}: {
    title: string
    subtitle?: string
    children: ReactNode
}) {
    return (
        <div className="acc mx-auto flex w-full max-w-[1440px] flex-1 flex-col bg-bg">
            <header className="flex items-center justify-between px-6 py-6 md:px-9">
                <LogoLink />
                <Link to="/" className="text-[13px] text-ink-3 no-underline">
                    ← Back to home
                </Link>
            </header>
            <div className="flex flex-1 items-center justify-center px-6 py-10">
                <div className="card w-full max-w-[420px] p-8">
                    <h2 className="mb-1 mt-0 text-[22px] font-bold tracking-[-0.02em]">
                        {title}
                    </h2>
                    {subtitle && (
                        <p className="mb-[22px] mt-0 text-[13px] text-ink-3">
                            {subtitle}
                        </p>
                    )}
                    {children}
                </div>
            </div>
        </div>
    )
}

/** Error messages from a failed request, styled like the sign-in form's. */
export function FormErrors({ errors }: { errors: string[] }) {
    if (errors.length === 0) return null
    return (
        <ul
            role="alert"
            className="mt-3 flex list-none flex-col gap-1 rounded-[10px] bg-coral-soft p-3 text-xs text-coral-ink"
        >
            {errors.map((msg, i) => (
                <li key={i}>{msg}</li>
            ))}
        </ul>
    )
}

/** The messages to show for a caught request error. */
export function errorMessages(
    err: unknown,
    fallback = "Something went wrong"
): string[] {
    if (err && typeof err === "object" && "messages" in err)
        return (err as { messages: string[] }).messages
    if (err instanceof Error) return [err.message]
    return [fallback]
}
