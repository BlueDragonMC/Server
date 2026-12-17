package com.bluedragonmc.server

import com.bluedragonmc.server.model.PlayerDocument
import com.bluedragonmc.server.model.PunishmentType
import com.bluedragonmc.server.module.gameplay.ShopModule
import com.bluedragonmc.server.service.Permissions
import com.bluedragonmc.server.utils.plus
import com.bluedragonmc.server.utils.withColor
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.format.TextColor
import net.minestom.server.MinecraftServer
import net.minestom.server.coordinate.Pos
import net.minestom.server.entity.Entity
import net.minestom.server.entity.GameMode
import net.minestom.server.entity.Player
import net.minestom.server.entity.metadata.avatar.PlayerMeta
import net.minestom.server.instance.Instance
import net.minestom.server.instance.block.Block
import net.minestom.server.network.player.GameProfile
import net.minestom.server.network.player.PlayerConnection
import net.minestom.server.potion.PotionEffect
import net.minestom.server.utils.async.AsyncUtils
import java.util.concurrent.CompletableFuture
import com.bluedragonmc.server.api.PlayerMeta as PermissionPlayerMeta

open class CustomPlayer(playerConnection: PlayerConnection, gameProfile: GameProfile) :
    Player(playerConnection, gameProfile) {

    internal var isSpectating = false
    internal var lastNPCInteractionTime = 0L

    /**
     * Updated to the player's invisibility state when they go into spectator mode.
     * Used to determine whether the player should be invisible or not when they leave spectator mode.
     */
    private var wasInvisible = false

    var virtualItems = mutableListOf<ShopModule.VirtualItem>()

    lateinit var data: PlayerDocument

    @Volatile
    var permissionMetadata: PermissionPlayerMeta = DEFAULT_PERMISSION_META
        private set

    suspend fun loadPermissionMetadata(): PermissionPlayerMeta {
        permissionMetadata = Permissions.getMetadata(uuid)
        return permissionMetadata
    }

    fun updateDisplayName(teamColor: TextColor?) {
        displayName = Component.empty() + permissionMetadata.prefix + username.withColor(
            teamColor ?: permissionMetadata.rankColor
        )
    }

    fun isDataInitialized() = ::data.isInitialized

    fun getFirstMute() =
        if (isDataInitialized()) data.punishments.firstOrNull { it.type == PunishmentType.MUTE && it.isInEffect() } else null

    fun getFirstBan() =
        if (isDataInitialized()) data.punishments.firstOrNull { it.type == PunishmentType.BAN && it.isInEffect() } else null

    override fun spectate(entity: Entity) {
        super.spectate(entity)
        isSpectating = true
    }

    override fun stopSpectating() {
        super.stopSpectating()
        isSpectating = false
    }

    override fun setSneaking(sneaking: Boolean) {
        super.setSneaking(sneaking)
        if (sneaking && isSpectating && gameMode == GameMode.SPECTATOR) {
            stopSpectating()
        }
    }

    override fun setGameMode(gameMode: GameMode): Boolean {
        val prevGameMode = this.gameMode
        val result = super.setGameMode(gameMode)
        if (!result) return false
        // When a player stops spectating, send a camera packet to make sure they are not stuck.
        if (isSpectating && prevGameMode == GameMode.SPECTATOR && gameMode != GameMode.SPECTATOR) {
            stopSpectating()
        }
        if (prevGameMode != GameMode.SPECTATOR && gameMode == GameMode.SPECTATOR) { // Entering spectator mode
            wasInvisible = isInvisible
            isInvisible = true // Make the player invisible so their floating head does not appear for everyone
        }
        if (prevGameMode == GameMode.SPECTATOR && gameMode != GameMode.SPECTATOR) { // Leaving spectator mode
            isInvisible = wasInvisible
        }
        return true
    }

    public override fun refreshHealth() { // Overridden to increase visibility
        super.refreshHealth()
    }

    public override fun refreshAfterTeleport() { // Overridden to increase visibility
        super.refreshAfterTeleport()
    }

    override fun setInstance(instance: Instance): CompletableFuture<Void> {
        return if (instance != this@CustomPlayer.instance) {
            setInstance(instance, if (this.instance != null) getPosition() else respawnPoint)
        } else {
            AsyncUtils.VOID_FUTURE
        }
    }

    override fun setInstance(instance: Instance, spawnPosition: Pos): CompletableFuture<Void> {
        try {
            return super.setInstance(instance, spawnPosition)
        } catch (e: Throwable) {
            MinecraftServer.getExceptionManager().handleException(e)
            kick(Component.text("Failed to change instances! (${e.message})", NamedTextColor.RED))
            throw e
        }
    }

    override fun getAdditionalHearts(): Float {
        return if (entityMeta !is PlayerMeta) 0f
        else super.getAdditionalHearts()
    }

    fun isOnLadder() = listOf(
        Block.LADDER,
        Block.VINE,
        Block.CAVE_VINES,
        Block.TWISTING_VINES,
        Block.WEEPING_VINES
    ).any { instance!!.getBlock(position).compare(it) }

    fun isInWater() = instance!!.getBlock(position).liquid()

    fun isBlind() = activeEffects.any { it.potion.effect == PotionEffect.BLINDNESS }
    fun setDead(dead: Boolean) = refreshIsDead(dead)

    companion object {
        /** Sample metadata used briefly after the player is created but before their data loads */
        private val DEFAULT_PERMISSION_META = PermissionPlayerMeta(
            prefix = Component.empty(),
            suffix = Component.empty(),
            primaryGroup = "default",
            rankColor = NamedTextColor.GRAY,
        )

        /**
         * Gets the XP level based on the total number of XP specified.
         */
        fun getXpLevel(experience: Int): Double {
            return kotlin.math.sqrt(experience / 20.0)
        }

        /**
         * Given the precise level of the player, gets their progress to levelling up.
         * At 0% (0), they have just levelled up. At 100% (1), the player will level up.
         */
        fun getXpPercent(currentLevel: Double): Float {
            return currentLevel.toFloat() % 1.0F
        }

        /**
         * Returns the amount of XP required to reach the next level.
         * @param currentLevel The player's current level.
         * @param totalExperience The total amount of XP the player currently has.
         */
        fun getXpToNextLevel(currentLevel: Double, totalExperience: Int): Int {
            return (getXpOfLevel((currentLevel + 1).toInt()) - totalExperience)
        }

        /**
         * Returns the total amount of XP needed to reach a certain level.
         */
        private fun getXpOfLevel(level: Int): Int {
            return 20 * level * level
        }
    }

}