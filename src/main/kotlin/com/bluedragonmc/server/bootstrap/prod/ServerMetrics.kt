package com.bluedragonmc.server.bootstrap.prod

import com.bluedragonmc.server.GameMetrics
import com.bluedragonmc.server.GameRegistry
import com.bluedragonmc.server.bootstrap.Bootstrap
import com.bluedragonmc.server.queue.GameLoader
import com.bluedragonmc.server.utils.GameState
import io.prometheus.metrics.core.metrics.Counter
import io.prometheus.metrics.core.metrics.Gauge
import io.prometheus.metrics.core.metrics.Histogram
import io.prometheus.metrics.exporter.httpserver.HTTPServer
import net.minestom.server.MinecraftServer
import net.minestom.server.event.Event
import net.minestom.server.event.EventNode
import net.minestom.server.event.server.ServerTickMonitorEvent
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Exposes application-level Prometheus metrics for the game server on a dedicated port.
 */
object ServerMetrics : Bootstrap(EnvType.PRODUCTION) {

    private val metricsPort =
        (System.getenv("BLUEDRAGON_METRICS_PORT")?.toIntOrNull() ?: 9405).coerceIn(1, 65535)
    private val tickTimeoutMs =
        System.getenv("BLUEDRAGON_TICK_TIMEOUT_MS")?.toLongOrNull()?.coerceAtLeast(1) ?: 100L

    private val playersOnline = Gauge.builder()
        .name("bluedragon_players_online")
        .help("Number of online players")
        .register()

    private val gamesActive = Gauge.builder()
        .name("bluedragon_games_active")
        .help("Number of active games")
        .register()

    private val gamesByState = Gauge.builder()
        .name("bluedragon_games_by_state")
        .help("Number of active games by state")
        .labelNames("state")
        .register()

    private val gamesByType = Gauge.builder()
        .name("bluedragon_games_by_type")
        .help("Number of active games by game type")
        .labelNames("game")
        .register()

    private val instancesLoaded = Gauge.builder()
        .name("bluedragon_instances_loaded")
        .help("Number of loaded Minestom instances")
        .register()

    private val draining = Gauge.builder()
        .name("bluedragon_draining")
        .help("Whether the server is draining (1 = draining, 0 = normal)")
        .register()

    private val tickDuration = Histogram.builder()
        .name("bluedragon_tick_duration_seconds")
        .help("Time spent processing a Minecraft server tick")
        .classicUpperBounds(0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1.0, 2.5)
        .register()

    private val tickTimeouts = Counter.builder()
        .name("bluedragon_tick_timeouts_total")
        .help("Number of ticks exceeding the configured tick timeout")
        .register()

    private val gamesStarted = Counter.builder()
        .name("bluedragon_games_started_total")
        .help("Total number of games started")
        .register()

    private val gamesEnded = Counter.builder()
        .name("bluedragon_games_ended_total")
        .help("Total number of games ended")
        .register()

    private val gameInitializationFailures = Counter.builder()
        .name("bluedragon_game_initialization_failures_total")
        .help("Total number of game initialization failures")
        .register()

    private val gameDurationSecondsTotal = Counter.builder()
        .name("bluedragon_game_duration_seconds_total")
        .help("Total lifecycle duration of ended games in seconds")
        .register()

    private val lastGamesStarted = AtomicLong(0L)
    private val lastGamesEnded = AtomicLong(0L)
    private val lastGameInitializationFailures = AtomicLong(0L)
    private val lastGameDurationMillis = AtomicLong(0L)

    @Volatile
    private var httpServer: HTTPServer? = null

    private val updater: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "server-metrics-updater").apply { isDaemon = true }
        }

    override fun hook(eventNode: EventNode<Event>) {
        // Initialize fixed label sets so every state/type is present from the start.
        GameState.entries.forEach { gamesByState.labelValues(it.name).set(0.0) }
        GameLoader.gameNames.forEach { gamesByType.labelValues(it).set(0.0) }

        eventNode.addListener(ServerTickMonitorEvent::class.java) { event ->
            val tickMs = event.tickMonitor.tickTime
            tickDuration.observe(tickMs / 1000.0)
            if (tickMs > tickTimeoutMs) {
                tickTimeouts.inc()
            }
        }

        try {
            httpServer = HTTPServer.builder()
                .hostname("0.0.0.0")
                .port(metricsPort)
                .buildAndStart()
            logger.info("Server metrics endpoint listening on port $metricsPort")
            Runtime.getRuntime().addShutdownHook(Thread(::stop, "server-metrics-shutdown"))
            updater.scheduleWithFixedDelay(::updateMetrics, 0, 5, TimeUnit.SECONDS)
        } catch (e: Exception) {
            logger.error("Failed to start server metrics endpoint on port $metricsPort", e)
            throw e
        }
    }

    private fun updateMetrics() {
        try {
            playersOnline.set(MinecraftServer.getConnectionManager().onlinePlayers.size.toDouble())
            gamesActive.set(GameRegistry.games.size.toDouble())

            val stateCounts = GameState.entries.associateWith { 0 }.toMutableMap()
            val typeCounts = GameLoader.gameNames.associateWith { 0 }.toMutableMap()
            for (game in GameRegistry.games) {
                stateCounts.merge(game.state, 1, Int::plus)
                typeCounts.merge(game.data.name, 1, Int::plus)
            }
            stateCounts.forEach { (state, count) -> gamesByState.labelValues(state.name).set(count.toDouble()) }
            typeCounts.forEach { (type, count) -> gamesByType.labelValues(type).set(count.toDouble()) }

            instancesLoaded.set(MinecraftServer.getInstanceManager().instances.size.toDouble())
            draining.set(if (ServerLifecycle.isDraining()) 1.0 else 0.0)

            val started = GameMetrics.gamesStarted.get()
            val ended = GameMetrics.gamesEnded.get()
            val failures = GameMetrics.gameInitializationFailures.get()
            val durationMillis = GameMetrics.gameDurationMillisTotal.get()
            gamesStarted.inc((started - lastGamesStarted.getAndSet(started)).toDouble())
            gamesEnded.inc((ended - lastGamesEnded.getAndSet(ended)).toDouble())
            gameInitializationFailures.inc((failures - lastGameInitializationFailures.getAndSet(failures)).toDouble())
            gameDurationSecondsTotal.inc((durationMillis - lastGameDurationMillis.getAndSet(durationMillis)) / 1000.0)
        } catch (e: Throwable) {
            logger.error("Error while updating server metrics", e)
        }
    }

    private fun stop() {
        updater.shutdownNow()
        runCatching { httpServer?.close() }
        httpServer = null
    }
}
