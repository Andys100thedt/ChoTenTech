package io.github.zzzyyylllty.chotentech.data

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.github.zzzyyylllty.chotentech.util.jsonUtils
import org.bukkit.persistence.PersistentDataAdapterContext
import org.bukkit.persistence.PersistentDataType

internal class CorruptChunkDataException(message: String, cause: Throwable? = null) :
    IllegalArgumentException(message, cause)

class ChunkDataPDCType : PersistentDataType<String, ChunkData> {
    override fun getPrimitiveType(): Class<String> {
        return String::class.java
    }

    override fun getComplexType(): Class<ChunkData> {
        return ChunkData::class.java
    }

    override fun toPrimitive(
        complex: ChunkData,
        context: PersistentDataAdapterContext
    ): String {
        return jsonUtils.toJson(complex, ChunkData::class.java)
    }

    override fun fromPrimitive(
        primitive: String,
        context: PersistentDataAdapterContext
    ): ChunkData {
        return decodeChunkDataSnapshot(primitive)
    }

    companion object {
        val INSTANCE: ChunkDataPDCType = ChunkDataPDCType()
    }
}

/** Decode the complete snapshot or fail; never turn corruption into an empty, saveable snapshot. */
internal fun decodeChunkDataSnapshot(primitive: String): ChunkData {
    val root = try {
        JsonParser.parseString(primitive)
    } catch (e: Exception) {
        throw CorruptChunkDataException("Invalid chunk data JSON", e)
    }
    if (!root.isJsonObject) throw CorruptChunkDataException("Chunk data root must be a JSON object")
    val objectValue = root.asJsonObject

    return try {
        ChunkData(
            breakableBlock = decodeBlockPositions(objectValue, "breakableBlock"),
            unbreakableBlock = decodeBlockPositions(objectValue, "unbreakableBlock")
        )
    } catch (e: CorruptChunkDataException) {
        throw e
    } catch (e: Exception) {
        throw CorruptChunkDataException("Chunk data snapshot has an invalid structure", e)
    }
}

private fun decodeBlockPositions(root: JsonObject, fieldName: String): HashSet<BlockPos> {
    val value = root.get(fieldName)
    if (value == null || !value.isJsonArray) {
        throw CorruptChunkDataException("Chunk data '$fieldName' must be an array")
    }

    return value.asJsonArray.mapTo(hashSetOf()) { element ->
        if (!element.isJsonObject) {
            throw CorruptChunkDataException("Chunk data '$fieldName' entries must be objects")
        }
        val position = element.asJsonObject
        BlockPos(
            x = readInt(position.get("x"), "$fieldName.x"),
            y = readInt(position.get("y"), "$fieldName.y"),
            z = readInt(position.get("z"), "$fieldName.z")
        )
    }
}

private fun readInt(value: JsonElement?, fieldName: String): Int {
    if (value == null || !value.isJsonPrimitive || !value.asJsonPrimitive.isNumber) {
        throw CorruptChunkDataException("Chunk data '$fieldName' must be an integer")
    }
    return try {
        value.asJsonPrimitive.asBigDecimal.intValueExact()
    } catch (e: ArithmeticException) {
        throw CorruptChunkDataException("Chunk data '$fieldName' is outside the integer range", e)
    } catch (e: NumberFormatException) {
        throw CorruptChunkDataException("Chunk data '$fieldName' is not an integer", e)
    }
}
