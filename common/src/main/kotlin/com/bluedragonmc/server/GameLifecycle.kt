package com.bluedragonmc.server

import com.bluedragonmc.server.api.Environment
import com.bluedragonmc.server.event.GameStateChangedEvent
import com.bluedragonmc.server.event.GameStatePreChangedEvent
import com.bluedragonmc.server.game.GameRequest
import com.bluedragonmc.server.logging.LogContext
import com.bluedragonmc.server.utils.GameState
import com.bluedragonmc.server.utils.InstanceUtils
import com.bluedragonmc.server.utils.RpcErrors
import kotlinx.coroutines.Job
import net.minestom.server.MinecraftServer
import net.minestom.server.instance.Instance
import net.minestom.server.timer.ExecutionType
import net.minestom.server.timer.TaskSchedule
import org.slf4j.LoggerFactory
import java.time.Duration

/**
 * Manages the lifecycle and [GameState] of a single [Game].
 */
class GameLifecycle(private val game: Game) {

    private val logger = LoggerFactory.getLogger(GameLifecycle::class.java)

    private val creationTime = System.currentTimeMillis()

    private val lock = Any()
    private var phase: Phase = Phase.New

    private sealed interface Phase {
        data object New : Phase
        data class Initializing(
            val job: Job,
            val pendingEnd: EndRequest? = null,
        ) : Phase
        data object Active : Phase
        data object Ended : Phase
    }

    private data class EndRequest(val queueAllPlayers: Boolean)

    var state: GameState = GameState.SERVER_STARTING
        set(value) {
            val oldState = field
            game.callCancellable(GameStatePreChangedEvent(game, value)) {
                field = value
                game.callEvent(GameStateChangedEvent(game, oldState, value))
            }
        }

    fun isInactive(): Boolean {
        // Games with players are always considered active
        if (game.players.isNotEmpty()) return false
        // Games without players are always inactive after 5 minutes
        return System.currentTimeMillis() - creationTime >= 1_000 * 60 * 5
    }

    /**
     * Returns true if the game has ended or is waiting for initialization to finish before
     * tearing down.
     */
    fun isEndingOrEnded(): Boolean = synchronized(lock) {
        phase == Phase.Ended || (phase as? Phase.Initializing)?.pendingEnd != null
    }

    fun beginInitialization(job: Job) {
        synchronized(lock) {
            when (phase) {
                Phase.New -> phase = Phase.Initializing(job)
                is Phase.Initializing -> error("Game ${game.id} is already initializing")
                Phase.Active, Phase.Ended -> error("Game ${game.id} has already ended or initialized")
            }
        }
    }

    /**
     * Marks initialization as finished. If the game was ended while initializing, it is torn
     * down and this returns true.
     */
    fun finishInitialization(): Boolean {
        val pendingEnd = synchronized(lock) {
            val current = phase as? Phase.Initializing
                ?: error("Game ${game.id} is not initializing")
            val pending = current.pendingEnd
            phase = if (pending == null) Phase.Active else Phase.Ended
            pending
        }

        if (pendingEnd == null) return false
        teardown(pendingEnd, TaskSchedule.duration(Duration.ofSeconds(10)))
        return true
    }

    fun endLater(delay: Duration = Duration.ZERO) {
        state = GameState.ENDING
        GameRegistry.remove(game)
        MinecraftServer.getSchedulerManager().buildTask {
            game.endGame()
        }.delay(delay).schedule()
    }

    fun end(queueAllPlayers: Boolean = true) {
        val endAfterInitialization = synchronized(lock) {
            when (val current = phase) {
                Phase.New, Phase.Active -> {
                    phase = Phase.Ended
                    null
                }
                is Phase.Initializing -> {
                    val pending = current.pendingEnd
                    phase = current.copy(
                        pendingEnd = EndRequest((pending?.queueAllPlayers == true) || queueAllPlayers)
                    )
                    current.job to (pending == null)
                }
                Phase.Ended -> return
            }
        }

        if (endAfterInitialization != null) { // (true if the game was still initializing when end() was called)
            // Cancel the game's initialization. The next time it hits a suspension point/cancellation check,
            // initialize() will throw a CancellationException and the teardown will run in abortInitialization.
            val [job, notifyEnding] = endAfterInitialization
            job.cancel()
            if (notifyEnding) {
                game.recorder.log()
                state = GameState.ENDING
            }
            game.cancelTasks()
            game.modules.forEach { it.cancelTasks() }
            return
        }

        // If we've reached this point, then the phase was New or Active before entering this method.
        // End the game and tear it down now.
        try {
            game.recorder.log()
            state = GameState.ENDING
        } finally {
            teardown(EndRequest(queueAllPlayers), TaskSchedule.duration(Duration.ofSeconds(10)))
        }
    }

    /**
     * Cleans up a game in response to a failure or cancellation during [Game.init].
     */
    fun abortInitialization() {
        val pendingEnd = synchronized(lock) {
            val current = phase as? Phase.Initializing ?: return
            phase = Phase.Ended
            current.pendingEnd
        }

        if (pendingEnd != null) {
            teardown(pendingEnd, TaskSchedule.duration(Duration.ofSeconds(10)))
        } else {
            teardown(EndRequest(queueAllPlayers = false), TaskSchedule.nextTick())
        }
    }

    /**
     * Releases all resources owned by a game.
     */
    private fun teardown(endRequest: EndRequest, instanceRemovalDelay: TaskSchedule) {
        GameMetrics.recordGameEnded(System.currentTimeMillis() - creationTime)
        val instancesToRemove = try {
            game.getOwnedInstances()
        } catch (e: Exception) {
            LogContext.with(LogContext.game(game)) {
                logger.warn("Could not collect instances owned by game ${game.id}", e)
            }
            emptyList()
        }

        GameRegistry.remove(game)

        // the NotifyInstanceRemovedMessage is published when the MessagingModule is unregistered

        // Unregister modules in reverse registration order. Provider modules (players,
        // state, info, events) are registered first, so they need to remain available
        // while the other modules deinitialize.
        for (module in game.modules.toList().asReversed()) {
            if (!game.modules.contains(module)) continue
            try {
                game.unregister(module)
            } catch (e: Exception) {
                LogContext.with(LogContext.game(game)) {
                    logger.warn(
                        "Failed to unregister module ${module::class.simpleName} of game ${game.id}",
                        e
                    )
                }
            }
        }

        if (endRequest.queueAllPlayers) {
            try {
                val request = GameRequest(game.data.name, game.data.mode)
                Environment.queue.bulkEnqueue(game.players.map { it to request })
            } catch (e: Exception) {
                LogContext.with(LogContext.game(game)) {
                    RpcErrors.log("Failed to queue players from game ${game.id}", e, logger)
                }
            }
        }

        scheduleInstanceRemoval(instancesToRemove, instanceRemovalDelay)

        game.roster.clear()
        game.events.detach()
    }

    private fun scheduleInstanceRemoval(instances: List<Instance>, delay: TaskSchedule) {
        if (instances.isEmpty()) return

        val gameId = game.id
        val logger = logger
        MinecraftServer.getSchedulerManager().buildTask {
            instances.forEach { instance ->
                if (!instance.isRegistered) return@forEach
                logger.info("Forcefully unregistering instance ${instance.uuid}...")
                try {
                    InstanceUtils.forceUnregisterInstance(instance)
                } catch (e: Exception) {
                    logger.warn("Failed to unregister instance ${instance.uuid} of game $gameId", e)
                }
            }
        }.executionType(ExecutionType.TICK_START).delay(delay).schedule()
    }
}
