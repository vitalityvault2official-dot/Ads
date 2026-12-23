package com.example.dns

import java.nio.ByteBuffer
import java.nio.ByteOrder

data class DnsQueryInfo(
    val domain: String,
    val transactionId: Int,
    val qType: Int,
    val qClass: Int,
    val ipHeaderLength: Int,
    val udpPayloadOffset: Int,
    val udpPayloadLength: Int,
    val questionEndOffset: Int,
    val sourceIp: ByteArray,
    val destIp: ByteArray,
    val sourcePort: Int,
    val destPort: Int
)

object DnsPacketParser {

    const val DNS_PORT = 53
    const val TYPE_A = 1
    const val TYPE_AAAA = 28
    const val CLASS_IN = 1
    private const val PROTOCOL_UDP = 17
    private const val MIN_IPV4_HEADER_BYTES = 20
    private const val UDP_HEADER_BYTES = 8
    private const val DNS_HEADER_BYTES = 12

    fun parseDnsQuery(packet: ByteArray, length: Int): DnsQueryInfo? {
        if (length < MIN_IPV4_HEADER_BYTES + UDP_HEADER_BYTES + DNS_HEADER_BYTES) return null

        val version = (packet[0].toInt() ushr 4) and 0x0F
        if (version != 4) return null

        val ihl = (packet[0].toInt() and 0x0F) * 4
        if (ihl < MIN_IPV4_HEADER_BYTES || ihl + UDP_HEADER_BYTES + DNS_HEADER_BYTES > length) {
            return null
        }

        val ipTotalLength = readUInt16(packet, 2)
        if (ipTotalLength < ihl + UDP_HEADER_BYTES + DNS_HEADER_BYTES || ipTotalLength > length) {
            return null
        }

        val protocol = packet[9].toInt() and 0xFF
        if (protocol != PROTOCOL_UDP) return null

        val sourceIp = packet.copyOfRange(12, 16)
        val destIp = packet.copyOfRange(16, 20)

        val sourcePort = readUInt16(packet, ihl)
        val destPort = readUInt16(packet, ihl + 2)
        if (destPort != DNS_PORT) return null

        val udpLength = readUInt16(packet, ihl + 4)
        if (udpLength < UDP_HEADER_BYTES + DNS_HEADER_BYTES || ihl + udpLength > ipTotalLength) {
            return null
        }

        val dnsOffset = ihl + UDP_HEADER_BYTES
        val dnsLength = udpLength - UDP_HEADER_BYTES

        val transactionId = readUInt16(packet, dnsOffset)
        val flags = readUInt16(packet, dnsOffset + 2)
        val isQuery = (flags and 0x8000) == 0
        if (!isQuery) return null

        val qdCount = readUInt16(packet, dnsOffset + 4)
        if (qdCount < 1) return null

        val dnsEnd = dnsOffset + dnsLength
        val parsedName = parseDomainName(packet, dnsOffset, dnsEnd, dnsOffset + DNS_HEADER_BYTES)
            ?: return null

        val qTypeOffset = parsedName.nextOffset
        if (qTypeOffset + 4 > dnsEnd) return null

        val qType = readUInt16(packet, qTypeOffset)
        val qClass = readUInt16(packet, qTypeOffset + 2)

        return DnsQueryInfo(
            domain = parsedName.name,
            transactionId = transactionId,
            qType = qType,
            qClass = qClass,
            ipHeaderLength = ihl,
            udpPayloadOffset = dnsOffset,
            udpPayloadLength = dnsLength,
            questionEndOffset = qTypeOffset + 4,
            sourceIp = sourceIp,
            destIp = destIp,
            sourcePort = sourcePort,
            destPort = destPort
        )
    }

