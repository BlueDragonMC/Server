package com.bluedragonmc.server.bootstrap

import com.bluedragonmc.server.ALT_COLOR_1
import com.bluedragonmc.server.ALT_COLOR_2
import com.bluedragonmc.server.BRAND_COLOR_PRIMARY_1
import com.bluedragonmc.server.CustomPlayer
import com.bluedragonmc.server.service.Permissions
import com.bluedragonmc.server.utils.TickDispatcher
import com.bluedragonmc.server.utils.buildComponent
import com.bluedragonmc.server.utils.miniMessage
import com.bluedragonmc.server.utils.surroundWithSeparators
import kotlinx.coroutines.launch
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.event.HoverEvent
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.`object`.ObjectContents
import net.minestom.server.event.Event
import net.minestom.server.event.EventFilter
import net.minestom.server.event.EventNode
import net.minestom.server.event.player.PlayerChatEvent

object GlobalChatFormat : Bootstrap() {
    override fun hook(eventNode: EventNode<Event>) {
        val child = EventNode.event("global-chat-format", EventFilter.ALL) { true }
        child.priority = Integer.MAX_VALUE // High priority; runs last
        eventNode.addChild(child)
        child.addListener(PlayerChatEvent::class.java) { event ->
            val player = event.player as CustomPlayer
            player.getFirstMute()?.let { mute ->
                event.isCancelled = true
                event.player.sendMessage(GlobalPunishments.getMuteMessage(mute).surroundWithSeparators())
                return@addListener
            }
            val experience = (player).run { if (isDataInitialized()) data.experience else 0 }
            val level = CustomPlayer.getXpLevel(experience)
            val xpToNextLevel = CustomPlayer.getXpToNextLevel(level, experience)

            // Cancel the event and resend the message manually so that we can run permission checks async
            event.isCancelled = true

            val recipients = event.recipients.toList()
            val rawMessage = event.rawMessage
            val playerName = player.name
            val playerUuid = player.uuid

            TickDispatcher.launch {
                val component = buildComponent {
                    +buildComponent {
                        +Component.text("[", NamedTextColor.DARK_GRAY)
                        +Component.text(level.toInt(), BRAND_COLOR_PRIMARY_1)
                        +Component.text("] ", NamedTextColor.DARK_GRAY)
                    }.hoverEvent(HoverEvent.showText(Component.translatable("global.chat_xp_hover",
                        NamedTextColor.GRAY,
                        playerName,
                        Component.text(experience, NamedTextColor.GREEN),
                        Component.text(xpToNextLevel, ALT_COLOR_1),
                        Component.text(level.toInt() + 1, ALT_COLOR_2))))

                    +Component.`object`(ObjectContents.playerHead(playerUuid))
                    +Component.space()

                    +playerName
                    +Component.text(": ", NamedTextColor.DARK_GRAY)
                    if (Permissions.hasPermission(playerUuid, "chat.minimessage") == true)
                        +miniMessage.deserialize(rawMessage)
                    else +Component.text(rawMessage, NamedTextColor.WHITE)
                }

                recipients.forEach { it.sendMessage(component) }
            }
        }
    }
}