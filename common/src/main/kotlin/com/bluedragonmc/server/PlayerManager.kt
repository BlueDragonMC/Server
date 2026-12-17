package com.bluedragonmc.server

import com.bluedragonmc.server.api.Environment
import com.bluedragonmc.server.event.AsyncPlayerPreJoinGameEvent
import com.bluedragonmc.server.event.PlayerJoinGameEvent
import com.bluedragonmc.server.event.PlayerLeaveGameEvent
import com.bluedragonmc.server.module.instance.InstanceModule
import com.bluedragonmc.server.module.minigame.SpawnpointModule
import kotlinx.coroutines.suspendCancellableCoroutine
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.minestom.server.entity.Player
import net.minestom.server.instance.Instance
import net.minestom.server.utils.async.AsyncUtils
import org.slf4j.LoggerFactory
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Owns the roster of players in a single [Game] and handles adding,
 * removing, and teleporting them.
 */
class PlayerManager(private val game: Game) {

    private val logger = LoggerFactory.getLogger(PlayerManager::class.java)

    private val _players: MutableList<Player> = CopyOnWriteArrayList()
    val players: List<Player> = _players

    private val slotLock = Any()
    private var reservedSlots = 0

    internal fun tryReserveSlot(): Boolean = synchronized(slotLock) {
        if (_players.size + reservedSlots >= game.maxPlayers) return false
        reservedSlots++
        true
    }

    internal fun releaseReservedSlot() = synchronized(slotLock) {
        check(reservedSlots > 0) { "No join slot reserved" }
        reservedSlots--
    }

    internal fun releaseReservedSlot(preparation: JoinPreparation.Ready) {
        check(preparation.game === game) { "Join preparation belongs to a different game" }
        synchronized(slotLock) {
            if (preparation.consumeSlot()) {
                check(reservedSlots > 0) { "No join slot reserved" }
                reservedSlots--
            }
        }
    }

    suspend fun checkJoin(player: Player): AsyncPlayerPreJoinGameEvent {
        val event = AsyncPlayerPreJoinGameEvent(player, game)

        suspendCancellableCoroutine { cont ->
            val thread = Thread.startVirtualThread {
                try {
                    game.callEvent(event)
                    if (cont.isActive) cont.resume(Unit)
                } catch (e: Throwable) {
                    if (cont.isActive) cont.resumeWithException(e)
                }
            }
            cont.invokeOnCancellation { thread.interrupt() }
        }
        return event
    }

    internal fun add(
        preparation: JoinPreparation.Ready,
        player: Player,
        sendPlayer: Boolean,
    ): CompletableFuture<Instance> {
        check(preparation.game === game) { "Join preparation belongs to a different game" }
        GameRegistry.findGame(player)?.roster?.remove(player)
        synchronized(slotLock) {
            check(preparation.consumeSlot()) { "Join preparation has already been used or released" }
            check(reservedSlots > 0) { "No join slot reserved for commit" }
            reservedSlots--
            _players.add(player)
        }
        if (sendPlayer && (player.instance == null || !game.ownsInstance(player.instance!!))) {
            try {
                return sendToInstance(player).whenComplete { _, throwable ->
                    val cancelled = throwable is CancellationException || throwable?.cause is CancellationException
                    if (!cancelled) game.callEvent(PlayerJoinGameEvent(player, game))
                }
            } catch (e: Throwable) {
                logger.error("Failed to send ${player.username} to an instance", e)
                player.sendMessage(
                    Component.translatable(
                        "queue.error_sending", NamedTextColor.RED,
                        Component.translatable("queue.error.internal_server_error", NamedTextColor.DARK_GRAY)
                    )
                )
                Environment.queue.queue(player, Environment.defaultGameName)
                return AsyncUtils.empty()
            }
        }
        game.callEvent(PlayerJoinGameEvent(player, game))
        return AsyncUtils.empty()
    }

    fun remove(player: Player) {
        _players.remove(player)
        game.callEvent(PlayerLeaveGameEvent(game, player))
    }

    fun removeDisconnected() {
        _players.removeIf { player -> !player.isOnline }
    }

    fun clear() {
        while (players.isNotEmpty()) remove(players.first())
    }

    fun sendToInstance(player: Player): CompletableFuture<Instance> {
        val instance = game.getModule<InstanceModule>().getSpawningInstance(player)
        if (game.hasModule<SpawnpointModule>()) {
            val spawnpoint = game.getModule<SpawnpointModule>().spawnpointProvider.getSpawnpoint(player)
            return player.setInstance(instance, spawnpoint).thenApply { instance }
        }
        return player.setInstance(instance).thenApply { instance }
    }
}
