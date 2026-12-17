package com.bluedragonmc.server.module.minigame

import com.bluedragonmc.server.module.PlayerListModule
import com.bluedragonmc.server.module.GameStateModule
import com.bluedragonmc.server.module.DependsOn
import com.bluedragonmc.server.*
import com.bluedragonmc.server.BRAND_COLOR_PRIMARY_2
import com.bluedragonmc.server.CustomPlayer
import com.bluedragonmc.server.event.GameEvent
import com.bluedragonmc.server.event.PlayerLeaveGameEvent
import com.bluedragonmc.server.module.GameModule
import com.bluedragonmc.server.module.SoftDependsOn
import com.bluedragonmc.server.utils.GameState
import com.bluedragonmc.server.utils.withDecoration
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.TextDecoration
import net.minestom.server.entity.GameMode
import net.minestom.server.entity.Player
import net.minestom.server.event.Event
import net.minestom.server.event.EventNode
import net.minestom.server.event.entity.EntityAttackEvent
import net.minestom.server.event.player.PlayerDeathEvent

/**
 * A simple module to manage spectators in a game.
 *
 * [See Documentation](https://developer.bluedragonmc.com/modules/spectatormodule/)
 */
@SoftDependsOn(TeamModule::class, PlayerResetModule::class)
@DependsOn(GameStateModule::class, PlayerListModule::class)
class SpectatorModule(var spectateOnDeath: Boolean, var spectateOnLeave: Boolean = true) : GameModule() {
    private val spectators = mutableListOf<Player>()
    private lateinit var parent: ModuleHolder

    override suspend fun initialize(parent: ModuleHolder, eventNode: EventNode<Event>) {
        this.parent = parent
        eventNode.addListener(PlayerDeathEvent::class.java) { event ->
            if (state == GameState.INGAME && spectateOnDeath && !isSpectating(event.player)) addSpectator(event.player)
        }
        eventNode.addListener(EntityAttackEvent::class.java) { event ->
            if (event.entity is Player) {
                val player = event.entity as Player
                if (player.gameMode == GameMode.SPECTATOR) {
                    player.spectate(event.target)
                }
            }
        }

        eventNode.addListener(PlayerLeaveGameEvent::class.java) { event ->
            if (spectateOnLeave && state == GameState.INGAME) {
                players.forEach { it.sendMessage(Component.translatable("module.spectator.disconnect", BRAND_COLOR_PRIMARY_2, event.player.name)) }
                addSpectator(event.player, updateDisplayName = false)
            }
        }
    }

    override fun deinitialize() {
        players.forEach(::removeSpectator)
    }

    /**
     * Adds the specified player as a spectator and sets their game mode to spectator.
     * Fires the `StartSpectatingEvent`.
     * When a player is a spectator, they are considered to be "out of the game".
     */
    fun addSpectator(player: Player, updateDisplayName: Boolean = true) {
        spectators.add(player)
        player.gameMode = GameMode.SPECTATOR
        parent.callEvent(StartSpectatingEvent(parent, player))
        if (updateDisplayName) {
            player.displayName = player.name.withDecoration(TextDecoration.STRIKETHROUGH)
        }
    }

    /**
     * Removes the specified player as a spectator.
     * Fires the `StopSpectatingEvent`
     * If `PlayerResetModule` is loaded, changes the player's game mode to the `defaultGameMode`.
     */
    fun removeSpectator(player: Player) {
        spectators.remove(player)
        if (player is CustomPlayer && player.isSpectating) player.stopSpectating()
        if (parent.hasModule<PlayerResetModule>()) player.gameMode = getModule<PlayerResetModule>().defaultGameMode
        parent.callEvent(StopSpectatingEvent(parent, player))

        val teamColor = getModuleOrNull<TeamModule>()?.getTeam(player)?.name?.color()
        (player as CustomPlayer).updateDisplayName(teamColor)
    }

    /**
     * Returns true if the specified player is a spectator, false otherwise.
     */
    fun isSpectating(player: Player): Boolean = spectators.contains(player)

    /**
     * Returns the number of spectators.
     */
    fun spectatorCount() = spectators.size

    /**
     * This event is fired when a player becomes a spectator.
     */
    class StartSpectatingEvent(game: ModuleHolder, val player: Player) : GameEvent(game)

    /**
     * This event is fired when a player stops being a spectator.
     */
    class StopSpectatingEvent(game: ModuleHolder, val player: Player) : GameEvent(game)
}