    fun buildBlockedResponse(
        requestPacket: ByteArray,
        query: DnsQueryInfo,
        useNxDomain: Boolean = false
    ): ByteArray {
        val questionSectionLength = query.questionEndOffset - (query.udpPayloadOffset + DNS_HEADER_BYTES)
        val canReturnNullIp = !useNxDomain &&
            query.qClass == CLASS_IN &&
            (query.qType == TYPE_A || query.qType == TYPE_AAAA)

        val answerLength = when {
            !canReturnNullIp -> 0
            query.qType == TYPE_A -> 16 // 2 (name ptr) + 2 (type) + 2 (class) + 4 (ttl) + 2 (rdlen) + 4 (0.0.0.0)
            else -> 28 // 2 + 2 + 2 + 4 + 2 + 16 (::)
        }

        val dnsPayloadLen = DNS_HEADER_BYTES + questionSectionLength + answerLength
        val dnsPayload = ByteArray(dnsPayloadLen)

        // Transaction ID
        dnsPayload[0] = requestPacket[query.udpPayloadOffset]
        dnsPayload[1] = requestPacket[query.udpPayloadOffset + 1]

        // Flags: QR=1, Opcode=0, AA=0, TC=0, RD=original RD, RA=1, Z=0, RCODE=0 or 3 (NXDOMAIN)
        val rdBit = requestPacket[query.udpPayloadOffset + 2].toInt() and 0x01
        dnsPayload[2] = (0x80 or rdBit).toByte()
        dnsPayload[3] = if (canReturnNullIp) 0x80.toByte() else 0x83.toByte()

        // QDCOUNT = 1
        dnsPayload[4] = 0
        dnsPayload[5] = 1
        // ANCOUNT = 1 if returning null IP else 0
        dnsPayload[6] = 0
        dnsPayload[7] = if (canReturnNullIp) 1 else 0
        // NSCOUNT = 0, ARCOUNT = 0
        dnsPayload[8] = 0
        dnsPayload[9] = 0
        dnsPayload[10] = 0
        dnsPayload[11] = 0

        // Copy original Question section
        System.arraycopy(
            requestPacket,
            query.udpPayloadOffset + DNS_HEADER_BYTES,
            dnsPayload,
            DNS_HEADER_BYTES,
            questionSectionLength
        )

        if (canReturnNullIp) {
            var pos = DNS_HEADER_BYTES + questionSectionLength
            // Compression pointer to QNAME at offset 12 (0xC00C)
            dnsPayload[pos++] = 0xC0.toByte()
            dnsPayload[pos++] = 0x0C.toByte()
            // TYPE
            dnsPayload[pos++] = ((query.qType ushr 8) and 0xFF).toByte()
            dnsPayload[pos++] = (query.qType and 0xFF).toByte()
            // CLASS IN
            dnsPayload[pos++] = 0
            dnsPayload[pos++] = 1
            // TTL = 60 seconds
            dnsPayload[pos++] = 0
            dnsPayload[pos++] = 0
            dnsPayload[pos++] = 0
            dnsPayload[pos++] = 60
            if (query.qType == TYPE_A) {
                // RDLENGTH = 4, RDATA = 0.0.0.0
                dnsPayload[pos++] = 0
                dnsPayload[pos++] = 4
                // remaining 4 bytes are already 0
            } else {
                // RDLENGTH = 16, RDATA = ::
                dnsPayload[pos++] = 0
                dnsPayload[pos++] = 16
                // remaining 16 bytes are already 0
            }
        }

        return wrapInIpv4UdpResponse(query, dnsPayload, dnsPayloadLen)
    }

    fun buildForwardedResponse(
        query: DnsQueryInfo,
        upstreamDnsResponse: ByteArray,
        responseLength: Int
    ): ByteArray {
        return wrapInIpv4UdpResponse(query, upstreamDnsResponse, responseLength)
    }

    private fun wrapInIpv4UdpResponse(
        query: DnsQueryInfo,
        dnsPayload: ByteArray,
        dnsLength: Int
    ): ByteArray {
        val totalIpLength = MIN_IPV4_HEADER_BYTES + UDP_HEADER_BYTES + dnsLength
        val packet = ByteArray(totalIpLength)
        val buffer = ByteBuffer.wrap(packet).order(ByteOrder.BIG_ENDIAN)

        // IPv4 Header (20 bytes)
        buffer.put(0x45.toByte()) // Version 4, IHL 5 (20 bytes)
        buffer.put(0x00.toByte()) // DSCP / ECN
        buffer.putShort(totalIpLength.toShort())
        buffer.putShort(0) // Identification
        buffer.putShort(0x4000.toShort()) // Don't Fragment
        buffer.put(64.toByte()) // TTL
        buffer.put(PROTOCOL_UDP.toByte())
        buffer.putShort(0) // Checksum placeholder
        buffer.put(query.destIp) // Source IP = original destination (10.111.222.2)
        buffer.put(query.sourceIp) // Dest IP = original source (10.111.222.1)

        // Compute IPv4 Header Checksum
        val ipChecksum = computeChecksum(packet, 0, MIN_IPV4_HEADER_BYTES)
        packet[10] = ((ipChecksum ushr 8) and 0xFF).toByte()
        packet[11] = (ipChecksum and 0xFF).toByte()

        // UDP Header (8 bytes)
        val udpOffset = MIN_IPV4_HEADER_BYTES
        val udpLength = UDP_HEADER_BYTES + dnsLength
        buffer.position(udpOffset)
        buffer.putShort(query.destPort.toShort()) // Source port = 53
        buffer.putShort(query.sourcePort.toShort()) // Dest port = client port
        buffer.putShort(udpLength.toShort())
        buffer.putShort(0) // UDP checksum placeholder

        // DNS Payload
        System.arraycopy(dnsPayload, 0, packet, udpOffset + UDP_HEADER_BYTES, dnsLength)

        // Compute UDP Checksum with IPv4 pseudo-header
        val udpChecksum = computeUdpChecksum(
            srcIp = query.destIp,
            dstIp = query.sourceIp,
            udpSegment = packet,
            udpOffset = udpOffset,
            udpLength = udpLength
        )
        packet[udpOffset + 6] = ((udpChecksum ushr 8) and 0xFF).toByte()
        packet[udpOffset + 7] = (udpChecksum and 0xFF).toByte()

        return packet
    }

