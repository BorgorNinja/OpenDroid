package dev.opendroid.app

import dev.opendroid.app.data.reporting.CrashReporter
import dev.opendroid.app.data.reporting.DeviceInfo
import dev.opendroid.app.data.reporting.DiagLog
import java.net.URLDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashReporterTest {

    private fun sampleDevice() = DeviceInfo(
        manufacturer = "TestManufacturerXyz",
        model = "TestModelXyz",
        androidVersion = "99.9-test",
        sdkInt = 4242,
        abi = "test-abi-xyz",
        appVersionName = "9.9-test",
        appVersionCode = 98765,
        locale = "xx-TEST",
    )

    private fun decodedQueryParam(url: String, name: String): String {
        val query = url.substringAfter("?", "")
        for (part in query.split("&")) {
            if (part.startsWith("$name=")) {
                return URLDecoder.decode(part.substring(name.length + 1), "UTF-8")
            }
        }
        throw AssertionError("missing query param '$name' in url: $url")
    }

    @Test
    fun `formatReport contains headings title fenced detail device fields and diag log`() {
        val detail = "java.lang.IllegalStateException: boom\n\tat dev.opendroid.app.MainActivity.onCreate(MainActivity.kt:42)"
        val diagLog = "[net] diag-entry-one\n[ui] diag-entry-two"
        val report = CrashReporter.formatReport(
            sampleDevice(),
            "Crash while opening chat",
            detail,
            diagLog,
        )

        val headings = report.lines().filter { it.startsWith("## ") }
        assertTrue("expected a '## Summary' heading, headings=$headings", headings.any { it.startsWith("## Summary") })
        assertTrue("expected at least 3 '## ' headings, headings=$headings", headings.size >= 3)
        assertTrue(
            "expected a diagnostics heading, headings=$headings",
            headings.any { it.contains("diagnos", ignoreCase = true) },
        )
        for (heading in listOf("## Summary", "## Device", "## App", "## Recent diagnostics", "## Details")) {
            assertTrue("expected exact heading '$heading', headings=$headings", headings.contains(heading))
        }
        assertTrue(
            "headings must appear in order Summary<Device<App<Recent diagnostics<Details: $headings",
            headings.indexOf("## Summary") < headings.indexOf("## Device") &&
                headings.indexOf("## Device") < headings.indexOf("## App") &&
                headings.indexOf("## App") < headings.indexOf("## Recent diagnostics") &&
                headings.indexOf("## Recent diagnostics") < headings.indexOf("## Details"),
        )

        assertTrue("report must contain the title", report.contains("Crash while opening chat"))

        for (field in listOf(
            "TestManufacturerXyz",
            "TestModelXyz",
            "99.9-test",
            "4242",
            "test-abi-xyz",
            "9.9-test",
            "98765",
            "xx-TEST",
        )) {
            assertTrue("report must contain device field value '$field':\n$report", report.contains(field))
        }

        val openingFence = report.indexOf("```")
        assertTrue("detail must be inside a fenced block, no opening fence:\n$report", openingFence >= 0)
        val closingFence = report.indexOf("```", openingFence + 3)
        assertTrue("detail fence must be closed:\n$report", closingFence > openingFence)
        val fencedDetail = report.substring(openingFence + 3, closingFence)
        assertTrue("fenced block must contain the detail:\n$fencedDetail", fencedDetail.contains(detail))

        assertTrue("report must contain diag log entries:\n$report", report.contains("diag-entry-one"))
        assertTrue("report must contain diag log entries:\n$report", report.contains("diag-entry-two"))
        assertTrue(
            "diag log section must come after the diagnostics heading:\n$report",
            report.indexOf("diag-entry-one") > report.indexOf("diagnos", ignoreCase = true),
        )
    }

    @Test
    fun `formatReport with empty diagLog renders no diagnostics recorded`() {
        val report = CrashReporter.formatReport(
            sampleDevice(),
            "Crash without diagnostics",
            "some stack trace",
            "",
        )
        assertTrue(
            "empty diagLog must render '(no diagnostics recorded)':\n$report",
            report.contains("(no diagnostics recorded)"),
        )

        val blankReport = CrashReporter.formatReport(
            sampleDevice(),
            "Crash with blank diagnostics",
            "some stack trace",
            "  \n ",
        )
        assertTrue(
            "blank diagLog must also render '(no diagnostics recorded)':\n$blankReport",
            blankReport.contains("(no diagnostics recorded)"),
        )
    }

    @Test
    fun `buildGitHubIssueUrl has issues-new prefix and round-trips encoded title`() {
        val title = "Crash when saving & loading? #42 café"
        val url = CrashReporter.buildGitHubIssueUrl(title, "body text")
        assertTrue(
            "url must start with the GitHub new-issue prefix: $url",
            url.startsWith("https://github.com/BorgorNinja/OpenDroid/issues/new"),
        )
        assertFalse("url must not contain literal spaces: $url", url.contains(" "))
        assertEquals(title, decodedQueryParam(url, "title"))
        assertEquals("body text", decodedQueryParam(url, "body"))
    }

    @Test
    fun `buildGitHubIssueUrl round-trips special characters in body`() {
        val body = "line one\nline & two ? # % + = café"
        val url = CrashReporter.buildGitHubIssueUrl("a title", body)
        assertEquals(body, decodedQueryParam(url, "body"))
        assertEquals("a title", decodedQueryParam(url, "title"))
    }

    @Test
    fun `buildGitHubIssueUrl truncates a 10000-char body to about 7000 chars`() {
        val body = "a".repeat(10_000)
        val url = CrashReporter.buildGitHubIssueUrl("Crash", body)
        val decodedBody = decodedQueryParam(url, "body")
        assertTrue(
            "decoded body length ${decodedBody.length} must be <= 7000 (truncated from 10000)",
            decodedBody.length <= 7000,
        )
        assertTrue(
            "decoded body length ${decodedBody.length} must stay close to 7000, not be emptied",
            decodedBody.length > 6000,
        )
        assertTrue("decoded body must keep the start of the original body", decodedBody.startsWith("aaaaaaaa"))
        assertTrue(
            "url length ${url.length} must be bounded well below the untruncated ~10000-char body",
            url.length <= 7200,
        )
    }

    @Test
    fun `buildGitHubIssueUrl leaves a short body untruncated`() {
        val body = "x".repeat(100)
        val url = CrashReporter.buildGitHubIssueUrl("Crash", body)
        assertEquals(body, decodedQueryParam(url, "body"))
    }

    @Test
    fun `DiagLog recent returns recorded messages in order with category tags`() {
        DiagLog.record("net", "crash-reporter-alpha-1")
        DiagLog.record("ui", "crash-reporter-beta-2")
        DiagLog.record("db", "crash-reporter-gamma-3")

        val recent = DiagLog.recent()

        val alphaLine = recent.lines().firstOrNull { it.contains("crash-reporter-alpha-1") }
        assertTrue("recent() must contain the first message:\n$recent", alphaLine != null)
        assertTrue("first line must carry its [net] category tag: $alphaLine", alphaLine!!.contains("[net]"))
        val betaLine = recent.lines().firstOrNull { it.contains("crash-reporter-beta-2") }
        assertTrue("recent() must contain the second message:\n$recent", betaLine != null)
        assertTrue("second line must carry its [ui] category tag: $betaLine", betaLine!!.contains("[ui]"))
        val gammaLine = recent.lines().firstOrNull { it.contains("crash-reporter-gamma-3") }
        assertTrue("recent() must contain the third message:\n$recent", gammaLine != null)
        assertTrue("third line must carry its [db] category tag: $gammaLine", gammaLine!!.contains("[db]"))

        val alphaIndex = recent.indexOf("crash-reporter-alpha-1")
        val betaIndex = recent.indexOf("crash-reporter-beta-2")
        val gammaIndex = recent.indexOf("crash-reporter-gamma-3")
        assertTrue(
            "messages must appear in record order (alpha before beta before gamma): ${alphaIndex} < ${betaIndex} < ${gammaIndex}\n$recent",
            alphaIndex >= 0 && alphaIndex < betaIndex && betaIndex < gammaIndex,
        )
    }

    @Test
    fun `DiagLog recent defaults to only the last 30 lines after 150 records`() {
        for (i in 0 until 150) {
            DiagLog.record("bulk", "bulk-message-%03d".format(i))
        }

        val recent = DiagLog.recent()
        val lines = recent.lines().filter { it.isNotBlank() }

        assertEquals("recent() must return only the last 30 lines by default:\n$recent", 30, lines.size)
        assertTrue("recent() must contain the last recorded message:\n$recent", recent.contains("bulk-message-149"))
        assertTrue(
            "recent() must contain bulk-message-120, the first of the last 30:\n$recent",
            recent.contains("bulk-message-120"),
        )
        assertFalse(
            "recent() must not contain bulk-message-119, just outside the last 30:\n$recent",
            recent.contains("bulk-message-119"),
        )
        assertFalse("recent() must not contain bulk-message-000:\n$recent", recent.contains("bulk-message-000"))
        val firstRetained = recent.indexOf("bulk-message-120")
        val lastRetained = recent.indexOf("bulk-message-149")
        assertTrue(
            "retained messages must keep record order: $firstRetained < $lastRetained",
            firstRetained >= 0 && firstRetained < lastRetained,
        )
    }
}
