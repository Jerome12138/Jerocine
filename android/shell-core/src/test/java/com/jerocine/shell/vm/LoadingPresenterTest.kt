package com.jerocine.shell.vm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 加载态骨架位（M6 Task 29 第二轮）：一条用例覆盖三处页面
 * ——分类库 / 详情 / 搜索的 LOADING 都由 [LoadingPresenter] / [ListStatePresenter] 给位，
 * 所以钉住这两个出口即等于钉住三页。
 */
class LoadingPresenterTest {

    @Test
    fun loadingShowsSkeletonInsteadOfSpinner() {
        val r = LoadingPresenter.present(loading = true)
        assertTrue("LOADING 时骨架可见", r.skeletonVisible)
        assertFalse("LOADING 时不显示转圈（骨架替代而非叠加）", r.progressVisible)
    }

    @Test
    fun notLoadingHidesSkeleton() {
        val r = LoadingPresenter.present(loading = false)
        assertFalse(r.skeletonVisible)
        assertFalse(r.progressVisible)
    }

    @Test
    fun searchLoadingGoesThroughSameRule() {
        // 搜索页走 ListStatePresenter，其骨架位必须与 LoadingPresenter 同源
        val s = ListStatePresenter.search(true, null, 0, "", "")
        assertTrue(s.skeletonVisible)
        assertFalse(s.listVisible)
        assertFalse(s.messageVisible)
    }
}
