package com.bluedragonmc.server.module.config
import com.bluedragonmc.server.module.GameInfoModule
import com.bluedragonmc.server.module.DependsOn

import com.bluedragonmc.server.*
import com.bluedragonmc.server.module.GameModule
import com.bluedragonmc.server.module.config.serializer.*
import com.bluedragonmc.server.module.minigame.KitsModule
import com.bluedragonmc.server.service.Maps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.kyori.adventure.text.Component
import net.minestom.server.color.Color
import net.minestom.server.coordinate.Point
import net.minestom.server.entity.EntityType
import net.minestom.server.entity.PlayerSkin
import net.minestom.server.event.Event
import net.minestom.server.event.EventNode
import net.minestom.server.instance.block.Block
import net.minestom.server.item.ItemStack
import net.minestom.server.item.Material
import net.minestom.server.item.component.EnchantmentList
import org.spongepowered.configurate.ConfigurationNode
import org.spongepowered.configurate.ConfigurationOptions
import org.spongepowered.configurate.serialize.TypeSerializer
import org.spongepowered.configurate.serialize.TypeSerializerCollection
import org.spongepowered.configurate.yaml.YamlConfigurationLoader
import java.io.BufferedReader
import java.nio.file.Paths
import kotlin.io.path.bufferedReader
import kotlin.io.path.exists

/**
 * A module that loads game configuration from .yml files.
 * Configuration data can be loaded from both the game’s JAR file and the map folder.
 * This way, it is possible to change in-game values based on the map.
 *
 * [See Documentation](https://developer.bluedragonmc.com/modules/configmodule/)
 *
 * @property configFileName Optional name for an additional config file in /etc/config or the compiled JAR.
 *
 * @property mapSource [Maps.MapSource] containing map-specific configuration to load.
 * If not specified, the game's map source will be used.
 */
@DependsOn(GameInfoModule::class)
class ConfigModule(private val configFileName: String? = null, private val mapSource: Maps.MapSource? = null) : GameModule() {

    private lateinit var parent: ModuleHolder
    private lateinit var resolvedMapSource: Maps.MapSource

    private var initialized = false

    /**
     * Custom serializers registered via [registerSerializer], merged on top of the built-in defaults.
     */
    private val registeredSerializers = mutableMapOf<Class<*>, TypeSerializer<*>>()

    private var cachedConfig: ConfigurationNode? = null

    override suspend fun initialize(parent: ModuleHolder, eventNode: EventNode<Event>) {
        this.parent = parent
        resolvedMapSource = mapSource ?: data.mapSource
        initialized = true

        val root = withContext(Dispatchers.IO) { buildConfig() }
        synchronized(this) {
            cachedConfig = root
        }
    }

    /**
     * Registers a custom [TypeSerializer] for this [ConfigModule] instance.
     *
     * Must be called before [getConfig] is first invoked, or an exception will be thrown.
     * Registering a serializer for a type that already has one replaces it.
     */
    fun registerSerializer(type: Class<*>, serializer: TypeSerializer<*>) {
        synchronized(this) {
            check(cachedConfig == null) { "Cannot register a serializer after the configuration has been loaded via getConfig()." }
            registeredSerializers[type] = serializer
        }
    }

    fun getConfig(): ConfigurationNode {
        if (!initialized) {
            throw IllegalStateException("Accessing ConfigModule before it was initialized.")
        }

        synchronized(this) {
            return checkNotNull(cachedConfig) { "ConfigModule configuration was not loaded during initialization." }
        }
    }

    private fun buildConfig(): ConfigurationNode {
        val options = buildSerializationOptions()
        val mapRoot: ConfigurationNode = resolvedMapSource.parse(options)

        if (configFileName != null) {
            logger.info("Loading game configuration from $configFileName")
        }
        val root = configFileName?.let { loadFile(getReader(parent, it), options) }

        val result = if (root != null) root.mergeFrom(mapRoot) else mapRoot
        logger.info("Configuration successfully loaded.")
        return result
    }

    private fun buildSerializationOptions(): ConfigurationOptions = SERIALIZATION_OPTIONS.serializers { builder ->
        registeredSerializers.forEach { (type, serializer) -> register(builder, type, serializer) }
    }

    companion object {

        /**
         * Files in this folder will be treated as overrides
         * to config placed inside the compiled JAR.
         */
        private val externalFolder = "/etc/config/"

        /**
         *  JAR (zip) entries in this folder inside the compiled JAR will act as
         *  fallbacks for any configuration that isn't in the external folder.
         */
        private val internalFolder = "config/"

        private fun getReader(game: ModuleHolder, path: String): BufferedReader {
            val overrideFile = Paths.get(externalFolder, path)
            return if (overrideFile.exists()) {
                overrideFile.bufferedReader()
            } else {
                game::class.java.classLoader.getResourceAsStream(internalFolder + path)!!.bufferedReader()
            }
        }

        val SERIALIZATION_OPTIONS: ConfigurationOptions = ConfigurationOptions.defaults().serializers { builder ->
            builder.register(Point::class.java, PointSerializer())
            builder.register(Color::class.java, ColorSerializer())
            builder.register(Component::class.java, ComponentSerializer())
            builder.register(EntityType::class.java, EntityTypeSerializer())
            builder.register(Material::class.java, MaterialSerializer())
            builder.register(EnchantmentList::class.java, EnchantmentListSerializer())
            builder.register(PlayerSkin::class.java, PlayerSkinSerializer())
            builder.register(KitsModule.Kit::class.java, KitSerializer())
            builder.register(ItemStack::class.java, ItemStackSerializer())
            builder.register(Block::class.java, BlockSerializer())
        }

        @Suppress("UNCHECKED_CAST")
        private fun register(builder: TypeSerializerCollection.Builder, type: Class<*>, serializer: TypeSerializer<*>) {
            builder.register(type as Class<Any>, serializer as TypeSerializer<in Any>)
        }

        fun loadFile(reader: BufferedReader, options: ConfigurationOptions = SERIALIZATION_OPTIONS): ConfigurationNode {
            val loader = YamlConfigurationLoader.builder()
                .source { reader }
                .build()

            return loader.load(options)
        }

        fun loadExtra(game: ModuleHolder, fileName: String): ConfigurationNode? {
            return runCatching {
                loadFile(getReader(game, fileName))
            }.getOrNull()
        }
    }
}