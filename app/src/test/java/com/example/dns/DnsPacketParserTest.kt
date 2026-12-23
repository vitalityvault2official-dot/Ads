package com.example.dns

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class DnsPacketParserTest {

    @Test
    fun `parses IPv4 UDP DNS A query and crafts 0_0_0_0 blocked response`() {
        val packet = buildSampleIpv4UdpDnsQuery("ad.doubleclick.net", qType = DnsPacketParser.TYPE_A)
        val parsed = DnsPacketParser.parseDnsQuery(packet, packet.size)

        assertNotNull(parsed)
        parsed!!
        assertEquals("ad.doubleclick.net", parsed.domain)
        assertEquals(DnsPacketParser.TYPE_A, parsed.qType)
        assertEquals(53, parsed.destPort)

        val response = DnsPacketParser.buildBlockedResponse(packet, parsed, useNxDomain = false)
        // Verify IPv4 header fields: version 4, protocol 17, swapped IPs
        assertEquals(0x45.toByte(), response[0])
        assertEquals(17.toByte(), response[9])
        // Source IP in response (12..15) equals Dest IP of query (10.111.222.2)
        assertEquals(10.toByte(), response[12])
        assertEquals(111.toByte(), response[13])
        assertEquals(222.toByte(), response[14])
        assertEquals(2.toByte(), response[15])

        // Verify DNS QR=1, RCODE=0, ANCOUNT=1, and last 4 bytes = 0.0.0.0
        val dnsStart = 28
        assertEquals(0x81.toByte(), response[dnsStart + 2]) // QR=1, RD=1
        assertEquals(0x80.toByte(), response[dnsStart + 3]) // RA=1, RCODE=0
        assertEquals(1, response[dnsStart + 7].toInt()) // ANCOUNT = 1
        assertEquals(0.toByte(), response[response.size - 4])
        assertEquals(0.toByte(), response[response.size - 3])
        assertEquals(0.toByte(), response[response.size - 2])
        assertEquals(0.toByte(), response[response.size - 1])
    }

    @Test
    fun `crafts NXDOMAIN response when enabled`() {
        val packet = buildSampleIpv4UdpDnsQuery("ads.tiktok.com", qType = DnsPacketParser.TYPE_A)
        val parsed = DnsPacketParser.parseDnsQuery(packet, packet.size)!!

        val response = DnsPacketParser.buildBlockedResponse(packet, parsed, useNxDomain = true)
        val dnsStart = 28
        assertEquals(0x83.toByte(), response[dnsStart + 3]) // RA=1, RCODE=3 (NXDOMAIN)
        assertEquals(0, response[dnsStart + 7].toInt()) // ANCOUNT = 0
    }

    @Test
    fun `ignores non-DNS port packets`() {
        val packet = buildSampleIpv4UdpDnsQuery("example.com", destPort = 443)
        assertNull(DnsPacketParser.parseDnsQuery(packet, packet.size))
    }

    private fun buildSampleIpv4UdpDnsQuery(
        domain: String,
        qType: Int = DnsPacketParser.TYPE_A,
        destPort: Int = 53
    ): ByteArray {
        val qNameBytes = mutableListOf<Byte>()
        domain.split('.').forEach { label ->
            qNameBytes.add(label.length.toByte())
            label.toByteArray(Charsets.US_ASCII).forEach { qNameBytes.add(it) }
        }
        qNameBytes.add(0)

        val dnsLen = 12 + qNameBytes.size + 4
        val udpLen = 8 + dnsLen
        val totalLen = 20 + udpLen
        val buffer = ByteBuffer.allocate(totalLen).order(ByteOrder.BIG_ENDIAN)

        // IPv4 header
        buffer.put(0x45.toByte())
        buffer.put(0x00.toByte())
        buffer.putShort(totalLen.toShort())
        buffer.putShort(1)
        buffer.putShort(0)
        buffer.put(64.toByte())
        buffer.put(17.toByte())
        buffer.putShort(0)
        buffer.put(byteArrayOf(10, 111, 222.toByte(), 1))
        buffer.put(byteArrayOf(10, 111, 222.toByte(), 2))

        // UDP header
        buffer.putShort(51234.toShort())
        buffer.putShort(destPort.toShort())
        buffer.putShort(udpLen.toShort())
        buffer.putShort(0)

        // DNS header
        buffer.putShort(0x1234.toShort()) // TxID
        buffer.putShort(0x0100.toShort()) // Standard query, RD=1
        buffer.putShort(1) // QDCOUNT
        buffer.putShort(0)
        buffer.putShort(0)
        buffer.putShort(0)

        // QNAME + QTYPE + QCLASS
        buffer.put(qNameBytes.toByteArray())
        buffer.putShort(qType.toShort())
        buffer.putShort(1)

        return buffer.array()
    }
}
