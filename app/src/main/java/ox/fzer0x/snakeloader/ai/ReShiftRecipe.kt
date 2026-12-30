package ox.fzer0x.snakeloader.ai

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import java.security.MessageDigest
import java.util.UUID

/**
 * Versioned, shareable `.rshift` recipe bundle capturing a validated reverse engineering run:
 * target metadata, resilient AOB signatures, verified memory patches, Frida JS script,
 * and the structured tool audit trail.
 */
data class ReShiftRecipe(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val description: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val author: String = "ReShift Autonomous Agent",
    val tags: List<String> = emptyList(),
    val target: RecipeTargetMetadata,
    val aobSignatures: List<RecipeAobSignature> = emptyList(),
    val patches: List<RecipeMemoryPatch> = emptyList(),
    val fridaScript: String = "",
    val toolAuditTrail: List<RecipeToolCallRecord> = emptyList(),
    val agentMetadata: RecipeAgentMetadata = RecipeAgentMetadata(),
    val checksumSha256: String = ""
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
        const val FILE_EXTENSION = ".rshift"

        private val prettyGson: Gson = GsonBuilder()
            .setPrettyPrinting()
            .disableHtmlEscaping()
            .create()

        private val canonicalGson: Gson = GsonBuilder()
            .disableHtmlEscaping()
            .create()

        /**
         * Computes a deterministic SHA-256 digest over the recipe payload (excluding [checksumSha256]).
         */
        fun computeChecksum(recipe: ReShiftRecipe): String {
            val normalized = recipe.copy(checksumSha256 = "")
            val canonicalJson = canonicalGson.toJson(normalized)
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(canonicalJson.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }

        fun serialize(recipe: ReShiftRecipe): String {
            val signed = recipe.copy(checksumSha256 = computeChecksum(recipe))
            return prettyGson.toJson(signed)
        }

        fun deserialize(json: String): Result<ReShiftRecipe> {
            return runCatching {
                require(json.isNotBlank()) { "Recipe JSON is empty" }
                val root = JsonParser.parseString(json).asJsonObject
                val version = root.get("schemaVersion")?.asInt
                    ?: throw IllegalArgumentException("Missing required field: schemaVersion")
                require(version in 1..CURRENT_SCHEMA_VERSION) {
                    "Unsupported .rshift schemaVersion: $version (supported: 1..$CURRENT_SCHEMA_VERSION)"
                }

                val parsed = prettyGson.fromJson(json, ReShiftRecipe::class.java)
                    ?: throw IllegalArgumentException("Failed to deserialize .rshift recipe")
                require(parsed.target.packageName.isNotBlank()) {
                    "Recipe target.packageName must not be blank"
                }
                parsed
            }
        }
    }

    /**
     * Verifies whether [checksumSha256] matches the canonical payload digest.
     * Returns true if valid, or false if the recipe was modified/corrupted or unsigned.
     */
    fun verifyIntegrity(): Boolean {
        if (checksumSha256.isBlank()) return false
        return computeChecksum(this).equals(checksumSha256, ignoreCase = true)
    }

    fun withComputedChecksum(): ReShiftRecipe = copy(checksumSha256 = computeChecksum(this))
}

data class RecipeTargetMetadata(
    val packageName: String,
    val appVersionName: String = "",
    val appVersionCode: Long = 0L,
    val architecture: String = "arm64-v8a",
    val engineType: String = "IL2CPP",
    val primaryModule: String = "libil2cpp.so",
    val targetClass: String? = null,
    val targetMethod: String? = null,
    val targetOffsetHex: String? = null
)

data class RecipeAobSignature(
    val moduleName: String,
    val patternHex: String,
    val rvaOffsetHex: String = "",
    val matchedBytesHex: String = "",
    val label: String = "",
    val notes: String = ""
)

data class RecipeMemoryPatch(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val moduleName: String,
    val rvaOffsetHex: String,
    val aobPatternHex: String? = null,
    val originalBytesHex: String? = null,
    val patchBytesHex: String,
    val targetArch: String = "ARM64",
    val verified: Boolean = false
)

data class RecipeToolCallRecord(
    val toolName: String,
    val argumentsSummary: String,
    val success: Boolean,
    val resultPreview: String,
    val durationMs: Long = 0L,
    val timestamp: Long = System.currentTimeMillis()
)

data class RecipeAgentMetadata(
    val goal: String = "",
    val provider: String = "",
    val iterationsUsed: Int = 1,
    val executionMode: String = "AUTO",
    val injectionDelaySeconds: Int = 0,
    val validatedByUser: Boolean = false
)

data class RecipeReplayReport(
    val recipeId: String,
    val recipeName: String,
    val aobResolvedCount: Int,
    val patchesAppliedCount: Int,
    val patchesFailedCount: Int,
    val scriptInjected: Boolean,
    val logs: List<String>
) {
    val isSuccess: Boolean
        get() = scriptInjected || (patchesAppliedCount > 0 && patchesFailedCount == 0)
}