    private data class ParsedName(val name: String, val nextOffset: Int)

    private fun parseDomainName(
        packet: ByteArray,
        dnsStart: Int,
        dnsEnd: Int,
        startOffset: Int
    ): ParsedName? {
        val builder = StringBuilder()
        var offset = startOffset
        var jumped = false
        var nextOffsetAfterQuestionName = -1
        var hops = 0

        while (offset < dnsEnd && hops < 16) {
            val len = packet[offset].toInt() and 0xFF
            if (len == 0) {
                if (!jumped) {
                    nextOffsetAfterQuestionName = offset + 1
                }
                return ParsedName(builder.toString(), nextOffsetAfterQuestionName)
            }

            if ((len and 0xC0) == 0xC0) {
                if (offset + 1 >= dnsEnd) return null
                val pointer = ((len and 0x3F) shl 8) or (packet[offset + 1].toInt() and 0xFF)
                val target = dnsStart + pointer
                if (target >= dnsEnd || target < dnsStart) return null
                if (!jumped) {
                    nextOffsetAfterQuestionName = offset + 2
                    jumped = true
                }
                offset = target
                hops++
            } else {
                offset++
                if (offset + len > dnsEnd) return null
                if (builder.isNotEmpty()) {
                    builder.append('.')
                }
                for (i in 0 until len) {
                    val ch = packet[offset + i].toInt() and 0xFF
                    builder.append(ch.toChar())
                }
                offset += len
            }
        }
        return null
    }

    private fun readUInt16(data: ByteArray, offset: Int): Int {
        return ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
    }

    private fun computeChecksum(data: ByteArray, offset: Int, length: Int): Int {
        var sum = 0
        var i = offset
        val end = offset + length
        while (i + 1 < end) {
            val word = ((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF)
            sum += word
            i += 2
        }
        if (i < end) {
            sum += (data[i].toInt() and 0xFF) shl 8
        }
        while ((sum ushr 16) != 0) {
            sum = (sum and 0xFFFF) + (sum ushr 16)
        }
        return sum.inv() and 0xFFFF
    }

    private fun computeUdpChecksum(
        srcIp: ByteArray,
        dstIp: ByteArray,
        udpSegment: ByteArray,
        udpOffset: Int,
        udpLength: Int
    ): Int {
        var sum = 0
        // Pseudo-header: srcIp (4), dstIp (4), zero + proto (2), udpLength (2)
        sum += ((srcIp[0].toInt() and 0xFF) shl 8) or (srcIp[1].toInt() and 0xFF)
        sum += ((srcIp[2].toInt() and 0xFF) shl 8) or (srcIp[3].toInt() and 0xFF)
        sum += ((dstIp[0].toInt() and 0xFF) shl 8) or (dstIp[1].toInt() and 0xFF)
        sum += ((dstIp[2].toInt() and 0xFF) shl 8) or (dstIp[3].toInt() and 0xFF)
        sum += PROTOCOL_UDP
        sum += udpLength

        var i = udpOffset
        val end = udpOffset + udpLength
        while (i + 1 < end) {
            val word = ((udpSegment[i].toInt() and 0xFF) shl 8) or (udpSegment[i + 1].toInt() and 0xFF)
            sum += word
            i += 2
        }
        if (i < end) {
            sum += (udpSegment[i].toInt() and 0xFF) shl 8
        }
        while ((sum ushr 16) != 0) {
            sum = (sum and 0xFFFF) + (sum ushr 16)
        }
        val checksum = sum.inv() and 0xFFFF
        return if (checksum == 0) 0xFFFF else checksum
    }
}
