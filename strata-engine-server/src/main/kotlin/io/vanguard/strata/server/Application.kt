package io.vanguard.strata.server

import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.bearer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.callid.CallId
import io.ktor.server.plugins.callid.callIdMdc
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import io.vanguard.strata.contracts.ApiErrorResponse
import io.vanguard.strata.contracts.ApiRoutes
import io.vanguard.strata.contracts.StrataClock
import io.vanguard.strata.contracts.SystemStrataClock
import io.vanguard.strata.server.config.ServerConfig
import io.vanguard.strata.server.db.DataSeeder
import io.vanguard.strata.server.db.DatabaseFactory
import io.vanguard.strata.server.db.StrataRepositories
import io.vanguard.strata.server.media.MediaStorageService
import io.vanguard.strata.server.routes.TelemetryHub
import io.vanguard.strata.server.routes.strataRoutes
import io.vanguard.strata.server.security.AuthService
import io.vanguard.strata.server.security.PureKotlinPasswordHasher
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.koin.core.KoinApplication
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import org.slf4j.event.Level
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

private const val WS_PING_SECONDS = 15L
private const val WS_TIMEOUT_SECONDS = 30L

fun main() {
    val config = ServerConfig.fromEnvironment()
    embeddedServer(Netty, port = config.port, host = "0.0.0.0") {
        configureStrataServer(config)
    }.start(wait = true)
}

fun Application.configureStrataServer(
    config: ServerConfig = ServerConfig.fromEnvironment(),
    clock: StrataClock = SystemStrataClock()
) {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }

    val koin = createServerKoin(config, clock, json).koin
    val databaseFactory = koin.get<DatabaseFactory>()
    val repositories = koin.get<StrataRepositories>()
    val authService = koin.get<AuthService>()
    val mediaStorageService = koin.get<MediaStorageService>()
    val telemetryHub = koin.get<TelemetryHub>()
    val seeder = koin.get<DataSeeder>()

    databaseFactory.migrateSchema()
    runBlocking { seeder.seedIfEmpty() }

    installServerPlugins(json, authService)

    routing {
        strataRoutes(
            databaseFactory = databaseFactory,
            repositories = repositories,
            authService = authService,
            mediaStorageService = mediaStorageService,
            telemetryHub = telemetryHub,
            clock = clock,
            json = json
        )
    }
}

private fun Application.installServerPlugins(json: Json, authService: AuthService) {
    install(CallId) {
        header(ApiRoutes.HEADER_REQUEST_ID)
        generate { UUID.randomUUID().toString() }
        verify { it.isNotBlank() }
    }
    install(CallLogging) {
        level = Level.INFO
        callIdMdc("requestId")
    }
    install(ContentNegotiation) {
        json(json)
    }
    install(WebSockets) {
        pingPeriod = WS_PING_SECONDS.seconds
        timeout = WS_TIMEOUT_SECONDS.seconds
    }
    install(StatusPages) {
        exception<BadRequestException> { call, cause ->
            call.respond(
                HttpStatusCode.BadRequest,
                ApiErrorResponse("BAD_REQUEST", cause.message ?: "Malformed request payload")
            )
        }
        exception<SerializationException> { call, cause ->
            call.respond(
                HttpStatusCode.BadRequest,
                ApiErrorResponse("SERIALIZATION_ERROR", cause.message ?: "Invalid JSON payload")
            )
        }
    }
    install(Authentication) {
        bearer("strata-jwt") {
            authenticate { credential ->
                authService.verifyAccessToken(credential.token)
            }
        }
    }
}

private fun createServerKoin(
    config: ServerConfig,
    clock: StrataClock,
    json: Json
): KoinApplication {
    runCatching { stopKoin() }
    return startKoin {
        modules(
            module {
                single { config }
                single { clock }
                single { json }
                single { DatabaseFactory(get(), get()) }
                single { StrataRepositories(get<DatabaseFactory>().database, get(), get()) }
                single { PureKotlinPasswordHasher() }
                single { AuthService(get(), get(), get(), get(), get()) }
                single { MediaStorageService(get<ServerConfig>().mediaStorageDir, get()) }
                single { DataSeeder(get(), get()) }
                single { TelemetryHub() }
            }
        )
    }
}
