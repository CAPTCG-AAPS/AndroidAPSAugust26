package app.aaps.core.nssdk.mapper

import app.aaps.core.nssdk.remotemodel.RemoteICfg
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ICfgMapperTest {

    @Test
    fun preservesExplicitInhaledFlagsAcrossTheWire() {
        listOf(true, false).forEach { inhaled ->
            val incoming = Json.decodeFromString<RemoteICfg>("""{"isInhaled":$inhaled}""")
            val local = incoming.toNSICfg()
            assertEquals(inhaled, local?.isInhaled)
            val outgoing = Json.encodeToString(local.toRemoteICfg())
            assertEquals(inhaled, Json.parseToJsonElement(outgoing).jsonObject["isInhaled"]?.jsonPrimitive?.booleanOrNull)
        }
    }

    @Test
    fun leavesTheFlagUnknownInOlderPayloads() {
        val incoming = Json.decodeFromString<RemoteICfg>("{}")

        assertNull(incoming.toNSICfg()?.isInhaled)
        assertNull(incoming.toNSICfg().toRemoteICfg()?.isInhaled)
    }
}
