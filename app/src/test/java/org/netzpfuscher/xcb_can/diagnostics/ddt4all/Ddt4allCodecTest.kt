package org.netzpfuscher.xcb_can.diagnostics.ddt4all

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class Ddt4allCodecTest {
    private val fixtures: JSONObject by lazy {
        val stream = javaClass.classLoader!!.getResourceAsStream("ddt4all-codec-cases.json")
            ?: error("Missing ddt4all-codec-cases.json")
        JSONObject(stream.bufferedReader().use { it.readText() })
    }

    private fun parseData(obj: JSONObject?): Ddt4allDataDef? =
        obj?.let { Ddt4allDataDef.fromJson("fixture", it) }

    private fun parseItem(obj: JSONObject?): Ddt4allDataItem? =
        obj?.let { Ddt4allDataItem.fromJson(it) }

    @Test
    fun decodeMatchesDdt4allReferenceCases() {
        val cases = fixtures.getJSONArray("decode")
        val failures = mutableListOf<String>()
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val actual = Ddt4allCodec.decodeValue(
                parseData(c.optJSONObject("data")),
                parseItem(c.optJSONObject("item")),
                c.optString("response"),
                c.optString("ecuEndian"),
            )?.display
            val expected = if (c.isNull("expected")) null else c.optString("expected")
            if (actual != expected) {
                failures.add("case $i: expected=$expected actual=$actual")
                if (failures.size >= 8) break
            }
        }
        assertEquals(emptyList<String>(), failures)
    }

    @Test
    fun encodeMatchesDdt4allReferenceCases() {
        val cases = fixtures.getJSONArray("encode")
        val failures = mutableListOf<String>()
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val bytes = Ddt4allCodec.splitSentBytes(c.optString("sentbytes")).toMutableList()
            val actual = try {
                Ddt4allCodec.encodeValue(
                    parseData(c.optJSONObject("data")),
                    parseItem(c.optJSONObject("item")),
                    c.optString("value"),
                    bytes,
                    c.optString("ecuEndian"),
                ).joinToString("") { "%02X".format(it) }
            } catch (e: Exception) {
                "ERROR: ${e.message}"
            }
            val expected = c.optString("expected")
            if (actual != expected) {
                failures.add("case $i: expected=$expected actual=$actual")
                if (failures.size >= 8) break
            }
        }
        assertEquals(emptyList<String>(), failures)
    }

    @Test
    fun buildRequestPduMatchesDdt4allReferenceCases() {
        val cases = fixtures.getJSONArray("build")
        val failures = mutableListOf<String>()
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val request = Ddt4allRequest.fromJson(c.getJSONObject("request"))
            val dataObject = c.optJSONObject("data") ?: JSONObject()
            val data = linkedMapOf<String, Ddt4allDataDef>()
            val keys = dataObject.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                dataObject.optJSONObject(key)?.let { data[key] = Ddt4allDataDef.fromJson(key, it) }
            }
            val valuesObject = c.optJSONObject("values") ?: JSONObject()
            val values = linkedMapOf<String, String>()
            val valueKeys = valuesObject.keys()
            while (valueKeys.hasNext()) {
                val key = valueKeys.next()
                values[key] = valuesObject.optString(key, "")
            }
            val actual = runCatching {
                Ddt4allCodec.buildRequestPdu(request, values, data, c.optString("ecuEndian")).toHex()
            }.getOrElse { "ERROR: ${it.message}" }
            val expected = c.optString("expected")
            if (actual != expected) {
                failures.add("case $i: expected=$expected actual=$actual")
                if (failures.size >= 8) break
            }
        }
        assertEquals(emptyList<String>(), failures)
    }

    @Test
    fun missingDataReturnsNullInsteadOfCrashing() {
        assertNull(
            Ddt4allCodec.decodeValue(
                null,
                Ddt4allDataItem(firstByte = 1),
                "00",
                "Big",
            )
        )
    }
}
