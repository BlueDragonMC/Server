package com.bluedragonmc.server.module.vanilla

import com.bluedragonmc.server.*
import com.bluedragonmc.server.module.GameModule
import net.minestom.server.entity.GameMode
import net.minestom.server.entity.Player
import net.minestom.server.event.Event
import net.minestom.server.event.EventNode
import net.minestom.server.event.item.PickupItemEvent

/**
 * Allows players to pick up items.
 *
 * [See Documentation](https://developer.bluedragonmc.com/modules/itempickupmodule/)
 */
class ItemPickupModule : GameModule() {
    override suspend fun initialize(parent: ModuleHolder, eventNode: EventNode<Event>) {
        eventNode.addListener(PickupItemEvent::class.java) { event ->
            val entity = event.entity
            if (entity !is Player) return@addListener
            if (entity.gameMode == GameMode.SPECTATOR) {
                event.isCancelled = true
                return@addListener
            }
            entity.inventory.addItemStack(event.itemStack)
        }
    }
}