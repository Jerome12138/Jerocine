package com.jerocine.tv.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.jerocine.shell.platform.ServiceLocatorPlatform
import com.jerocine.shell.vm.CategoryLibraryViewModel
import com.jerocine.shell.vm.UiState
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 片库页「切筛选 / 换排序」必须回到 Loading（2026-12-15 用户反馈）。
 *
 * 现象：片库左栏点「地区 / 年份 / 排序」后，右侧影片列表还是旧内容、没有任何加载提示，
 * 用户看不出在取数据。
 *
 * 根因在 `CategoryLibraryViewModel.refresh`：原来只在「还没成功过一次」时才置
 * `UiState.Loading`，一旦渲染过列表，后续筛选请求就把状态留在旧 `Success` 上。
 *
 * 断言点在**状态切换是同步发生的**（请求还没回来就该是 Loading）——
 * 列表是否保留由 Fragment 决定（保留是为了不丢焦点），VM 只负责状态。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CategoryLibraryLoadingStateTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        com.jerocine.shell.platform.ServiceLocatorPlatform.init(context)
    }

    @Test
    fun `切换筛选项后状态同步变为 Loading`() {
        val vm = CategoryLibraryViewModel()
        vm.load(pid = 1L, sort = "")
        assertTrue("首次加载应为 Loading", vm.state.value is UiState.Loading)

        vm.selectFilter("Area", "大陆")
        assertTrue(
            "点筛选后必须立刻回到 Loading（否则界面看不出在取数据）",
            vm.state.value is UiState.Loading,
        )
    }

    @Test
    fun `换排序值同样回到 Loading`() {
        val vm = CategoryLibraryViewModel()
        vm.load(pid = 1L, sort = "")
        vm.selectFilter("Sort", "hot")
        assertTrue("换排序也必须进 Loading", vm.state.value is UiState.Loading)
    }
}
