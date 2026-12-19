package com.azzahid.jezail

import com.azzahid.jezail.core.services.BridgeDevice
import com.azzahid.jezail.core.services.BridgeModel
import com.azzahid.jezail.core.services.BridgeRepository
import com.azzahid.jezail.core.services.BridgeServiceControl
import com.azzahid.jezail.core.services.BridgeSettings
import com.azzahid.jezail.core.services.ServerReportBoard
import com.azzahid.jezail.core.services.ServerState
import com.azzahid.jezail.ui.model.FridaUi
import com.azzahid.jezail.ui.model.RootState
import com.azzahid.jezail.ui.model.ServerPhase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.Executors

@OptIn(ExperimentalCoroutinesApi::class)
/**
 * The repository's work is launched in the test's background scope, which `advanceUntilIdle` deliberately does not run: these tests step
 * the scheduler with `runCurrent` and `advanceTimeBy`, which do.
 */
class BridgeRepositoryTest {

    private class FakeSettings(
        override var serverPort: Int = 9090,
        override var exposeLan: Boolean = false,
        override var startOnBoot: Boolean = false,
        override var adbPort: Int = 5555,
        override var authPin: String = "123456",
    ) : BridgeSettings

    /** Counts what the service was asked, so a test can see which port a start used. */
    private class FakeService : BridgeServiceControl {
        val starts = mutableListOf<Int>()
        var stops = 0
        override fun start(port: Int) { starts += port }
        override fun stop() { stops++ }
    }

    private class FakeDevice : BridgeDevice {
        var root = true
        var rootChecks = mutableListOf<Boolean>()
        var provisioned = 0
        var detectThread: String? = null
        var adbIsRunning = false
        var adbStartFailure: Exception? = null
        var adbStopFailure: Exception? = null
        var adbStarts = mutableListOf<Int>()
        var adbStops = 0
        var adbGate: CompletableDeferred<Unit>? = null
        var regenerated = 0
        var settingsForPin: FakeSettings? = null
        override val pinnedFridaVersion = "17.31.1"

        override fun detectRoot(fresh: Boolean): Boolean {
            rootChecks += fresh
            detectThread = Thread.currentThread().name
            return root
        }

        override fun ensureProvisioned() { provisioned++ }
        override fun regeneratePin() {
            regenerated++
            settingsForPin?.authPin = "654321"
        }

        override fun adbRunning() = adbIsRunning
        override suspend fun adbStart(port: Int) {
            adbGate?.await()
            adbStarts += port
            adbStartFailure?.let { throw it }
            adbIsRunning = true
        }

        override fun adbStop() {
            adbStops++
            adbStopFailure?.let { throw it }
            adbIsRunning = false
        }

        override fun frida() = FridaUi(false, null, pinnedFridaVersion)
    }

    private class Rig(scope: TestScope, val settings: FakeSettings, val device: FakeDevice, val board: ServerReportBoard = ServerReportBoard()) {
        val service = FakeService()
        val repo = BridgeRepository(
            settings = settings,
            device = device,
            service = service,
            reports = board.report,
            scope = scope.backgroundScope,
            io = StandardTestDispatcher(scope.testScheduler),
            deviceIp = { "192.168.1.20" },
        )
        val model: BridgeModel get() = repo.model.value
    }

    private fun TestScope.rig(
        settings: FakeSettings = FakeSettings(),
        device: FakeDevice = FakeDevice(),
        board: ServerReportBoard = ServerReportBoard(),
    ) = Rig(this, settings, device, board).also { device.settingsForPin = settings }

    // The saved port ---------------------------------------------------------------------------------------------------

    @Test fun savedPortIsShownFromTheFirstFrameAndUsedByStart() = runTest {
        val r = rig(FakeSettings(serverPort = 9090))
        assertEquals(9090, r.model.port)
        assertEquals(9090, r.model.ui().port)
        runCurrent()
        r.repo.start()
        assertEquals(listOf(9090), r.service.starts)
    }

