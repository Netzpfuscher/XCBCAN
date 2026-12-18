package org.netzpfuscher.xcb_can.diagnostics.ddt4all

object Ddt4allUds {
    fun nrcName(nrc: Int): String = when (nrc) {
        0x10 -> "generalReject"
        0x11 -> "serviceNotSupported"
        0x12 -> "subFunctionNotSupported"
        0x13 -> "incorrectMessageLengthOrInvalidFormat"
        0x14 -> "responseTooLong"
        0x21 -> "busyRepeatRequest"
        0x22 -> "conditionsNotCorrect"
        0x24 -> "requestSequenceError"
        0x25 -> "noResponseFromSubnetComponent"
        0x26 -> "failurePreventsExecutionOfRequestedAction"
        0x31 -> "requestOutOfRange"
        0x33 -> "securityAccessDenied"
        0x35 -> "invalidKey"
        0x36 -> "exceededNumberOfAttempts"
        0x37 -> "requiredTimeDelayNotExpired"
        0x70 -> "uploadDownloadNotAccepted"
        0x71 -> "transferDataSuspended"
        0x72 -> "generalProgrammingFailure"
        0x73 -> "wrongBlockSequenceCounter"
        0x78 -> "requestCorrectlyReceivedResponsePending"
        0x7E -> "subFunctionNotSupportedInActiveSession"
        0x7F -> "serviceNotSupportedInActiveSession"
        else -> "unknownNRC"
    }
}

class Ddt4allUdsClient(
    private val iso: Ddt4allIsoTp,
) {
    suspend fun rawRequest(
        txId: Int,
        rxId: Int,
        pdu: ByteArray,
        options: IsoTpOptions,
    ): ByteArray {
        if (pdu.isEmpty()) error("Empty UDS request PDU")
        val requestSid = pdu[0].toInt() and 0xFF
        var pendingCount = 0
        return iso.exchange(txId, rxId, pdu, options) { response ->
            if (response.isEmpty()) return@exchange false
            val responseSid = response[0].toInt() and 0xFF
            if (responseSid == 0x7F && response.size >= 3) {
                if ((response[1].toInt() and 0xFF) != requestSid) return@exchange false
                val nrc = response[2].toInt() and 0xFF
                if (nrc == 0x78) {
                    pendingCount++
                    if (pendingCount > 20) throw IsoTpException("Exceeded max UDS ResponsePending count")
                    return@exchange false
                }
                throw IsoTpNegativeResponseException(requestSid, nrc, response)
            }
            responseSid == ((requestSid + 0x40) and 0xFF)
        }
    }

    /**
     * Sends TesterPresent and returns a valid positive response or the raw
     * negative response. A random bus frame is not a TesterPresent response.
     */
    suspend fun testerPresent(
        txId: Int,
        rxId: Int,
        suppressPositive: Boolean = false,
        options: IsoTpOptions,
    ): ByteArray? {
        val pdu = byteArrayOf(0x3E, if (suppressPositive) 0x80.toByte() else 0x00)
        if (suppressPositive) {
            iso.sendWithoutResponse(txId, pdu, options)
            return null
        }
        return try {
            rawRequest(txId, rxId, pdu, options)
        } catch (e: IsoTpNegativeResponseException) {
            e.rawPdu
        }
    }
}
