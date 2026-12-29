package com.denartes.nomad.cursor

import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformDiagnosticsTest {
    private val runId = "0123456789abcdef0123456789abcdef"
    private val reportPath = "/data/local/tmp/nomad_cursor_diag_$runId.report"

    @Test
    fun probeCommandUsesBoundedDurationAndQuotesApkPath() {
        val command = PlatformDiagnostics.buildProbeCommand(
            "/data/app/nomad cursor/base.apk",
            runId,
            reportPath,
            120
        )

        assertTrue(command.contains("CLASSPATH='/data/app/nomad cursor/base.apk'"))
        assertTrue(command.contains("UhidPersistenceProbeMain $runId '$reportPath' 120"))
        assertTrue(command.contains("</dev/null >/dev/null 2>&1 &"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun probeCommandRejectsInvalidRunId() {
        PlatformDiagnostics.buildProbeCommand(
            "/data/app/base.apk",
            "not-a-run-id",
            "/data/local/tmp/nomad_cursor_diag_not-a-run-id.report",
            120
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun probeCommandRejectsUnboundedDuration() {
        PlatformDiagnostics.buildProbeCommand(
            "/data/app/base.apk",
            runId,
            reportPath,
            10_000
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun probeCommandRejectsUnexpectedReportPath() {
        PlatformDiagnostics.buildProbeCommand(
            "/data/app/base.apk",
            runId,
            "/data/local/tmp/untrusted",
            120
        )
    }
}