    @Test fun theServicesDefaultPortIsNeverWrittenBackOverTheSavedOne() = runTest {
        val settings = FakeSettings(serverPort = 9090)
        val r = rig(settings)
        runCurrent()
        // What the old binder reported while stopped: the default port. The service now reports only what it actually bound.
        r.board.publish(ServerState.Stopped)
        r.repo.refresh()
        runCurrent()
        assertEquals(9090, settings.serverPort)
        assertEquals(9090, r.model.port)
        assertEquals(9090, r.model.ui().port)
    }

    @Test fun aRunningServerShowsItsOwnPortAndTheSavedPortSurvivesItsStop() = runTest {
        val settings = FakeSettings(serverPort = 9090)
        val r = rig(settings)
        runCurrent()
        r.board.publish(ServerState.Running("127.0.0.1", 8080))
        runCurrent()
        assertEquals(8080, r.model.ui().port)
        assertEquals("http://127.0.0.1:8080", r.model.address)
        r.board.publish(ServerState.Stopped)
        runCurrent()
        assertEquals(9090, r.model.ui().port)
        assertEquals(9090, settings.serverPort)
        assertNull(r.model.address)
    }

    @Test fun savePortChangesWhatTheNextStartUses() = runTest {
        val r = rig(FakeSettings(serverPort = 9090))
        runCurrent()
        assertNull(r.repo.savePort(7070))
        assertEquals(7070, r.settings.serverPort)
        r.repo.start()
        assertEquals(listOf(7070), r.service.starts)
    }

    @Test fun savePortRefusesAnInvalidPortAndARunningBridge() = runTest {
        val r = rig()
        runCurrent()
        assertEquals("Enter a whole number from 1024 to 65535.", r.repo.savePort(80))
        assertEquals("Enter a whole number from 1024 to 65535.", r.repo.savePort(70000))
        assertEquals(9090, r.settings.serverPort)
        r.board.publish(ServerState.Running("127.0.0.1", 9090))
        runCurrent()
        assertEquals("Stop the bridge before changing its port.", r.repo.savePort(7070))
        assertEquals(9090, r.settings.serverPort)
    }

    @Test fun savingAnotherPortClearsAStartFailure() = runTest {
        val r = rig()
        runCurrent()
        r.repo.start()
        r.board.publish(ServerState.Failed("Port 9090 is already in use."))
        runCurrent()
        assertTrue(r.model.server is ServerPhase.Failed)
        assertNull(r.repo.savePort(7070))
        assertEquals(ServerPhase.Stopped, r.model.server)
    }

    // Root -----------------------------------------------------------------------------------------------------------------

    @Test fun rootIsCheckedAndTheDeviceProvisionedOnce() = runTest {
        val r = rig()
        assertEquals(RootState.Checking, r.model.root)
        runCurrent()
        assertEquals(RootState.Granted, r.model.root)
        assertEquals(1, r.device.provisioned)
        assertEquals(listOf(false), r.device.rootChecks)
        assertEquals("123456", r.model.pin)
    }

    @Test fun withoutRootStartIsRefusedWithAReasonAndTheServiceIsNotAsked() = runTest {
        val r = rig(device = FakeDevice().apply { root = false })
        runCurrent()
        assertEquals(RootState.Missing, r.model.root)
        r.repo.start()
        val phase = r.model.server
        assertTrue(phase is ServerPhase.Failed)
        assertTrue((phase as ServerPhase.Failed).reason.startsWith("Root is needed"))
        assertTrue(r.service.starts.isEmpty())
    }

    @Test fun startWhileRootIsStillBeingCheckedIsRefusedNotQueued() = runTest {
        val r = rig()
        r.repo.start()
        assertTrue((r.model.server as ServerPhase.Failed).reason.startsWith("Still checking"))
        assertTrue(r.service.starts.isEmpty())
    }

    @Test fun recheckRootAsksAgainFreshAndRecovers() = runTest {
        val device = FakeDevice().apply { root = false }
        val r = rig(device = device)
        runCurrent()
        assertEquals(RootState.Missing, r.model.root)
        device.root = true
        r.repo.recheckRoot()
        assertEquals(RootState.Checking, r.model.root)
        runCurrent()
        assertEquals(RootState.Granted, r.model.root)
        assertEquals(listOf(false, true), device.rootChecks)
    }

