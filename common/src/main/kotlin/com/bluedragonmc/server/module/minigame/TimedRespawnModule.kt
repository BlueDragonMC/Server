package com.bluedragonmc.server.module.minigame

import com.bluedragonmc.server.*
import com.bluedragonmc.server.event.GameEvent
import com.bluedragonmc.server.module.DependsOn
import com.bluedragonmc.server.module.GameModule
import com.bluedragonmc.server.module.SoftDependsOn
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.title.Title
import net.minestom.server.entity.GameMode
import net.minestom.server.entity.Player
import net.minestom.server.event.Event
import net.minestom.server.event.EventNode
import net.minestom.server.event.player.PlayerDeathEvent
import java.time.Duration

/**
 * Automatically respawns players after a short delay.
 *
 * [See Documentation](https://developer.bluedragonmc.com/modules/timedrespawnmodule/)
 */
@DependsOn(SpectatorModule::class)
@SoftDependsOn(PlayerResetModule::class)
class TimedRespawnModule(private val seconds: Int = 5) : GameModule() {
    override suspend fun initialize(parent: ModuleHolder, eventNode: EventNode<Event>) {
        eventNode.addListener(PlayerDeathEvent::class.java) { event ->
            buildTask {
                if (getModule<SpectatorModule>().isSpectating(event.player)) return@buildTask
                event.player.respawn()
                event.player.gameMode = GameMode.SPECTATOR
                event.player.showTitle(
                    Title.title(
                        Component.translatable("module.respawn.title", NamedTextColor.RED),
                        Component.translatable("module.respawn.subtitle", NamedTextColor.RED, Component.text(seconds))
                    )
                )
                buildTask {
                    parent.callEvent(TimedRespawnEvent(parent, event.player))
                    if (parent.hasModule<PlayerResetModule>()) {
                        val mode = getModule<PlayerResetModule>().defaultGameMode
                        if (mode != null) event.player.gameMode = mode
                    }
                    event.player.teleport(event.player.respawnPoint)
                }.delay(Duration.ofSeconds(seconds.toLong())).schedule()
            }.delay(Duration.ofMillis(20)).schedule()
        }
    }

    class TimedRespawnEvent(game: ModuleHolder, val player: Player) : GameEvent(game)
}