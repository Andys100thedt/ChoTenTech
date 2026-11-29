package io.github.zzzyyylllty.chotentech.punish

data class PunishEntry(
    val id: Long = 0,
    val targetUuid: String,
    val targetName: String,
    val operatorUuid: String?,
    val operatorName: String,
    val type: PunishType,
    val reason: String,
    val durationMs: Long,
    val issueTime: Long,
    val expiryTime: Long,
    val active: Boolean = true,
    val silent: Boolean = false,
    val meta: Map<String, String> = emptyMap()
) {
    val isPermanent: Boolean get() = durationMs == -1L || expiryTime == -1L
    val isExpired: Boolean get() = !isPermanent && System.currentTimeMillis() > expiryTime
    val remainingMs: Long get() = if (isPermanent) -1L else maxOf(0L, expiryTime - System.currentTimeMillis())
}

data class WipeBackupEntry(
    val id: Long = 0,
    val punishmentId: Long,
    val targetUuid: String,
    val targetName: String,
    val scope: String,
    val dataJson: String,
    val backupTime: Long
)

const val WIPE_STATE_APPLYING = "applying"
const val WIPE_STATE_APPLIED = "applied"
const val WIPE_STATE_FAILED = "failed"
const val WIPE_STATE_RESTORING = "restoring"
const val WIPE_STATE_RESTORED = "restored"

data class WipeSnapshot(
    val inventory: String? = null,
    val enderChest: String? = null,
    val currencies: Map<String, Double> = emptyMap(),
    val playerDataFields: Map<String, String> = emptyMap(),
    /** 1 = slot-preserving Base64(Paper ItemStack bytes) arrays; null/0 = legacy packed arrays. */
    val itemEncodingVersion: Int? = null,
    /** Persisted operation state prevents an interrupted wipe/restore from being blindly replayed. */
    val wipeState: String? = null
)
