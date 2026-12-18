package com.bluedragonmc.server.event

import com.bluedragonmc.server.*
import net.minestom.server.event.trait.CancellableEvent

abstract class CancellableGameEvent(game: ModuleHolder) : GameEvent(game), CancellableEvent {
    private var cancelled = false

    override fun isCancelled(): Boolean = cancelled

    override fun setCancelled(cancel: Boolean) {
        cancelled = cancel
    }
}
