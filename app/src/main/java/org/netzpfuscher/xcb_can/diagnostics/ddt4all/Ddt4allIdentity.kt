package org.netzpfuscher.xcb_can.diagnostics.ddt4all

object Ddt4allIdentityMatcher {
    fun parseUds(diag: ByteArray?, supplier: ByteArray?, soft: ByteArray?, version: ByteArray?): Ddt4allIdentity? {
        val diagData = didData(diag, 0xF1A0) ?: return null
        val supplierData = didData(supplier, 0xF18A) ?: return null
        val softData = didData(soft, 0xF194) ?: return null
        val versionData = didData(version, 0xF195) ?: return null
        if (diagData.isEmpty()) return null
        return Ddt4allIdentity(
            diagVersion = (diagData[0].toInt() and 0xFF).toString(),
            supplier = cleanText(supplierData),
            soft = cleanText(softData),
            version = cleanText(versionData),
            raw = mapOf(
                "diag" to diag?.toHex().orEmpty(),
                "supplier" to supplier?.toHex().orEmpty(),
                "soft" to soft?.toHex().orEmpty(),
                "version" to version?.toHex().orEmpty(),
            ),
        )
    }

    fun parseLegacy(pdu: ByteArray?): Ddt4allIdentity? {
        if (pdu == null || pdu.size < 15) return null
        val diagVersion: String
        val supplier: String
        val soft: String
        val version: String
        if (pdu.size >= 20) {
            diagVersion = (pdu[7].toInt() and 0xFF).toString()
            supplier = cleanText(pdu.copyOfRange(8, 12))
            soft = pdu.copyOfRange(16, 18).toHex()
            version = pdu.copyOfRange(18, 20).toHex()
        } else {
            diagVersion = (pdu[2].toInt() and 0xFF).toString()
            supplier = cleanText(pdu.copyOfRange(3, 7))
            soft = pdu.copyOfRange(7, 11).toHex()
            version = pdu.copyOfRange(11, 15).toHex()
        }
        return Ddt4allIdentity(
            diagVersion = diagVersion,
            supplier = supplier,
            soft = soft,
            version = version,
            raw = mapOf("pdu" to pdu.toHex()),
        )
    }

    fun match(
        autoidents: List<Ddt4allAutoIdent>,
        identity: Ddt4allIdentity?,
        project: String = "",
        projects: List<String> = emptyList(),
    ): Ddt4allIdentityMatch {
        if (identity == null || identity.diagVersion.isBlank() || autoidents.isEmpty()) {
            return Ddt4allIdentityMatch(emptyList(), null, null, emptyList())
        }
        val projectCode = project.trim().uppercase()
        val projectList = projects.map { it.trim().uppercase() }.filter { it.isNotEmpty() }
        val inProject = projectCode.isEmpty() || projectList.isEmpty() || projectList.contains(projectCode)
        val scored = autoidents.map { auto ->
            val score = weightedDistance(identity, auto)
            val projectMatch = projectCode.isEmpty() || projectList.isEmpty() || projectList.contains(projectCode)
            Ddt4allRankedAutoIdent(auto, score, projectMatch)
        }
        var pool = scored.filter { it.projectMatch || it.distance == 0L }
        if (pool.isEmpty()) pool = scored
        pool = pool.sortedBy { it.distance }
        val exact = pool.filter { it.distance == 0L }.map { it.ident }
        val approximate = pool.firstOrNull { it.distance > 0L }
        return Ddt4allIdentityMatch(
            exact = exact,
            approximate = approximate?.ident,
            approximateScore = approximate?.distance,
            ranked = pool,
        )
    }

    fun versionDistance(actual: String?, definition: String?): Long {
        val a = strip(actual)
        val b = strip(definition)
        if (a == b) return 0
        val bothHex = a.matches(Regex("[0-9a-fA-F]+")) && b.matches(Regex("[0-9a-fA-F]+"))
        if (bothHex) {
            return runCatching {
                val left = java.math.BigInteger(a, 16)
                val right = java.math.BigInteger(b, 16)
                left.subtract(right).abs().toString().toLong()
            }.getOrDefault(0L)
        }
        var distance = 0L
        val length = minOf(a.length, b.length)
        for (i in 0 until length) {
            if (b[i] == '?') continue
            distance += kotlin.math.abs(a[i].code - b[i].code)
        }
        return distance
    }

    private fun weightedDistance(identity: Ddt4allIdentity, auto: Ddt4allAutoIdent): Long {
        val diag = versionDistance(identity.diagVersion, auto.diagnosticVersion)
        val supplier = versionDistance(identity.supplier, auto.supplierCode)
        val soft = versionDistance(identity.soft, auto.softVersion)
        val version = versionDistance(identity.version, auto.version)
        return diag * 1000L + supplier + soft + version
    }

    private fun strip(value: String?): String = (value ?: "").replace("\u0000", "").trim()

    private fun cleanText(bytes: ByteArray): String =
        String(bytes, Charsets.UTF_8)
            .replace("\uFFFD", "")
            .replace("\u0000", "")
            .replace("\u00FF", "")
            .trim()

    private fun didData(pdu: ByteArray?, expectedDid: Int): ByteArray? {
        if (pdu == null || pdu.size < 4) return null
        if ((pdu[0].toInt() and 0xFF) != 0x62) return null
        val did = ((pdu[1].toInt() and 0xFF) shl 8) or (pdu[2].toInt() and 0xFF)
        if (did != expectedDid) return null
        return pdu.copyOfRange(3, pdu.size)
    }
}
