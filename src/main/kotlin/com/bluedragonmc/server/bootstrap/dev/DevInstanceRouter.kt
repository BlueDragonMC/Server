package com.bluedragonmc.server.bootstrap.dev

import com.bluedragonmc.server.CustomPlayer
import com.bluedragonmc.server.Game
import com.bluedragonmc.server.JoinPreparation
import com.bluedragonmc.server.api.Environment
import com.bluedragonmc.server.bootstrap.Bootstrap
import com.bluedragonmc.server.bootstrap.prod.InitialInstanceRouter.DATA_LOAD_FAILED
import com.bluedragonmc.server.game.GameData
import com.bluedragonmc.server.game.GameModes
import com.bluedragonmc.server.module.minigame.SpawnpointModule
import com.bluedragonmc.server.queue.GameLoader
import com.bluedragonmc.server.service.Database
import com.bluedragonmc.server.service.Maps
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.minestom.server.event.Event
import net.minestom.server.event.EventNode
import net.minestom.server.event.player.AsyncPlayerConfigurationEvent
import net.minestom.server.event.player.PlayerDisconnectEvent
import net.minestom.server.event.player.PlayerSpawnEvent
import java.io.File
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds

object DevInstanceRouter : Bootstrap(EnvType.DEVELOPMENT) {

    lateinit var lobby: Game
    private val preparedJoins = ConcurrentHashMap<UUID, JoinPreparation.Ready>()

    override fun hook(eventNode: EventNode<Event>) {

        val worldsFolder = File("worlds/${Environment.defaultGameName}").listFiles()
            ?.filter { it.isDirectory && File(it, "config.yml").isFile }
            ?.minByOrNull { it.name }
            ?: error("No local Polar maps found in worlds/${Environment.defaultGameName}. Expected <map>/config.yml and <map>/world.polar.")
        lobby = runBlocking {
            GameLoader.createNewGame(
                GameData(
                    Environment.defaultGameName,
                    Maps.MapSource(
                        worldsFolder.name,
                        File(worldsFolder, "world.polar").toURI().toString(),
                        File(worldsFolder, "config.yml").readText()
                    ),
                    GameModes.defaultFor(Environment.defaultGameName).id,
                )
            )
        }

        eventNode.addListener(PlayerSpawnEvent::class.java) { event ->
            // When a player logs in and spawns in the lobby, add them to the lobby's player list
            if (event.isFirstSpawn && event.instance == lobby.getInstance()) {
                val preparedJoin = preparedJoins.remove(event.player.uuid) ?: return@addListener
                lobby.addPlayerNow(preparedJoin, event.player, sendPlayer = false)
            }
        }
        eventNode.addListener(PlayerDisconnectEvent::class.java) { event ->
            preparedJoins.remove(event.player.uuid)?.let { preparation ->
                preparation.game.releaseJoin(preparation)
            }
        }
        eventNode.addListener(AsyncPlayerConfigurationEvent::class.java) { event ->
            try {
                runBlocking {
                    withTimeout(5.seconds) {
                        Database.connection.loadDataDocument(event.player as CustomPlayer)
                    }
                }
            } catch (e: Exception) {
                logger.error("Failed to load player data for ${event.player.username}", e)
                event.player.kick(DATA_LOAD_FAILED)
            }

            val preparation = runBlocking { lobby.prepareJoin(event.player) }
            if (preparation is JoinPreparation.Rejected) {
                event.player.kick(preparation.message)
                return@addListener
            }
            preparedJoins[event.player.uuid] = preparation as JoinPreparation.Ready

            // Send the player to the lobby
            event.spawningInstance = lobby.getInstance()
            val spawnpoint =
                lobby.getModuleOrNull<SpawnpointModule>()?.spawnpointProvider?.getSpawnpoint(event.player)
            if (spawnpoint != null) {
                event.player.respawnPoint = spawnpoint
            }
        }
    }
}