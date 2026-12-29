package com.azzahid.jezail.core.services

import android.content.Context
import android.content.Intent
import com.azzahid.jezail.features.managers.MyPackageManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Executes only explicit operations against one already-selected installed package.
 *
 * The process assertion is deliberately named "process_visible": Android may hide other apps' processes,
 * so an absent process record must never be interpreted as proof that the app is stopped.
 */
internal class AndroidScenarioEnvironment(
    private val context: Context,
    private val packageName: String,
    private val uid: Int,
    private val isActive: () -> Boolean,
) : ScenarioEnvironment {
    override fun active(): Boolean = isActive()

    override suspend fun perform(operation: ScenarioOperation): StepOutcome {
        if (!active()) return StepOutcome.FAILED
        return try {
            when (operation) {
                ScenarioOperation.Launch -> {
                    val launch = context.packageManager.getLaunchIntentForPackage(packageName)
                        ?: return StepOutcome.FAILED
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(launch)
                    StepOutcome.PASSED
                }
                is ScenarioOperation.SendIntent -> {
                    require(operation.action.isNotBlank() && operation.action.length <= 256) { "Invalid intent action" }
                    context.sendBroadcast(Intent(operation.action).setPackage(packageName))
                    StepOutcome.PASSED
                }
                is ScenarioOperation.Assert -> when (operation.condition) {
                    "process_visible" -> {
                        val visible = withContext(Dispatchers.IO) {
                            MyPackageManager.getDiagnosticProcessSnapshot(packageName, uid).processes.isNotEmpty()
                        }
                        if (visible) StepOutcome.PASSED else StepOutcome.FAILED
                    }
                    "launch_intent_available" -> {
                        if (context.packageManager.getLaunchIntentForPackage(packageName) != null) StepOutcome.PASSED
                        else StepOutcome.FAILED
                    }
                    else -> StepOutcome.FAILED
                }
                is ScenarioOperation.Wait -> StepOutcome.FAILED
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            StepOutcome.FAILED
        }
    }

    override suspend fun pause(millis: Long) {
        delay(millis)
    }
}
