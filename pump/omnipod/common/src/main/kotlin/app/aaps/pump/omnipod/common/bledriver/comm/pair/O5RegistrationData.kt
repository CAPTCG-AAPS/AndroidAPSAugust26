package app.aaps.pump.omnipod.common.bledriver.comm.pair

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONException
import org.json.JSONObject
import java.util.Base64
import java.util.Random
import java.util.concurrent.ConcurrentHashMap

/** Registration material for an Omnipod 5 controller, supplied at runtime. */
data class O5RegistrationData(
    /** The 32-bit controller id this registration applies to (kept as Long to avoid
     *  unsigned-overflow pitfalls; valid values fit in the low 32 bits). */
    val controllerId: Long,
    val privateKeyHex: String,
    val publicKeyHex: String,
    val intermediateCABase64: String,
    val tlsCertificateBase64: String
) {

    override fun toString(): String = "O5RegistrationData(controllerId=$controllerId)"

    val privateKey: ByteArray get() = hexToBytes(privateKeyHex)
    val publicKey: ByteArray get() = hexToBytes(publicKeyHex)

    val intermediateCA: ByteArray? get() = decodeBase64OrNull(intermediateCABase64)
    val tlsCertificate: ByteArray? get() = decodeBase64OrNull(tlsCertificateBase64)

    /** The controllerId as its 4-byte big-endian representation. */
    val controllerIdData: ByteArray
        get() {
            val id = controllerId and 0xFFFFFFFFL
            return byteArrayOf(
                ((id shr 24) and 0xFF).toByte(),
                ((id shr 16) and 0xFF).toByte(),
                ((id shr 8) and 0xFF).toByte(),
                (id and 0xFF).toByte()
            )
        }

    /**
     * The shape matches OmnipodKit's "o5keypair" file format, so persisted entries and
     * imported files/strings share one representation.
     */
    fun toJsonMap(): Map<String, String> = mapOf(
        "controllerId" to controllerId.toString(),
        "privateKey" to privateKeyHex,
        "publicKey" to publicKeyHex,
        "intermediateCA" to intermediateCABase64,
        "tlsCertificate" to tlsCertificateBase64
    )

    /** Where a given registration entry originally came from - for diagnostics/UI display. */
    enum class O5RegistrationSource { BUILT_IN, IMPORTED, DOWNLOADED }

    companion object {

        private val registry = ConcurrentHashMap<Long, O5RegistrationData>()
        private val sources = ConcurrentHashMap<Long, O5RegistrationSource>()
        private val random = Random()
        private val registryRevision = MutableStateFlow(0L)
        internal val registrationChanges: StateFlow<Long> = registryRevision.asStateFlow()


        fun install(value: O5RegistrationData, source: O5RegistrationSource = O5RegistrationSource.DOWNLOADED) {
            registry[value.controllerId] = value
            sources[value.controllerId] = source
            registryRevision.update { it + 1 }
        }

        fun markSource(controllerId: Long, source: O5RegistrationSource) {
            sources[controllerId] = source
        }

        fun source(forControllerId: Long): O5RegistrationSource? {
            return sources[forControllerId]
        }

        fun get(controllerId: Long): O5RegistrationData? {
            return registry[controllerId]
        }

        fun getRandom(): O5RegistrationData? {
            val values = registry.values.toList()
            return if (values.isEmpty()) null else values[random.nextInt(values.size)]
        }

        val allValues: List<O5RegistrationData>
            get() {
                return registry.values.toList()
            }

        val isEmpty: Boolean
            get() {
                return registry.isEmpty()
            }

        fun contains(controllerId: Long): Boolean = get(controllerId) != null

        fun remove(controllerId: Long) {
            registry.remove(controllerId)
            sources.remove(controllerId)
            registryRevision.update { it + 1 }
        }

        /** Randomly picks an available O5 controllerId, or 0 if none is available. */
        val pickControllerId: Long
            get() = getRandom()?.controllerId ?: 0L

        /**
         * Parses a compact delimited credential string: `"controllerId|privB64|pubB64|icaB64|tlsB64"`
         * (matching OmnipodKit's own `install(packed:)` format, so a credential exported from
         * one can be pasted directly into the other), converts the base64-encoded private/public
         * keys to hex internally, and installs it with source [O5RegistrationSource.IMPORTED].
         *
         * Returns true if the string parsed and installed successfully, false if it was
         * malformed (wrong field count, unparseable controllerId) - this never throws, since
         * it's meant to validate arbitrary user-pasted input.
         */
        fun installPacked(packed: String): Boolean {
            val parts = packed.trim().split("|")
            if (parts.size != 5) return false
            val controllerId = parts[0].toLongOrNull() ?: return false

            val privateKeyHex = base64ToHexOrNull(parts[1]) ?: return false
            val publicKeyHex = base64ToHexOrNull(parts[2]) ?: return false

            install(
                O5RegistrationData(
                    controllerId = controllerId,
                    privateKeyHex = privateKeyHex,
                    publicKeyHex = publicKeyHex,
                    intermediateCABase64 = parts[3],
                    tlsCertificateBase64 = parts[4]
                ),
                source = O5RegistrationSource.IMPORTED
            )
            return true
        }

        /** Field names in an "o5keypair" JSON object, matching OmnipodKit's `toJSON()`. */
        private val REQUIRED_JSON_KEYS = listOf("controllerId", "privateKey", "publicKey", "intermediateCA", "tlsCertificate")

        /**
         * Installs a credential from raw [text] in either supported format - the packed
         * `"controllerId|privB64|pubB64|icaB64|tlsB64"` string, or an "o5keypair" JSON object -
         * auto-detected from the text. Installs it with [source] and returns the controllerId,
         * or null if the text was blank or could not be parsed. Never throws. Used both by the
         * paste-import screen and by the build-time seeding of a [O5RegistrationSource.BUILT_IN]
         * credential.
         */
        fun installFromText(text: String, source: O5RegistrationSource): Long? {
            val data = parseFromText(text) ?: return null
            install(data, source)
            return data.controllerId
        }

        fun parseFromText(text: String): O5RegistrationData? {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return null
            return if (trimmed.startsWith("{")) {
                val json = try {
                    JSONObject(trimmed)
                } catch (e: JSONException) {
                    return null
                }
                val map = REQUIRED_JSON_KEYS.associateWith { key -> json.optString(key, null) }
                fromJsonMap(map)
            } else {
                val parts = trimmed.split("|")
                if (parts.size != 5) return null
                val controllerId = parts[0].toLongOrNull() ?: return null
                val privateKeyHex = base64ToHexOrNull(parts[1]) ?: return null
                val publicKeyHex = base64ToHexOrNull(parts[2]) ?: return null
                O5RegistrationData(
                        controllerId = controllerId,
                        privateKeyHex = privateKeyHex,
                        publicKeyHex = publicKeyHex,
                        intermediateCABase64 = parts[3],
                        tlsCertificateBase64 = parts[4]
                )
            }
        }

        /**
         * Installs ONE credential chosen at random from [text], which may hold several
         * credentials separated by a blank line (each a packed string or an o5keypair JSON
         * object). Tries the candidates in random order and installs the first that parses, so
         * a single malformed entry does not block the rest. Returns the installed controllerId,
         * or null if [text] held no parseable credential.
         *
         * Used for the build-time credential pool (see the seeding code): with several
         * credentials baked in, each fresh install picks a random one, which gives a simple
         * fallback if one credential is ever revoked.
         */
        fun installOneFromPool(text: String, source: O5RegistrationSource): Long? {
            val blocks = mutableListOf<String>()
            val current = StringBuilder()
            for (line in text.lines()) {
                if (line.isBlank()) {
                    if (current.isNotBlank()) {
                        blocks.add(current.toString().trim())
                        current.setLength(0)
                    }
                } else {
                    if (current.isNotEmpty()) current.append('\n')
                    current.append(line)
                }
            }
            if (current.isNotBlank()) blocks.add(current.toString().trim())

            for (block in blocks.shuffled()) {
                val controllerId = installFromText(block, source)
                if (controllerId != null) return controllerId
            }
            return null
        }

        /**
         * Builds the packed string form of [data], the inverse of [installPacked] - useful
         * for exporting/backing up an installed credential.
         */
        fun toPacked(data: O5RegistrationData): String {
            val privB64 = Base64.getEncoder().encodeToString(data.privateKey)
            val pubB64 = Base64.getEncoder().encodeToString(data.publicKey)
            return "${data.controllerId}|$privB64|$pubB64|${data.intermediateCABase64}|${data.tlsCertificateBase64}"
        }

        /**
         * Parses an "o5keypair" JSON-shaped map (as produced by [O5RegistrationData.toJsonMap],
         * or read from a JSON file/object elsewhere) into an [O5RegistrationData]. Returns null
         * if any required field is missing or the controllerId isn't a valid number - this is
         * a pure parse function; callers decide whether/how to [install] the result.
         */
        fun fromJsonMap(json: Map<String, String?>): O5RegistrationData? {
            val controllerId = json["controllerId"]?.toLongOrNull() ?: return null
            val privateKeyHex = json["privateKey"] ?: return null
            val publicKeyHex = json["publicKey"] ?: return null
            val intermediateCABase64 = json["intermediateCA"] ?: return null
            val tlsCertificateBase64 = json["tlsCertificate"] ?: return null
            return O5RegistrationData(
                controllerId = controllerId,
                privateKeyHex = privateKeyHex,
                publicKeyHex = publicKeyHex,
                intermediateCABase64 = intermediateCABase64,
                tlsCertificateBase64 = tlsCertificateBase64
            )
        }

        private fun hexToBytes(hex: String): ByteArray {
            val clean = hex.trim()
            require(clean.length % 2 == 0) { "Hex string must have an even length" }
            return ByteArray(clean.length / 2) { i ->
                clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
        }

        private fun bytesToHex(bytes: ByteArray): String =
            bytes.joinToString("") { "%02x".format(it) }

        private fun base64ToHexOrNull(base64: String): String? =
            try {
                bytesToHex(Base64.getDecoder().decode(base64))
            } catch (_: IllegalArgumentException) {
                null
            }

        private fun decodeBase64OrNull(value: String): ByteArray? =
            try {
                Base64.getDecoder().decode(value)
            } catch (_: IllegalArgumentException) {
                null
            }
    }
}
