import { ApiError } from "@shared/index"

/** The server refused an admin request: the session's two-factor code has run out. */
export const lostAccess = (err: unknown) =>
    err instanceof ApiError && err.status === 403
