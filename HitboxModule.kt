package com.radiantbyte.novaclient.game.module.combat

import com.radiantbyte.novaclient.game.InterceptablePacket
import com.radiantbyte.novaclient.game.Module
import com.radiantbyte.novaclient.game.ModuleCategory
import com.radiantbyte.novaclient.game.entity.*
import org.cloudburstmc.math.vector.Vector2f
import org.cloudburstmc.math.vector.Vector3f
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataMap
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataTypes
import org.cloudburstmc.protocol.bedrock.data.entity.EntityEventType
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemUseOnEntityTransactionData
import org.cloudburstmc.protocol.bedrock.data.inventory.TransactionType
import org.cloudburstmc.protocol.bedrock.packet.EntityEventPacket
import org.cloudburstmc.protocol.bedrock.packet.InventoryTransactionPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import org.cloudburstmc.protocol.bedrock.packet.SetEntityDataPacket
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.*

class HitboxModule : Module("hitbox", ModuleCategory.Combat) {

    private val hitboxWidth by floatValue("width", 1.5f, 0.5f..12f)
    private val hitboxHeight by floatValue("height", 1.5f, 0.5f..12f)

    private var playersOnly by boolValue("players_only", true)
    private var mobsOnly by boolValue("include_mobs", false)

    private val particleCount by intValue("particles", 8, 4..16)
    private val visualizeHitbox by boolValue("visualize", true)
    private val silentAim by boolValue("silent_aim", true)

    private var lastUpdateTime = 0L
    private val updateInterval = 500L

    private var lastParticleTime = 0L
    private val particleInterval = 500L

    private var lastTargetId = -1L

    // Guarda valores originales para restaurar bien
    private val originalSizes = ConcurrentHashMap<Long, Pair<Float, Float>>()

    // Evita mandar paquetes repetidos si ya aplicaste esa hitbox
    private val appliedSizes = ConcurrentHashMap<Long, Pair<Float, Float>>()

    override fun beforePacketBound(interceptablePacket: InterceptablePacket) {
        if (!isEnabled) return

        val packet = interceptablePacket.packet

        if (packet is InventoryTransactionPacket && packet.transactionType == TransactionType.ITEM_USE_ON_ENTITY) {
            val data = packet.transactionData as? ItemUseOnEntityTransactionData
            if (data != null && data.actionType == ItemUseOnEntityTransactionData.ActionType.ATTACK) {
                data.clickPosition = Vector3f.ZERO
                if (silentAim) {
                    lastTargetId = data.runtimeEntityId
                }
            }
        }

        if (packet !is PlayerAuthInputPacket) return

        if (silentAim && lastTargetId != -1L) {
            val target = session.level.entityMap[lastTargetId]
            if (target != null) {
                val targetPos = target.position.add(0f, (target.entityData?.getFloat(EntityDataTypes.HEIGHT) ?: 1.8f) / 2f, 0f)
                val rotation = getRotation(packet.position, targetPos)
                packet.rotation = rotation
                packet.headRotation = rotation.y
            }
            lastTargetId = -1L
        }

        val now = System.currentTimeMillis()
        if (now - lastUpdateTime < updateInterval) return
        lastUpdateTime = now

        session.level.entityMap.values.forEach { entity ->
            if (!entity.isTarget()) return@forEach

            val id = entity.runtimeEntityId

            // Guarda el tamaño original solo una vez
            if (!originalSizes.containsKey(id)) {
                val width = entity.entityData?.getFloat(EntityDataTypes.WIDTH) ?: 0.6f
                val height = entity.entityData?.getFloat(EntityDataTypes.HEIGHT) ?: 1.8f
                originalSizes[id] = width to height
            }

            val desired = hitboxWidth to hitboxHeight
            val alreadyApplied = appliedSizes[id]

            if (alreadyApplied == desired) return@forEach
            appliedSizes[id] = desired

            val metadata = EntityDataMap().apply {
                put(EntityDataTypes.WIDTH, hitboxWidth)
                put(EntityDataTypes.HEIGHT, hitboxHeight)
            }

            session.clientBound(SetEntityDataPacket().apply {
                runtimeEntityId = id
                this.metadata = metadata
            })

            if (visualizeHitbox && now - lastParticleTime >= particleInterval) {
                visualize(entity)
                lastParticleTime = now
            }
        }
    }

    override fun onDisabled() {
        super.onDisabled()
        if (!isSessionCreated) return

        session.level.entityMap.values.forEach { entity ->
            val id = entity.runtimeEntityId
            val original = originalSizes[id] ?: return@forEach

            val metadata = EntityDataMap().apply {
                put(EntityDataTypes.WIDTH, original.first)
                put(EntityDataTypes.HEIGHT, original.second)
            }

            session.clientBound(SetEntityDataPacket().apply {
                runtimeEntityId = id
                this.metadata = metadata
            })
        }

        appliedSizes.clear()
        originalSizes.clear()
    }

    private fun getRotation(from: Vector3f, to: Vector3f): Vector2f {
        val dx = (to.x - from.x).toDouble()
        val dy = (to.y - from.y).toDouble()
        val dz = (to.z - from.z).toDouble()
        val distance = sqrt(dx * dx + dz * dz)
        val yaw = Math.toDegrees(atan2(-dx, dz)).toFloat()
        val pitch = Math.toDegrees(-atan2(dy, distance)).toFloat()
        return Vector2f.from(pitch, yaw)
    }

    private fun visualize(entity: Entity) {
        repeat(particleCount) {
            session.clientBound(EntityEventPacket().apply {
                runtimeEntityId = entity.runtimeEntityId
                type = EntityEventType.LOVE_PARTICLES
                data = 0
            })
        }
    }

    private fun EntityUnknown.isMob(): Boolean {
        return this.identifier in MobList.mobTypes
    }

    private fun Player.isBot(): Boolean {
        if (this is LocalPlayer) return false
        val playerList = session.level.playerMap[this.uuid] ?: return false
        return playerList.name.isBlank()
    }

    private fun Entity.isTarget(): Boolean {
        return when (this) {
            is LocalPlayer -> false

            is Player -> {
                if (mobsOnly) false
                else if (playersOnly) !this.isBot()
                else !this.isBot()
            }

            is EntityUnknown -> {
                if (playersOnly) false
                else if (mobsOnly) this.isMob()
                else true
            }

            else -> false
        }
    }
}