    @Test fun aDetectionThatThrowsIsMissingRootNotACrash() = runTest {
        val device = object : BridgeDevice by FakeDevice() {
            override fun detectRoot(fresh: Boolean): Boolean = throw IllegalStateException("shell died")
        }
        val r = Rig2(this, device)
        runCurrent()
        assertEquals(RootState.Missing, r.repo.model.value.root)
    }

    private class Rig2(scope: TestScope, device: BridgeDevice) {
        val repo = BridgeRepository(
            settings = FakeSettings(), device = device, service = FakeService(), reports = ServerReportBoard().report,
            scope = scope.backgroundScope, io = StandardTestDispatcher(scope.testScheduler), deviceIp = { "192.168.1.20" },
        )
    }

    @Test fun rootDetectionAndProvisioningRunOnTheIoDispatcherNotTheCallersThread() {
        val executor = Executors.newSingleThreadExecutor { Thread(it, "fake-io") }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val device = FakeDevice()
            var provisionThread: String? = null
            val spying = object : BridgeDevice by device {
                override fun ensureProvisioned() { provisionThread = Thread.currentThread().name }
            }
            val repo = BridgeRepository(
                settings = FakeSettings(), device = spying, service = FakeService(), reports = ServerReportBoard().report,
                scope = scope, io = executor.asCoroutineDispatcher(), deviceIp = { "192.168.1.20" },
            )
            val callerThread = Thread.currentThread().name
            runBlocking { withTimeout(5_000) { repo.model.first { it.root != RootState.Checking } } }
            // With assertions on, kotlinx.coroutines appends " @coroutine#N" to the name of the thread a coroutine runs on.
            assertTrue(device.detectThread.orEmpty().startsWith("fake-io"))
            assertTrue(provisionThread.orEmpty().startsWith("fake-io"))
            assertNotEquals(callerThread, device.detectThread)
        } finally {
            scope.cancel()
            executor.shutdownNow()
        }
    }

    // The bridge's life cycle ---------------------------------------------------------------------------------------------

    @Test fun startShowsStartingUntilTheServiceSaysRunning() = runTest {
        val r = rig()
        runCurrent()
        r.repo.start()
        assertEquals(ServerPhase.Starting, r.model.server)
        r.board.publish(ServerState.Starting)
        runCurrent()
        assertEquals(ServerPhase.Starting, r.model.server)
        r.board.publish(ServerState.Running("127.0.0.1", 9090))
        runCurrent()
        assertEquals(ServerPhase.Running, r.model.server)
        assertEquals("http://127.0.0.1:9090", r.model.address)
        assertNull(r.model.pending)
    }

    @Test fun anExposedServerIsReportedAtTheDeviceAddress() = runTest {
        val r = rig(FakeSettings(exposeLan = true))
        runCurrent()
        r.board.publish(ServerState.Running("0.0.0.0", 9090))
        runCurrent()
        assertEquals("https://192.168.1.20:9090", r.model.address)
        assertEquals(true, r.model.runningExposed)
    }

    @Test fun aStartFailureFromTheServiceReachesTheUiWithItsReason() = runTest {
        val r = rig()
        runCurrent()
        r.repo.start()
        r.board.publish(ServerState.Starting)
        r.board.publish(ServerState.Failed("Port 9090 is already in use. Choose another port, or stop whatever is using it."))
        runCurrent()
        assertEquals(
            ServerPhase.Failed("Port 9090 is already in use. Choose another port, or stop whatever is using it."),
            r.model.server,
        )
        assertNull(r.model.pending)
        assertNull(r.model.address)
    }

    @Test fun aFailureThatAlreadyHappenedIsShownAfterTheScreenIsRecreated() = runTest {
        val board = ServerReportBoard()
        board.publish(ServerState.Failed("The bridge could not start: boom."))
        val r = rig(board = board)
        assertEquals(ServerPhase.Failed("The bridge could not start: boom."), r.model.server)
    }

    @Test fun aStartedServerIsRunningAgainAfterTheScreenIsRecreated() = runTest {
        val board = ServerReportBoard()
        board.publish(ServerState.Running("127.0.0.1", 9090))
        val r = rig(board = board)
        runCurrent()
        assertEquals(ServerPhase.Running, r.model.server)
        assertEquals("http://127.0.0.1:9090", r.model.address)
    }

    @Test fun stopWaitsForTheServiceAndIgnoresTheReportThatPredatesIt() = runTest {
        val r = rig()
        runCurrent()
        r.board.publish(ServerState.Running("127.0.0.1", 9090))
        runCurrent()
        r.repo.stop()
        assertEquals(ServerPhase.Stopping, r.model.server)
        assertEquals(1, r.service.stops)
        runCurrent()
        assertEquals(ServerPhase.Stopping, r.model.server)
        r.board.publish(ServerState.Stopped)
        runCurrent()
        assertEquals(ServerPhase.Stopped, r.model.server)
    }

    @Test fun restartPassesThroughStartingAndEndsRunningOnTheSavedPort() = runTest {
        val r = rig()
        runCurrent()
        r.board.publish(ServerState.Running("127.0.0.1", 9090))
        runCurrent()
        r.repo.restart()
        assertEquals(listOf(9090), r.service.starts)
        assertEquals(ServerPhase.Starting, r.model.server)
        runCurrent()
        assertEquals("the old Running report must not end the restart", ServerPhase.Starting, r.model.server)
        r.board.publish(ServerState.Starting)
        r.board.publish(ServerState.Running("0.0.0.0", 9090))
        runCurrent()
        assertEquals(ServerPhase.Running, r.model.server)
        assertEquals(true, r.model.runningExposed)
    }

    @Test fun aServiceThatNeverAnswersEndsAsAFailureNotAForeverStarting() = runTest {
        val r = rig()
        runCurrent()
        r.repo.start()
        advanceTimeBy(BridgeRepository.DEFAULT_TIMEOUT_MILLIS - 1)
        runCurrent()
        assertEquals(ServerPhase.Starting, r.model.server)
        advanceTimeBy(2)
        runCurrent()
        val phase = r.model.server
        assertTrue(phase is ServerPhase.Failed)
        assertTrue((phase as ServerPhase.Failed).reason.startsWith("The bridge did not report back"))
        assertNull(r.model.pending)
    }

    @Test fun startIsIgnoredWhileOneIsAlreadyInFlight() = runTest {
        val r = rig()
        runCurrent()
        r.repo.start()
        r.repo.start()
        assertEquals(1, r.service.starts.size)
    }

    // Exposure and the restart it needs --------------------------------------------------------------------------------

    @Test fun changingExposureWhileRunningNeedsARestartAndIsSaved() = runTest {
        val r = rig()
        runCurrent()
        r.board.publish(ServerState.Running("127.0.0.1", 9090))
        runCurrent()
        assertFalse(r.model.restartPending)
        r.repo.setExposed(true)
        assertTrue(r.settings.exposeLan)
        assertTrue(r.model.exposed)
        assertTrue(r.model.restartPending)
        r.repo.setExposed(false)
        assertFalse(r.model.restartPending)
    }

    @Test fun startOnBootIsSaved() = runTest {
        val r = rig()
        r.repo.setStartOnBoot(true)
        assertTrue(r.settings.startOnBoot)
        assertTrue(r.model.startOnBoot)
    }

    // ADB over TCP -----------------------------------------------------------------------------------------------------

    @Test fun adbStartIsRefusedInTheViewModelLayerWhileExposureIsOff() = runTest {
        val r = rig(FakeSettings(exposeLan = false))
        runCurrent()
        r.repo.startAdb()
        runCurrent()
        assertTrue(r.device.adbStarts.isEmpty())
        assertTrue(r.model.adb.error!!.contains("Reachable from other devices"))
        assertFalse(r.model.adb.busy)
    }

    @Test fun adbStartIsRefusedWithoutRoot() = runTest {
        val r = rig(FakeSettings(exposeLan = true), FakeDevice().apply { root = false })
        runCurrent()
        r.repo.startAdb()
        runCurrent()
        assertTrue(r.device.adbStarts.isEmpty())
        assertEquals("Root is needed to start ADB over TCP.", r.model.adb.error)
    }

    @Test fun adbStartRunsOnTheSavedAdbPortWhenExposureIsOn() = runTest {
        val r = rig(FakeSettings(exposeLan = true, adbPort = 5556))
        runCurrent()
        r.repo.startAdb()
        runCurrent()
        assertEquals(listOf(5556), r.device.adbStarts)
        assertTrue(r.model.adb.running)
        assertNull(r.model.adb.error)
        assertFalse(r.model.adb.busy)
        assertEquals(5556, r.model.adb.port)
    }

    @Test fun adbIsBusyWhileItRunsAndOnlyOnceAtATime() = runTest {
        val gate = CompletableDeferred<Unit>()
        val r = rig(FakeSettings(exposeLan = true), FakeDevice().apply { adbGate = gate })
        runCurrent()
        r.repo.startAdb()
        runCurrent()
        assertTrue(r.model.adb.busy)
        r.repo.startAdb()
        gate.complete(Unit)
        runCurrent()
        assertEquals(1, r.device.adbStarts.size)
        assertFalse(r.model.adb.busy)
    }

    @Test fun anAdbStartFailureBecomesAnErrorNotACrash() = runTest {
        val r = rig(FakeSettings(exposeLan = true), FakeDevice().apply { adbStartFailure = IOException("Failed to start ADB daemon") })
        runCurrent()
        r.repo.startAdb()
        runCurrent()
        assertEquals("Could not start ADB over TCP: Failed to start ADB daemon.", r.model.adb.error)
        assertFalse(r.model.adb.busy)
        assertFalse(r.model.adb.running)
    }

    @Test fun anAdbStopFailureBecomesAnErrorAndKeepsTheRunningState() = runTest {
        val device = FakeDevice().apply { adbIsRunning = true; adbStopFailure = IOException("Failed to stop ADB daemon") }
        val r = rig(device = device)
        runCurrent()
        assertTrue(r.model.adb.running)
        r.repo.stopAdb()
        runCurrent()
        assertEquals("Could not stop ADB over TCP: Failed to stop ADB daemon.", r.model.adb.error)
        assertTrue(r.model.adb.running)
        assertEquals(1, device.adbStops)
    }

    @Test fun adbStopIsAllowedWhileExposureIsOff() = runTest {
        val device = FakeDevice().apply { adbIsRunning = true }
        val r = rig(FakeSettings(exposeLan = false), device)
        runCurrent()
        r.repo.stopAdb()
        runCurrent()
        assertEquals(1, device.adbStops)
        assertFalse(r.model.adb.running)
        assertNull(r.model.adb.error)
    }

    @Test fun aNewAdbAttemptClearsTheOldError() = runTest {
        val device = FakeDevice().apply { adbStartFailure = IOException("nope") }
        val r = rig(FakeSettings(exposeLan = true), device)
        runCurrent()
        r.repo.startAdb()
        runCurrent()
        assertTrue(r.model.adb.error != null)
        device.adbStartFailure = null
        r.repo.startAdb()
        runCurrent()
        assertNull(r.model.adb.error)
        assertTrue(r.model.adb.running)
    }

    // PIN --------------------------------------------------------------------------------------------------------------

    @Test fun regeneratingThePinShowsTheNewOneFromTheSavedSettings() = runTest {
        val r = rig()
        runCurrent()
        assertEquals("123456", r.model.pin)
        r.repo.regeneratePin()
        runCurrent()
        assertEquals("654321", r.model.pin)
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(1, r.device.regenerated)
        assertEquals("654321", r.model.pin)
    }

    // The ADB port -------------------------------------------------------------------------------------------------------------

    @Test fun adbPortIsSavedWhileAdbIsStoppedAndRefusedWhileItRuns() = runTest {
        val r = rig()
        runCurrent()
        assertNull(r.repo.saveAdbPort(7777))
        assertEquals(7777, r.settings.adbPort)
        assertEquals(7777, r.model.adb.port)
        assertEquals("Enter a whole number from 1 to 65535.", r.repo.saveAdbPort(0))
        assertEquals("Enter a whole number from 1 to 65535.", r.repo.saveAdbPort(70000))
        assertEquals(7777, r.settings.adbPort)
    }
}
