package com.azzahid.jezail

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.azzahid.jezail.ui.screens.ServiceRow
import compose.conveyance.ConveySystem
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises UI callbacks without starting any system service. */
@RunWith(AndroidJUnit4::class)
class ServiceRowTest {
    @get:Rule val compose = createComposeRule()

    @Test fun stateAndActionShareTheServiceOffer() {
        val running = mutableStateOf(false)
        var starts = 0
        var stops = 0
        compose.setContent {
            ConveySystem {
                ServiceRow(
                    label = "HTTP Server",
                    isRunning = running.value,
                    canControl = true,
                    onStart = { starts++ },
                    onStop = { stops++ },
                    port = 8080,
                    portEditable = !running.value
                )
            }
        }
        compose.onNodeWithText("Start HTTP Server · stopped · port 8080").performClick()
        compose.runOnIdle {
            assertEquals(1, starts)
            assertEquals(0, stops)
            running.value = true
        }
        compose.onNodeWithText("Stop HTTP Server · running · port 8080").performClick()
        compose.runOnIdle { assertEquals(1, stops) }
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
    }

    @Test fun invalidPortCannotCommitAndValidPortCan() {
        val saved = mutableStateOf(8080)
        var writes = 0
        compose.setContent {
            ConveySystem {
                ServiceRow(
                    label = "HTTP Server",
                    isRunning = false,
                    canControl = true,
                    onStart = {},
                    onStop = {},
                    port = saved.value,
                    portEditable = true,
                    onPortChange = { writes++; saved.value = it }
                )
            }
        }
        compose.onNode(hasSetTextAction()).performTextReplacement("1023")
        compose.onNodeWithText("Save port").performClick()
        compose.runOnIdle {
            assertEquals(0, writes)
            assertEquals(8080, saved.value)
        }
        compose.onNode(hasSetTextAction()).performTextReplacement("9090")
        compose.onNodeWithText("Save port").performClick()
        compose.runOnIdle {
            assertEquals(1, writes)
            assertEquals(9090, saved.value)
        }
        compose.onNodeWithText("Save port").assertDoesNotExist()
    }
}
