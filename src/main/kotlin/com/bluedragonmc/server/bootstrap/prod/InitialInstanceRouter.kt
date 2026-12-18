package com.bluedragonmc.server.bootstrap.prod

import com.bluedragonmc.server.CustomPlayer
import com.bluedragonmc.server.GameRegistry
import com.bluedragonmc.server.JoinPreparation
import com.bluedragonmc.server.api.Environment
import com.bluedragonmc.server.bootstrap.Bootstrap
import com.bluedragonmc.server.logging.LogContext
import com.bluedragonmc.server.module.instance.InstanceModule
import com.bluedragonmc.server.module.minigame.SpawnpointModule
import com.bluedragonmc.server.service.Database
import com.bluedragonmc.server.service.Messaging
import com.bluedragonmc.server.utils.RpcErrors
import kotlinx.coroutines.*
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.minestom.server.MinecraftServer
import net.minestom.server.event.Event
import net.minestom.server.event.EventNode
import net.minestom.server.event.player.AsyncPlayerConfigurationEvent
import net.minestom.server.event.player.PlayerDisconnectEvent
import net.minestom.server.event.player.PlayerSpawnEvent
import net.minestom.server.timer.Task
import net.minestom.server.timer.TaskSchedule
import kotlin.time.Duration.Companion.milliseconds

object InitialInstanceRouter : Bootstrap(EnvType.PRODUCTION) {

    private val INVALID_WORLD =
        Component.text("Couldn't find which world to put you in! (Invalid world name)", NamedTextColor.RED)
    private val INSTANCE_NOT_REGISTERED =
        Component.text("Couldn't find which world to put you in! (Destination not ready)", NamedTextColor.RED)
    private val HANDSHAKE_FAILED =
        Component.text("Couldn't find which world to put you in! (Handshake failed)", NamedTextColor.RED)
    private val LOAD_TIMED_OUT =
        Component.text("There was a problem joining the server! (Configuration timed out)", NamedTextColor.RED)
    internal val DATA_LOAD_FAILED =
        Component.text("Failed to load your player data!", NamedTextColor.RED)

