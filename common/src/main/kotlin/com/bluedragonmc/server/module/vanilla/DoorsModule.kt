package com.bluedragonmc.server.module.vanilla

import com.bluedragonmc.server.ModuleHolder
import com.bluedragonmc.server.module.GameModule
import net.kyori.adventure.sound.Sound
import net.minestom.server.adventure.audience.PacketGroupingAudience
import net.minestom.server.coordinate.Point
import net.minestom.server.entity.Player
import net.minestom.server.event.Event
import net.minestom.server.event.EventNode
import net.minestom.server.event.player.PlayerBlockInteractEvent
import net.minestom.server.instance.EntityTracker
import net.minestom.server.instance.Instance
import net.minestom.server.instance.block.Block
import net.minestom.server.item.Material
import net.minestom.server.sound.SoundEvent
import kotlin.random.Random

/**
 * Reimplements the vanilla behavior for interacting with doors.
 *
 * Adapted from BasicRedstone by TogAr2 under the MIT License
 * https://github.com/TogAr2/BasicRedstone/blob/master/src/main/java/io/github/bloepiloepi/basicredstone/door/Doors.java
 *
 * [See Documentation](https://developer.bluedragonmc.com/modules/doorsmodule/)
 */
class DoorsModule(private val allowDoors: Boolean = true, private val allowTrapdoors: Boolean = true) : GameModule() {

    private fun isDoor(block: Block) = woodDoors.any { it.compare(block, Block.Comparator.ID) }
    private fun isTrapdoor(block: Block) = woodTrapdoors.any { it.compare(block, Block.Comparator.ID) }

    private fun setOpen(instance: Instance, position: Point, open: Boolean, playEffect: Boolean, source: Player?, isFullDoor: Boolean) {
        val block: Block = instance.getBlock(position)

        // Modify the half that the player clicked
        instance.setBlock(
            position, block.withProperty("open", open.toString())
        )

        // Modify the other half
        if (isFullDoor) {
            val half = block.getProperty("half")
            val otherHalfPos = if (half == "upper") {
                position.sub(0.0, 1.0, 0.0)
            } else {
                position.add(0.0, 1.0, 0.0)
            }

            instance.setBlock(
                otherHalfPos, instance.getBlock(otherHalfPos).withProperty("open", open.toString())
            )
        }

        val shouldPlaySound = playEffect && (block.getProperty("open").equals("true")) != open

        if (shouldPlaySound) {
            val (openSound, closeSound) = (getSounds(block.material() ?: return) ?: return)
            val soundEvent = if (open) openSound else closeSound

            val audience = mutableListOf<Player>()
            instance.entityTracker.nearbyEntities(position, 16.0, EntityTracker.Target.PLAYERS) { player ->
                if (player != source) audience.add(player)
            }
            PacketGroupingAudience.of(audience).playSound(Sound.sound(soundEvent, Sound.Source.BLOCK, 1.0f, 0.9f + Random.nextFloat() * 0.1f), position)
        }
    }

    fun getSounds(material: Material): Pair<SoundEvent, SoundEvent>? {
        // See yarn: net.minecraft.block.BlockSetType or mojmap: net.minecraft.world.level.block.state.properties.BlockSetType
        return when (material) {
            Material.ACACIA_DOOR,
            Material.BIRCH_DOOR,
            Material.DARK_OAK_DOOR,
            Material.PALE_OAK_DOOR,
            Material.JUNGLE_DOOR,
            Material.MANGROVE_DOOR,
            Material.POPLAR_DOOR,
            Material.SPRUCE_DOOR,
            Material.OAK_DOOR -> SoundEvent.BLOCK_WOODEN_DOOR_OPEN to SoundEvent.BLOCK_WOODEN_DOOR_CLOSE

            Material.CHERRY_DOOR -> SoundEvent.BLOCK_CHERRY_WOOD_DOOR_OPEN to SoundEvent.BLOCK_CHERRY_WOOD_DOOR_CLOSE

            Material.CRIMSON_DOOR,
            Material.WARPED_DOOR -> SoundEvent.BLOCK_NETHER_WOOD_DOOR_OPEN to SoundEvent.BLOCK_NETHER_WOOD_DOOR_CLOSE


            Material.BAMBOO_DOOR -> SoundEvent.BLOCK_BAMBOO_WOOD_DOOR_OPEN to SoundEvent.BLOCK_BAMBOO_WOOD_DOOR_CLOSE

            Material.COPPER_DOOR,
            Material.EXPOSED_COPPER_DOOR,
            Material.WEATHERED_COPPER_DOOR,
            Material.OXIDIZED_COPPER_DOOR,
            Material.WAXED_COPPER_DOOR,
            Material.WAXED_EXPOSED_COPPER_DOOR,
            Material.WAXED_WEATHERED_COPPER_DOOR,
            Material.WAXED_OXIDIZED_COPPER_DOOR -> SoundEvent.BLOCK_COPPER_DOOR_OPEN to SoundEvent.BLOCK_COPPER_DOOR_CLOSE

            // trapdoors

            Material.OAK_TRAPDOOR,
            Material.SPRUCE_TRAPDOOR,
            Material.BIRCH_TRAPDOOR,
            Material.JUNGLE_TRAPDOOR,
            Material.ACACIA_TRAPDOOR,
            Material.MANGROVE_TRAPDOOR,
            Material.PALE_OAK_TRAPDOOR,
            Material.POPLAR_TRAPDOOR,
            Material.DARK_OAK_TRAPDOOR -> SoundEvent.BLOCK_WOODEN_TRAPDOOR_OPEN to SoundEvent.BLOCK_WOODEN_TRAPDOOR_CLOSE

            Material.CHERRY_TRAPDOOR -> SoundEvent.BLOCK_CHERRY_WOOD_TRAPDOOR_OPEN to SoundEvent.BLOCK_CHERRY_WOOD_TRAPDOOR_CLOSE

            Material.CRIMSON_TRAPDOOR,
            Material.WARPED_TRAPDOOR -> SoundEvent.BLOCK_NETHER_WOOD_TRAPDOOR_OPEN to SoundEvent.BLOCK_NETHER_WOOD_TRAPDOOR_CLOSE

            Material.BAMBOO_TRAPDOOR -> SoundEvent.BLOCK_BAMBOO_WOOD_TRAPDOOR_OPEN to SoundEvent.BLOCK_BAMBOO_WOOD_TRAPDOOR_CLOSE

            Material.COPPER_TRAPDOOR,
            Material.EXPOSED_COPPER_TRAPDOOR,
            Material.WEATHERED_COPPER_TRAPDOOR,
            Material.OXIDIZED_COPPER_TRAPDOOR,
            Material.WAXED_COPPER_TRAPDOOR,
            Material.WAXED_EXPOSED_COPPER_TRAPDOOR,
            Material.WAXED_WEATHERED_COPPER_TRAPDOOR,
            Material.WAXED_OXIDIZED_COPPER_TRAPDOOR -> SoundEvent.BLOCK_COPPER_TRAPDOOR_OPEN to SoundEvent.BLOCK_COPPER_TRAPDOOR_CLOSE

            else -> null
        }
    }

