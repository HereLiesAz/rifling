package com.azzahid.jezail

import com.azzahid.jezail.core.services.ServerReport
import com.azzahid.jezail.core.services.ServerReportBoard
import com.azzahid.jezail.core.services.ServerState
import com.azzahid.jezail.core.services.StartFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.BindException

class ServerReportTest {

    @Test fun theBoardStartsStoppedAndEveryStatementRaisesTheSequence() {
        val board = ServerReportBoard()
        assertEquals(ServerReport(0, ServerState.Stopped), board.report.value)
        val first = board.publish(ServerState.Starting)
        val second = board.publish(ServerState.Running("127.0.0.1", 8080))
        assertEquals(1, first.seq)
        assertEquals(2, second.seq)
        assertEquals(second, board.report.value)
    }

    @Test fun anIdenticalStatementIsStillANewReport() {
        val board = ServerReportBoard()
        board.publish(ServerState.Stopped)
        board.publish(ServerState.Stopped)
        assertEquals(2L, board.report.value.seq)
    }

    @Test fun aPortInUseIsExplainedWithThePort() {
        val e = BindException("Address already in use")
        assertEquals(
            "Port 8080 is already in use. Choose another port, or stop whatever is using it.",
            StartFailure.reason(e, 8080),
        )
    }

    @Test fun aPortInUseIsRecognisedThroughWrappingExceptions() {
        val e = RuntimeException("start failed", java.io.IOException("io", BindException("bind: Address already in use")))
        assertTrue(StartFailure.reason(e, 9090).startsWith("Port 9090 is already in use."))
    }

    @Test fun aPrivilegedPortIsExplained() {
        val e = BindException("bind failed: EACCES (Permission denied)")
        assertEquals(
            "Android does not let this app listen on port 80. Choose a port from 1024 up.",
            StartFailure.reason(e, 80),
        )
    }

    @Test fun anyOtherBindFailureNamesThePortAndTheCause() {
        assertEquals(
            "The bridge could not listen on port 8080: Cannot assign requested address.",
            StartFailure.reason(BindException("Cannot assign requested address"), 8080),
        )
    }

    @Test fun anyOtherFailureCarriesItsMessageOrAtLeastItsType() {
        assertEquals("The bridge could not start: boom.", StartFailure.reason(IllegalStateException("boom"), 8080))
        assertEquals("The bridge could not start: IllegalStateException.", StartFailure.reason(IllegalStateException(), 8080))
    }
}