    override fun hook(eventNode: EventNode<Event>) {
        MinecraftServer.getGlobalEventHandler().addListener(AsyncPlayerConfigurationEvent::class.java) { event ->
            runBlocking {
                if (!event.isFirstConfig) {
                    // We only want to handle player logins here
                    return@runBlocking
                }

                if (ServerLifecycle.isDraining()) {
                    LogContext.with(LogContext.player(event.player)) {
                        logger.warn("Rejecting login for ${event.player.username} because the server is draining.")
                    }
                    event.player.kick(Component.translatable("server.shutdown.kick").color(NamedTextColor.RED))
                    return@runBlocking
                }

                val dataLoadJob = Database.IO.async {
                    // Load player data from the database
                    withTimeout(5000.milliseconds) {
                        Database.connection.loadDataDocument(event.player as CustomPlayer)
                    }
                }

                val getDestinationJob = Messaging.IO.async {
                    // Find the game that the player requested to join
                    withTimeout(5000.milliseconds) {
                        Messaging.outgoing.getDestination(event.player.uuid)
                    }
                }

                // After starting both jobs, wait for them to complete

                try {
                    dataLoadJob.await()
                } catch (_: TimeoutCancellationException) {
                    logger.warn("Timed out loading player data for ${event.player.username}")
                    event.player.kick(DATA_LOAD_FAILED)
                    return@runBlocking
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.error("Failed to load player data for ${event.player.username}", e)
                    event.player.kick(DATA_LOAD_FAILED)
                    return@runBlocking
                }

                val destination = try {
                    getDestinationJob.await()
                } catch (_: TimeoutCancellationException) {
                    logger.warn("Timed out determining the destination for ${event.player.username}")
                    event.player.kick(HANDSHAKE_FAILED)
                    return@runBlocking
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    RpcErrors.log("Failed to determine destination for ${event.player.username}", e, logger)
                    event.player.kick(HANDSHAKE_FAILED)
                    return@runBlocking
                }

                // Using the destination string, find the player's desired game

                val game = if (!destination.isNullOrBlank()) {
                    GameRegistry.findGame(destination)
                } else {
                    LogContext.with(LogContext.player(event.player)) {
                        logger.warn("Invalid destination ('$destination') supplied for player ${event.player.username}, sending to Lobby.")
                    }
                    // If no destination was found, send the player to a lobby.
                    GameRegistry.games.find { it.data.name.equals(Environment.defaultGameName, ignoreCase = true) }
                }

                if (game == null) {
                    LogContext.with(LogContext.player(event.player)) {
                        logger.warn("No instance found for ${event.player.username} to join (destination: '$destination')!")
                    }
                    if (!destination.isNullOrBlank()) {
                        Messaging.IO.launch {
                            Messaging.outgoing.notifyInstanceRemoved(destination)
                        }
                    }
                    event.player.kick(INVALID_WORLD)
                    return@runBlocking
                }

                val preparedJoin = when (val preparation = game.prepareJoin(event.player)) {
                    is JoinPreparation.Rejected -> {
                        LogContext.with(LogContext.player(event.player) + LogContext.game(game)) {
                            logger.info("Rejected login for ${event.player.username} by game '${game.id}'.")
                        }
                        event.player.kick(preparation.message)
                        return@runBlocking
                    }
                    is JoinPreparation.Ready -> preparation
                }

                // Spawn the player in the game's spawning instance

                val instance = game.getModule<InstanceModule>().getSpawningInstance(event.player)
                if (!instance.isRegistered) {
                    LogContext.with(LogContext.player(event.player)) {
                        logger.warn("Tried to send ${event.player.username} to an unregistered instance!")
                    }
                    game.releaseJoin(preparedJoin)
                    event.player.kick(INSTANCE_NOT_REGISTERED)
                    return@runBlocking
                }

                val gameId = game.id
                val player = event.player
                LogContext.with(
                    LogContext.player(player) + LogContext.game(game, instance)
                ) {
                    logger.info("Spawning player ${player.username} in game '$gameId' and instance '${instance.uuid}'")
                }
                event.spawningInstance = instance

                if (game.hasModule<SpawnpointModule>()) {
                    // Force the player to spawn at their spawnpoint
                    player.respawnPoint =
                        game.getModule<SpawnpointModule>().spawnpointProvider.getSpawnpoint(player)
                }

                var timeoutTask: Task? = null
                val spawnListenerNode = EventNode.all("initial-instance-router-${player.uuid}")
                spawnListenerNode.priority = 1 // Run after the game's event node

                fun cleanupSpawnListener() {
                    MinecraftServer.getGlobalEventHandler().removeChild(spawnListenerNode)
                    timeoutTask?.cancel()
                }

                spawnListenerNode.addListener(PlayerSpawnEvent::class.java) { spawnEvent ->
                    if (spawnEvent.player != player || !spawnEvent.isFirstSpawn) return@addListener
                    cleanupSpawnListener()
                    val currentGame = GameRegistry.findGame(gameId)
                    if (currentGame == null) {
                        // The game ended while the player was spawning.
                        preparedJoin.game.releaseJoin(preparedJoin)
                        player.kick(INSTANCE_NOT_REGISTERED)
                        return@addListener
                    }
                    currentGame.addPlayerNow(preparedJoin, player, sendPlayer = false)
                }
                spawnListenerNode.addListener(PlayerDisconnectEvent::class.java) { disconnectEvent ->
                    if (disconnectEvent.player != player) return@addListener
                    cleanupSpawnListener()
                    preparedJoin.game.releaseJoin(preparedJoin)
                }
                MinecraftServer.getGlobalEventHandler().addChild(spawnListenerNode)

                timeoutTask = MinecraftServer.getSchedulerManager().buildTask {
                    cleanupSpawnListener()
                    preparedJoin.game.releaseJoin(preparedJoin)
                    player.kick(LOAD_TIMED_OUT)
                }.delay(TaskSchedule.seconds(10)).schedule()

                Messaging.IO.launch {
                    Messaging.outgoing.playerTransfer(player, gameId)
                }
            }
        }
    }
}