    override suspend fun initialize(parent: ModuleHolder, eventNode: EventNode<Event>) {
        eventNode.addListener(PlayerBlockInteractEvent::class.java) { event ->
            val door = isDoor(event.block)
            val trapdoor = isTrapdoor(event.block)
            if (event.player.isSneaking || (!door && !trapdoor)) return@addListener
            if (door && !allowDoors) return@addListener
            if (trapdoor && !allowTrapdoors) return@addListener

            event.isBlockingItemUse = true

            val isOpen = event.block.getProperty("open").equals("true")

            setOpen(
                event.instance, event.blockPosition, open = !isOpen, playEffect = true, source = event.player, isFullDoor = door
            )
        }
    }

    private companion object {
        private val woodDoors = setOf(
            Block.ACACIA_DOOR,
            Block.BAMBOO_DOOR,
            Block.BIRCH_DOOR,
            Block.DARK_OAK_DOOR,
            Block.PALE_OAK_DOOR,
            Block.CHERRY_DOOR,
            Block.CRIMSON_DOOR,
            Block.JUNGLE_DOOR,
            Block.MANGROVE_DOOR,
            Block.POPLAR_DOOR,
            Block.SPRUCE_DOOR,
            Block.WARPED_DOOR,
            Block.OAK_DOOR,
            Block.COPPER_DOOR,
            Block.EXPOSED_COPPER_DOOR,
            Block.WEATHERED_COPPER_DOOR,
            Block.OXIDIZED_COPPER_DOOR,
            Block.WAXED_COPPER_DOOR,
            Block.WAXED_EXPOSED_COPPER_DOOR,
            Block.WAXED_WEATHERED_COPPER_DOOR,
            Block.WAXED_OXIDIZED_COPPER_DOOR,
        )

        private val woodTrapdoors = setOf(
            Block.OAK_TRAPDOOR,
            Block.SPRUCE_TRAPDOOR,
            Block.BIRCH_TRAPDOOR,
            Block.JUNGLE_TRAPDOOR,
            Block.ACACIA_TRAPDOOR,
            Block.CHERRY_TRAPDOOR,
            Block.DARK_OAK_TRAPDOOR,
            Block.PALE_OAK_TRAPDOOR,
            Block.MANGROVE_TRAPDOOR,
            Block.POPLAR_TRAPDOOR,
            Block.BAMBOO_TRAPDOOR,
            Block.CRIMSON_TRAPDOOR,
            Block.WARPED_TRAPDOOR,
            Block.COPPER_TRAPDOOR,
            Block.EXPOSED_COPPER_TRAPDOOR,
            Block.WEATHERED_COPPER_TRAPDOOR,
            Block.OXIDIZED_COPPER_TRAPDOOR,
            Block.WAXED_COPPER_TRAPDOOR,
            Block.WAXED_EXPOSED_COPPER_TRAPDOOR,
            Block.WAXED_WEATHERED_COPPER_TRAPDOOR,
            Block.WAXED_OXIDIZED_COPPER_TRAPDOOR,
        )
    }
}