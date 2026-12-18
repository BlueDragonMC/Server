package com.bluedragonmc.server.event

import com.bluedragonmc.server.*
import net.minestom.server.coordinate.Point
import net.minestom.server.entity.Player
import net.minestom.server.event.trait.PlayerInstanceEvent
import net.minestom.server.instance.Instance
import net.minestom.server.instance.block.Block

class ProjectileBreakBlockEvent(
    game: ModuleHolder,
    private val instance: Instance,
    private val shooter: Player,
    val block: Block,
    val blockPosition: Point
) : CancellableGameEvent(game), PlayerInstanceEvent {
    override fun getPlayer() = shooter
    override fun getInstance() = instance
}