import { request, type ApiConfig } from "../http"
import { browserTimezone } from "../user/requests"

/**
 * A token creation response, happens in response to a login, register, etc.y
 */
export interface TokenResponse {
    accessToken: string
    refreshToken: string
    accessTokenExpiresAt: number
    refreshTokenExpiresAt: number
}

/**
 * Request to login.
 *
 * @param config API
 * @param username The provided username.
 * @param password The provided password.
 */
export function login(
    config: ApiConfig,
    username: string,
    password: string
): Promise<TokenResponse> {
    return request(config, "POST", "/auth/login", {
        username,
        password
    })
}

/**
 * Request to register an account.
 *
 * @param config API
 * @param username The provided username.
 * @param password The provided password.
 * @param email The provided email.
 * @param timezone IANA timezone id for local-day bucketing; defaults to the browser's zone.
 */
export function register(
    config: ApiConfig,
    username: string,
    password: string,
    email: string,
    timezone: string = browserTimezone()
): Promise<TokenResponse> {
    return request(config, "POST", "/auth/register", {
        username,
        password,
        email,
        timezone
    })
}

/** A way to sign in other than a password. */
export type SignInProvider = "APPLE" | "GOOGLE"

/**
 * The answer to {@link socialSignIn}: `tokens` if it signed in, or
 * `needsUsername` if no account has that Apple or Google account yet. Then ask
 * for a username and call it again with one, to make an account with `email`.
 */
export interface SocialSignInResponse {
    tokens?: TokenResponse | null
    needsUsername: boolean
    email?: string | null
}

/**
 * POST /api/auth/social — sign in with an identity token from Apple or Google,
 * or with `username`, make an account with it. An account already using the
 * provider's email isn't joined: its owner signs in with their password and
 * connects the provider in Settings ({@link connectSignIn}).
 */
export function socialSignIn(
    config: ApiConfig,
    provider: SignInProvider,
    idToken: string,
    options: {
        /** Apple's, so the server can revoke its access when the account goes. */
        authorizationCode?: string | null
        username?: string
        timezone?: string
    } = {}
): Promise<SocialSignInResponse> {
    return request(config, "POST", "/auth/social", {
        provider,
        idToken,
        authorizationCode: options.authorizationCode ?? null,
        username: options.username ?? null,
        timezone: options.timezone ?? browserTimezone()
    })
}

/** POST /api/auth/identities — connect an Apple or Google account to sign in with. */
export function connectSignIn(
    config: ApiConfig,
    provider: SignInProvider,
    idToken: string,
    authorizationCode?: string | null
): Promise<void> {
    return request(
        config,
        "POST",
        "/auth/identities",
        { provider, idToken, authorizationCode: authorizationCode ?? null },
        { auth: true, expectJson: false }
    )
}

/**
 * DELETE /api/auth/identities/{provider} — stop it signing in to this account.
 * Refused if it's the only way in, with no password set.
 */
export function disconnectSignIn(
    config: ApiConfig,
    provider: SignInProvider
): Promise<void> {
    return request(
        config,
        "DELETE",
        `/auth/identities/${provider.toLowerCase()}`,
        undefined,
        { auth: true, expectJson: false }
    )
}

/**
 * Refresh a token and receive a new access token.
 *
 * @param config API
 * @param refreshToken The token to refresh.
 */
export function refresh(
    config: ApiConfig,
    refreshToken: string
): Promise<TokenResponse> {
    return request(config, "POST", "/auth/refresh", { refreshToken })
}

/**
 * Logout and disable a refresh token.
 *
 * @param config API
 * @param refreshToken The token to disable.
 */
export function logout(config: ApiConfig, refreshToken: string): Promise<void> {
    return request(
        config,
        "POST",
        "/auth/logout",
        { refreshToken },
        { expectJson: false }
    )
}

/**
 * POST /api/auth/password/forgot — email a password reset link to the account
 * [identifier] names (a username or an email address). Resolves the same way
 * whether or not an account matched.
 */
export function requestPasswordReset(
    config: ApiConfig,
    identifier: string
): Promise<void> {
    return request(
        config,
        "POST",
        "/auth/password/forgot",
        { identifier },
        { expectJson: false }
    )
}

/**
 * POST /api/auth/password/reset — set a new password with the token from a
 * reset link. Signs the account out everywhere.
 */
export function resetPassword(
    config: ApiConfig,
    token: string,
    password: string
): Promise<void> {
    return request(
        config,
        "POST",
        "/auth/password/reset",
        { token, password },
        { expectJson: false }
    )
}

/**
 * POST /api/auth/display — the token for the signed-in user's billboard link.
 * It's the same on every call and doesn't expire; changing the password
 * revokes it.
 */
export function getDisplayToken(config: ApiConfig): Promise<{ token: string }> {
    return request(config, "POST", "/auth/display", undefined, { auth: true })
}

/** Read-only access for a billboard display. */
export interface DisplayAccessResponse {
    accessToken: string
    accessTokenExpiresAt: number
}

/**
 * POST /api/auth/display/access — trade a billboard link's token for a
 * short-lived access token that can only read. The link's token isn't used up.
 */
export function displayAccess(
    config: ApiConfig,
    token: string
): Promise<DisplayAccessResponse> {
    return request(config, "POST", "/auth/display/access", { token })
}

/** Where the signed-in user stands with two-factor authentication. */
export interface MfaStatus {
    /** Whether they need it: admins do, to moderate. */
    required: boolean
    /** Whether they've set it up. */
    enabled: boolean
    /** Whether this session entered a code recently enough to moderate. */
    verified: boolean
    /** ms epoch when this session's code stops counting, if verified. */
    verifiedUntil?: number | null
}

/** A new authenticator app secret, inactive until a code from it is entered. */
export interface MfaSetup {
    /** Base32, for typing in by hand. */
    secret: string
    /** The `otpauth://` link, for a QR code. */
    uri: string
}

/** A code-verified access token for the same session; the refresh token is unchanged. */
export interface MfaAccess {
    accessToken: string
    accessTokenExpiresAt: number
}

/** GET /api/auth/mfa */
export function getMfaStatus(config: ApiConfig): Promise<MfaStatus> {
    return request(config, "GET", "/auth/mfa", undefined, { auth: true })
}

/** POST /api/auth/mfa/setup — start setting up an authenticator app (admins only). */
export function setupMfa(
    config: ApiConfig,
    currentPassword: string
): Promise<MfaSetup> {
    return request(
        config,
        "POST",
        "/auth/mfa/setup",
        { currentPassword },
        { auth: true }
    )
}

/** POST /api/auth/mfa/enable — confirm setup with a code from the new app. */
export function enableMfa(config: ApiConfig, code: string): Promise<MfaAccess> {
    return request(config, "POST", "/auth/mfa/enable", { code }, { auth: true })
}

/** POST /api/auth/mfa/verify — verify this session with a code. */
export function verifyMfa(config: ApiConfig, code: string): Promise<MfaAccess> {
    return request(config, "POST", "/auth/mfa/verify", { code }, { auth: true })
}
