package com.bluedragonmc.server.service

import com.bluedragonmc.api.grpc.CommonTypes
import com.bluedragonmc.server.game.GameModeId
import com.bluedragonmc.server.game.GameModes
import com.bluedragonmc.server.module.config.ConfigModule
import net.minestom.server.instance.ChunkLoader
import net.minestom.server.instance.InstanceContainer
import org.slf4j.LoggerFactory
import org.spongepowered.configurate.ConfigurationNode
import org.spongepowered.configurate.ConfigurationOptions
import org.spongepowered.configurate.gson.GsonConfigurationLoader
import org.spongepowered.configurate.objectmapping.ConfigSerializable
import java.io.BufferedReader
import java.io.StringReader
import java.util.*

object Maps {

    private val logger = LoggerFactory.getLogger(Maps::class.java)

    /** Generic map configuration keys under the `world` node. */
    object ConfigKeys {
        const val QUICK_JOIN = "quickJoin"
        const val OFFICIAL = "official"
    }

    data class MapSource(
        /**
         * The unique identifier for this map.
         */
        val id: String,
        /**
         * URL for the binary data representing the map.
         */
        val url: String,
        /**
         * Raw configuration for this map, parsed on each access.
         */
        private val rawConfig: String,
    ) {
        /**
         * Parses this map's configuration using the provided serialization [options].
         */
        fun parse(options: ConfigurationOptions): ConfigurationNode =
            ConfigModule.loadFile(BufferedReader(StringReader(rawConfig)), options)

        /**
         * The map's root configuration node. By convention, map-specific entries are under the "world" node.
         */
        val config: ConfigurationNode by lazy { parse(ConfigModule.SERIALIZATION_OPTIONS) }

        val games: List<GameEntry> by lazy {
            val entries = config.node("world", "games").getList(GameEntry::class.java)!!
            entries.forEach { entry ->
                if (!GameModes.hasModes(entry.name)) return@forEach
                entry.mode?.takeIf { it.isNotBlank() }?.let { rawMode ->
                    if (GameModes.resolve(entry.name, rawMode) == null) {
                        logger.warn(
                            "Map '{}' references unknown game mode '{}:{}'; the entry will not match any requests",
                            id, entry.name, rawMode,
                        )
                    }
                }
            }
            entries
        }
        val whitelist: List<UUID>? by lazy {
            val config = config
            if (!config.node("world").hasChild("whitelist")) return@lazy null
            config.node("world", "whitelist").getList(UUID::class.java)
        }

        /** Whether this map may be chosen by quick join. */
        val isQuickJoinable: Boolean
            get() = config.node("world", ConfigKeys.QUICK_JOIN).getBoolean(false)

        /** Whether this map is first-party/official. */
        val isOfficial: Boolean
            get() = config.node("world", ConfigKeys.OFFICIAL).getBoolean(false)

        /**
         * Returns true if this map is playable on the specified game and mode, false otherwise.
         */
        infix fun matches(gameType: CommonTypes.GameType): Boolean {
            if (gameType.hasMapId() && gameType.mapId != id) return false

            val requestedMode = if (gameType.hasMode()) GameModeId.fromInputOrNull(gameType.mode) else null
            return games.any { game ->
                val mapMode = game.mode?.takeIf { it.isNotBlank() }
                game.name.equals(gameType.name, ignoreCase = true)
                        && (mapMode == null || requestedMode != null && GameModeId.fromInputOrNull(mapMode) == requestedMode)
            }
        }

        /** Returns true if this map supports [game] in any mode. */
        fun supportsGame(game: String): Boolean =
            games.any { it.name.equals(game, ignoreCase = true) }

        /** Returns true if this map supports [mode] for [game]. A map entry with no mode supports all modes. */
        fun supports(game: String, mode: GameModeId): Boolean =
            games.any { entry ->
                val entryMode = entry.mode?.takeIf { it.isNotBlank() }
                entry.name.equals(game, ignoreCase = true)
                        && (entryMode == null || GameModeId.fromInputOrNull(entryMode) == mode)
            }

        /** Returns true if this map supports at least one of [modes] for [game]. */
        fun supportsAny(game: String, modes: Collection<GameModeId>): Boolean =
            modes.any { supports(game, it) }

        /**
         * Returns true if the player is not blocked from joining this map by the whitelist.
         */
        fun isPlayerAllowed(playerUuid: UUID) = whitelist?.contains(playerUuid) != false
    }

    @ConfigSerializable
    data class GameEntry(
        val name: String,
        val mode: String? = null,
    ) {
        // for configurate
        constructor() : this("", null)
    }

    abstract class MapProvider {
        abstract suspend fun provideMap(source: MapSource): ChunkLoader

        /**
         * Serializes the current contents of [instance] into the map's binary format.
         */
        abstract suspend fun serializeMap(instance: InstanceContainer): ByteArray

        /**
         * Posts serialized map [bytes] to the map's URL.
         */
        abstract suspend fun uploadMap(source: MapSource, bytes: ByteArray)

        /**
         * Serializes and uploads the map.
         */
        suspend fun saveMap(source: MapSource, instance: InstanceContainer) =
            uploadMap(source, serializeMap(instance))
    }

    @Volatile
    private var mapProvider: MapProvider? = null

    suspend fun provideMap(source: MapSource): ChunkLoader =
        mapProvider?.provideMap(source)
            ?: error("No valid map provider registered to fulfill request: $source")

    suspend fun serializeMap(instance: InstanceContainer): ByteArray =
        mapProvider?.serializeMap(instance)
            ?: error("No valid map provider registered to fulfill serialize request")

    suspend fun uploadMap(source: MapSource, bytes: ByteArray) =
        mapProvider?.uploadMap(source, bytes)
            ?: error("No valid map provider registered to fulfill save request: $source")

    suspend fun saveMap(source: MapSource, instance: InstanceContainer) =
        mapProvider?.saveMap(source, instance)
            ?: error("No valid map provider registered to fulfill save request: $source")

    suspend fun saveMapConfig(source: MapSource, config: ConfigurationNode) {
        Messaging.outgoing.updateMapConfig(source.id, serializeMapConfig(config))
    }

    suspend fun saveMapConfig(mapId: String, config: ConfigurationNode) {
        Messaging.outgoing.updateMapConfig(mapId, serializeMapConfig(config))
    }

    suspend fun copyMapData(sourceMapId: String, targetMapId: String) {
        Messaging.outgoing.copyMapData(sourceMapId, targetMapId)
    }

    suspend fun deleteMap(mapId: String) {
        Messaging.outgoing.deleteMap(mapId)
    }

    /**
     * Serializes a map configuration to JSON.
     */
    fun serializeMapConfig(config: ConfigurationNode): String =
        GsonConfigurationLoader.builder().buildAndSaveString(config)

    fun registerMapProvider(mapProvider: MapProvider) {
        this.mapProvider = mapProvider
    }
}
