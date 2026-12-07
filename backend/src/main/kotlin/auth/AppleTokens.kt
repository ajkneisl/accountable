package auth

import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.KeyFactory
import java.security.interfaces.ECPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Duration
import java.util.Base64
import java.util.Date
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory

/**
 * What Sign in with Apple needs beyond checking identity tokens: trading the app's authorization
 * code for a refresh token, and revoking that token when the account is deleted or Apple is
 * disconnected, as the App Store requires. Needs a key with Sign in with Apple enabled:
 * `APPLE_SIGNIN_KEY` (the .p8's contents) or `APPLE_SIGNIN_KEY_FILE`, `APPLE_SIGNIN_KEY_ID`, and
 * `APPLE_TEAM_ID` (else `APNS_TEAM_ID`). Without one, both are skipped and logged.
 */
object AppleTokens {
    private val log = LoggerFactory.getLogger(AppleTokens::class.java)

    private class Config(val key: ECPrivateKey, val keyID: String, val teamID: String, val clientID: String)

    private val config: Config? by lazy { loadConfig() }

    private val http: HttpClient by lazy {
        HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
    }

    /** A refresh token for [authorizationCode], or null if there's no key or Apple refuses. */
    fun refreshTokenFor(authorizationCode: String): String? {
        val config = config ?: return null
        val body =
            post(config, "token", mapOf("code" to authorizationCode, "grant_type" to "authorization_code"))
                ?: return null
        return runCatching { Json.parseToJsonElement(body).jsonObject["refresh_token"]?.jsonPrimitive?.content }
            .getOrNull()
    }

    /** Revoke [refreshToken], which signs the person out of Beacc in their Apple ID settings too. */
    fun revoke(refreshToken: String) {
        val config = config ?: return
        post(config, "revoke", mapOf("token" to refreshToken, "token_type_hint" to "refresh_token"))
    }

    private fun post(config: Config, path: String, fields: Map<String, String>): String? {
        val form =
            (fields + mapOf("client_id" to config.clientID, "client_secret" to clientSecret(config)))
                .entries
                .joinToString("&") { (k, v) ->
                    "${URLEncoder.encode(k, Charsets.UTF_8)}=${URLEncoder.encode(v, Charsets.UTF_8)}"
                }
        val request =
            HttpRequest.newBuilder(URI("https://appleid.apple.com/auth/$path"))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form))
                .build()
        val response =
            runCatching { http.send(request, HttpResponse.BodyHandlers.ofString()) }
                .onFailure { log.warn("Apple /auth/{} failed", path, it) }
                .getOrNull() ?: return null
        if (response.statusCode() != 200) {
            log.warn("Apple /auth/{} answered {}: {}", path, response.statusCode(), response.body())
            return null
        }
        return response.body()
    }

    /** Apple takes a short-lived JWT signed with the key in place of a client secret. */
    private fun clientSecret(config: Config): String {
        val now = System.currentTimeMillis()
        return JWT.create()
            .withKeyId(config.keyID)
            .withIssuer(config.teamID)
            .withSubject(config.clientID)
            .withAudience("https://appleid.apple.com")
            .withIssuedAt(Date(now))
            .withExpiresAt(Date(now + 5 * 60_000))
            .sign(Algorithm.ECDSA256(null, config.key))
    }

    private fun loadConfig(): Config? {
        val pem =
            System.getenv("APPLE_SIGNIN_KEY")
                ?: System.getenv("APPLE_SIGNIN_KEY_FILE")?.let { runCatching { File(it).readText() }.getOrNull() }
        val keyID = System.getenv("APPLE_SIGNIN_KEY_ID")
        val teamID = System.getenv("APPLE_TEAM_ID") ?: System.getenv("APNS_TEAM_ID")
        if (pem == null || keyID == null || teamID == null) {
            log.info("Sign in with Apple key not configured; Apple tokens won't be revoked")
            return null
        }
        val clientID =
            System.getenv("APPLE_CLIENT_IDS")?.split(",")?.map(String::trim)?.firstOrNull(String::isNotEmpty)
                ?: APPLE_BUNDLE_ID
        val key =
            runCatching {
                    val base64 =
                        pem.replace("\\n", "\n").lines().filterNot { it.startsWith("-----") }.joinToString("")
                    KeyFactory.getInstance("EC")
                        .generatePrivate(PKCS8EncodedKeySpec(Base64.getMimeDecoder().decode(base64)))
                        as ECPrivateKey
                }
                .onFailure { log.warn("APPLE_SIGNIN_KEY isn't a valid .p8 key", it) }
                .getOrNull() ?: return null
        return Config(key, keyID, teamID, clientID)
    }
}
