package com.hmy0901.yuacallrecorder.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SemVerTest {
    @Test
    fun comparesProjectPrereleasesNumericallyBeforeFinalRelease() {
        assertInPrecedenceOrder(
            "0.1.0-alpha.1", "0.1.0-alpha.2", "0.1.0-alpha.10",
            "0.1.0-beta.1", "0.1.0-rc.1", "0.1.0"
        )
    }

    @Test
    fun followsSemVerIdentifierPrecedenceRules() {
        assertInPrecedenceOrder(
            "1.0.0-alpha", "1.0.0-alpha.1", "1.0.0-alpha.beta", "1.0.0-beta",
            "1.0.0-beta.2", "1.0.0-beta.11", "1.0.0-rc.1", "1.0.0"
        )
        assertInPrecedenceOrder("1.0.0-9999", "1.0.0-A", "1.0.0-a", "1.0.0-a.0")
        assertInPrecedenceOrder("1.8.10", "1.9.0", "1.10.0", "2.0.0-0")
    }

    @Test
    fun acceptsOneOptionalVAndIgnoresBuildMetadataInPrecedence() {
        val release = parse("v0.1.0-alpha.1+build.0001")
        assertEquals("alpha.1", release.preRelease)
        assertEquals("build.0001", release.buildMetadata)
        assertEquals("0.1.0-alpha.1+build.0001", release.toString())
        assertEquals(0, release.compareTo(parse("0.1.0-alpha.1")))
        assertEquals(0, release.compareTo(parse("0.1.0-alpha.1+other-build")))
        assertEquals("1.0.0-01alpha.-+00", parse("1.0.0-01alpha.-+00").toString())
    }

    @Test
    fun parsesAndSortsNumbersLargerThanLong() {
        assertInPrecedenceOrder(
            "9223372036854775808.0.0",
            "9999999999999999999.0.0",
            "10000000000000000000.0.0"
        )
        assertInPrecedenceOrder(
            "1.0.0-alpha.99999999999999999999999999999999999",
            "1.0.0-alpha.100000000000000000000000000000000000"
        )
    }

    @Test
    fun rejectsMalformedVersionsWithoutTrimmingOrCoercing() {
        for (version in listOf(
            "", "1", "1.0", "1.0.0.0", "-1.0.0", "1.0.-1", "01.0.0", "1.00.0", "1.0.00",
            "1.0.0-alpha.01", "1.0.0-00", "1.0.0-", "1.0.0+", "1.0.0-alpha..1", "1.0.0-.alpha",
            "1.0.0-alpha.", "1.0.0+build..1", "1.0.0+.build", "1.0.0+build.", "1.0.0+x+y",
            "1.0.0-alpha_beta", "1.0.0-beta.１", "1.0.0+β", "vv1.0.0", "V1.0.0",
            " 1.0.0", "1.0.0 ", "1.0.0\n", "v 1.0.0"
        )) {
            assertNull("Invalid version: $version", SemVer.parse(version))
        }
    }

    private fun parse(value: String): SemVer = requireNotNull(SemVer.parse(value))

    private fun assertInPrecedenceOrder(vararg text: String) {
        text.map(::parse).zipWithNext().forEach { (first, second) ->
            assertTrue("$first must precede $second", first < second)
            assertTrue("$second must follow $first", second > first)
        }
    }
}
