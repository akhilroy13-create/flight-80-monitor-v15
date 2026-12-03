package com.flight80.monitor.rtsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RtspUrlBuilderTest {

    @Test
    fun buildsValidImouSubstreamUrlByDefaultWithDefaultPort() {
        val result = RtspUrlBuilder.build(
            rawIpOrHost = "192.168.1.108",
            rawPort = "",
            username = "admin",
            password = "SamplePassword123",
        )

        assertTrue(result is RtspValidationResult.Valid)
        val valid = result as RtspValidationResult.Valid
        assertEquals(554, valid.port)
        assertEquals(CameraStream.SUBSTREAM, valid.stream)
        assertEquals(
            "rtsp://admin:SamplePassword123@192.168.1.108:554/cam/realmonitor?channel=1&subtype=1",
            valid.rtspUri,
        )
        assertEquals(
            "rtsp://192.168.1.108:554/cam/realmonitor?channel=1&subtype=1",
            valid.sanitizedEndpoint,
        )
    }

    @Test
    fun buildsValidImouMainStreamUrlWhenMainStreamSelected() {
        val result = RtspUrlBuilder.build(
            rawIpOrHost = "192.168.1.108",
            rawPort = "554",
            username = "admin",
            password = "SamplePassword123",
            stream = CameraStream.MAIN_STREAM,
        )

        assertTrue(result is RtspValidationResult.Valid)
        val valid = result as RtspValidationResult.Valid
        assertEquals(554, valid.port)
        assertEquals(CameraStream.MAIN_STREAM, valid.stream)
        assertEquals(
            "rtsp://admin:SamplePassword123@192.168.1.108:554/cam/realmonitor?channel=1&subtype=0",
            valid.rtspUri,
        )
        assertEquals(
            "rtsp://192.168.1.108:554/cam/realmonitor?channel=1&subtype=0",
            valid.sanitizedEndpoint,
        )
    }

    @Test
    fun buildsSanitizedDisplayUrlForBothStreams() {
        assertEquals(
            "rtsp://192.168.1.50:554/cam/realmonitor?channel=1&subtype=1",
            RtspUrlBuilder.buildSanitizedDisplayUrl("192.168.1.50", "554", CameraStream.SUBSTREAM),
        )
        assertEquals(
            "rtsp://192.168.1.50:554/cam/realmonitor?channel=1&subtype=0",
            RtspUrlBuilder.buildSanitizedDisplayUrl("192.168.1.50", "554", CameraStream.MAIN_STREAM),
        )
    }

    @Test
    fun percentEncodesSpecialCharactersInCredentials() {
        val result = RtspUrlBuilder.build(
            rawIpOrHost = "192.168.1.50",
            rawPort = "8554",
            username = "cam@user",
            password = "p@ss:word/#1%",
        )

        assertTrue(result is RtspValidationResult.Valid)
        val valid = result as RtspValidationResult.Valid
        assertEquals(
            "rtsp://cam%40user:p%40ss%3Aword%2F%231%25@192.168.1.50:8554/cam/realmonitor?channel=1&subtype=1",
            valid.rtspUri,
        )
    }

    @Test
    fun rejectsOutOfRangePortAndInvalidIpv4Octet() {
        val badPort = RtspUrlBuilder.build(
            rawIpOrHost = "192.168.1.10",
            rawPort = "70000",
            username = "admin",
            password = "secret",
        )
        assertTrue(badPort is RtspValidationResult.Invalid)

        val badIp = RtspUrlBuilder.build(
            rawIpOrHost = "192.168.999.10",
            rawPort = "554",
            username = "admin",
            password = "secret",
        )
        assertTrue(badIp is RtspValidationResult.Invalid)
    }

    @Test
    fun redactsCredentialsFromErrorStrings() {
        val leaked = "Failed opening rtsp://admin:MySecret@192.168.1.55:554/cam/realmonitor?channel=1&subtype=1"
        val redacted = CredentialRedactor.redact(leaked)

        assertFalse(redacted.contains("MySecret"))
        assertFalse(redacted.contains("admin"))
        assertEquals(
            "Failed opening rtsp://***@192.168.1.55:554/cam/realmonitor?channel=1&subtype=1",
            redacted,
        )
    }
}
