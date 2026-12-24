package dev.piko.desktop.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.runComposeUiTest
import dev.piko.desktop.DesktopPikoPlatform
import dev.piko.desktop.DesktopSettingsStore
import dev.piko.ui.components.ContextMenuArea
import dev.piko.ui.components.MouseGestureHandlers
import dev.piko.ui.components.MouseNavigationGestureHost
import dev.piko.ui.components.RegisterMouseGestureHandlers
import dev.piko.ui.components.SheetAction
import dev.piko.ui.platform.LocalPikoPlatform
import dev.piko.ui.theme.PikoTheme
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class MouseGestureUiTest {
    private val platform = DesktopPikoPlatform(DesktopSettingsStore(File.createTempFile("piko-gesture", ".properties")))

    @Test
    fun `right drag left triggers back without opening context menu while right click opens menu`() = runComposeUiTest {
        var backCount by mutableIntStateOf(0)
        setContent {
            CompositionLocalProvider(LocalPikoPlatform provides platform) {
                PikoTheme {
                    MouseNavigationGestureHost {
                        RegisterMouseGestureHandlers(
                            MouseGestureHandlers(
                                canBack = { true },
                                onBack = {
                                    backCount++
                                    true
                                },
                            ),
                        )
                        ContextMenuArea(
                            actions = { listOf(SheetAction(Icons.Outlined.Download, "下载", {})) },
                        ) {
                            Box(Modifier.fillMaxSize().testTag("surface")) {
                                Text("content")
                            }
                        }
                    }
                }
            }
        }

        // 右键左划：触发返回且不弹右键菜单
        onNodeWithTag("surface").performMouseInput {
            moveTo(Offset(300f, 200f))
            press(MouseButton.Secondary)
            moveTo(Offset(260f, 200f))
            moveTo(Offset(180f, 200f))
            release(MouseButton.Secondary)
        }
        waitForIdle()
        assertEquals(1, backCount)
        onNodeWithText("下载").assertDoesNotExist()

        // 普通右键单击：不触发返回且正常弹出右键菜单
        onNodeWithTag("surface").performMouseInput { rightClick(Offset(200f, 200f)) }
        waitForIdle()
        assertEquals(1, backCount)
        onNodeWithText("下载").assertExists()
    }

    @Test
    fun `horizontal trackpad scroll swipe triggers back and forward`() = runComposeUiTest {
        var backCount by mutableIntStateOf(0)
        var forwardCount by mutableIntStateOf(0)
        setContent {
            CompositionLocalProvider(LocalPikoPlatform provides platform) {
                PikoTheme {
                    MouseNavigationGestureHost {
                        RegisterMouseGestureHandlers(
                            MouseGestureHandlers(
                                canBack = { true },
                                onBack = {
                                    backCount++
                                    true
                                },
                                canForward = { true },
                                onForward = {
                                    forwardCount++
                                    true
                                },
                            ),
                        )
                        Box(Modifier.fillMaxSize().testTag("swipe_surface"))
                    }
                }
            }
        }

        // 触控板双指右滑（delta.x < 0）触发返回
        onNodeWithTag("swipe_surface").performMouseInput {
            moveTo(Offset(200f, 200f))
            scroll(-1.5f, androidx.compose.ui.test.ScrollWheel.Horizontal)
            scroll(-1.5f, androidx.compose.ui.test.ScrollWheel.Horizontal)
        }
        waitForIdle()
        assertEquals(1, backCount)
        assertEquals(0, forwardCount)
    }
}
