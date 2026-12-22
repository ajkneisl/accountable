import api.Error
import api.MultiError
import api.initDb
import api.toUUIDOrNull
import auth.JwtConfig
import auth.authRoutes
import auth.mfaRoutes
import dev.hayden.KHealth
import features.competition.competitionRoutes
import features.dashboard.dashboardRoutes
import features.goals.goalRoutes
import features.habits.habitRoutes
import features.streak.streakRoutes
import integrations.api.IntegrationRefreshWorker
import integrations.api.integrationRoutes
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.jwt.jwt
import io.ktor.server.engine.embeddedServer
import io.ktor.server.http.content.react
import io.ktor.server.http.content.singlePageApplication
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.compression.Compression
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.cors.routing.CORS
import io.ktor.server.plugins.defaultheaders.DefaultHeaders
import io.ktor.server.plugins.doublereceive.DoubleReceive
import io.ktor.server.plugins.requestvalidation.RequestValidation
import io.ktor.server.plugins.requestvalidation.RequestValidationException
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.ContentTransformationException
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.uri
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import features.feed.feedRoutes
import features.moderation.adminRoutes
import features.feedback.feedbackRoutes
import features.moderation.reportRoutes
import notifications.NotificationWorker
import notifications.notificationRoutes
import user.Activity
import user.avatarRoutes
import user.userRoutes

private const val APP_VERSION = "1.0.0-SNAPSHOT"

fun main() {
    embeddedServer(factory = Netty, port = 8080, host = "0.0.0.0", module = Application::rootModule)
        .start(wait = true)
}

fun Application.rootModule() {
    initDb()
    configureModule()
    // Daily 11pm (per-user-local) refresh of integrations; tied to the application lifecycle.
    IntegrationRefreshWorker.start(this)
    // Scheduled per-user-local notifications; a no-op unless APNs is configured.
    NotificationWorker.start(this)
}

private suspend fun ApplicationCall.respondBadBody() =
    respond(HttpStatusCode.BadRequest, Error.ErrorBody("There was an issue with your request body."))

fun Application.configureModule() {
    install(DefaultHeaders)
    install(CallLogging)
    install(Compression)
    install(DoubleReceive)
    install(CORS) {
        anyHost()
        anyMethod()
        allowHeaders { true }
        allowNonSimpleContentTypes = true
    }

    install(ContentNegotiation) {
        json(
            Json {
                prettyPrint = true
                isLenient = true
                ignoreUnknownKeys = true
                encodeDefaults = true
            }
        )
    }

    install(RequestValidation)

    install(Authentication) {
        jwt("jwt") {
            realm = JwtConfig.REALM
            verifier(JwtConfig.verifier)
            validate { credential ->
                val payload = credential.payload
                val allowed =
                    when (payload.getClaim(JwtConfig.SCOPE_CLAIM).asString()) {
                        // A normal session's token.
                        null -> true
                        // A billboard link's token can look, but never change anything.
                        JwtConfig.DISPLAY_SCOPE -> request.httpMethod == HttpMethod.Get
                        // The Screen Time extension's token can post totals, and nothing else.
                        JwtConfig.SCREEN_TIME_SCOPE ->
                            request.httpMethod == HttpMethod.Post &&
                                request.path() == JwtConfig.SCREEN_TIME_IMPORT_PATH
                        else -> false
                    }
                if (allowed && !payload.subject.isNullOrBlank()) {
                    // Only a person's own session counts as them being active: a billboard polls
                    // on its own, and the Screen Time extension posts in the background.
                    if (payload.getClaim(JwtConfig.SCOPE_CLAIM).asString() == null) {
                        payload.subject.toUUIDOrNull()?.let {
                            Activity.touch(it)
                        }
                    }
                    JWTPrincipal(payload)
                } else {
                    null
                }
            }
        }
    }

    install(StatusPages) {
        exception<Error> { call, cause ->
            call.respond(HttpStatusCode.fromValue(cause.statusCode), Error.ErrorBody(cause.message))
        }

        // What receiving a missing, malformed or wrong kind of body throws. Not every
        // SerializationException: one of ours failing to read its own data is a 500.
        exception<BadRequestException> { call, _ -> call.respondBadBody() }
        exception<ContentTransformationException> { call, _ -> call.respondBadBody() }

        exception<RequestValidationException> { call, cause ->
            call.respond(HttpStatusCode.BadRequest, MultiError.MultiErrorBody(cause.reasons))
        }

        exception<MultiError> { call, cause ->
            call.respond(
                HttpStatusCode.fromValue(cause.statusCode),
                MultiError.MultiErrorBody(cause.messages),
            )
        }

        exception<Throwable> { call, cause ->
            // Unexpected, so it's logged. The message can name tables, hosts or IDs, so it never
            // goes in the response; anything meant for the user is an [Error].
            call.application.environment.log.error(
                "Unhandled error on {} {}",
                call.request.httpMethod.value,
                call.request.uri,
                cause,
            )
            call.respond(
                HttpStatusCode.InternalServerError,
                Error.ErrorBody("Something went wrong on our end. Try again."),
            )
        }
    }

    install(KHealth)

    routing {
        get("/") { singlePageApplication { react("dist") } }

        route("/api") {
            // GET /api/version
            get("/version") {
                call.respond("Accountable v1.0.0")
            }

            authRoutes()
            mfaRoutes()
            userRoutes()
            avatarRoutes()
            integrationRoutes()
            goalRoutes()
            habitRoutes()
            streakRoutes()
            competitionRoutes()
            dashboardRoutes()
            feedRoutes()
            reportRoutes()
            feedbackRoutes()
            adminRoutes()
            notificationRoutes()
        }
    }
}
