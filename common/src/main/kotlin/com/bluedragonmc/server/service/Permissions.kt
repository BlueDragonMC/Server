package com.bluedragonmc.server.service

import com.bluedragonmc.server.api.PermissionManager
import java.util.*

object Permissions {

    lateinit var manager: PermissionManager
        private set

    fun initialize(manager: PermissionManager) {
        this.manager = manager
    }

    suspend fun hasPermission(player: UUID, node: String) = manager.hasPermission(player, node)
    suspend fun getMetadata(player: UUID) = manager.getMetadata(player)
}
