package com.jerocine.shell.vm

import com.jerocine.shell.data.FilterTag
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 片库左栏「摊平成单列表」（2026-12-15）。
 *
 * 锁住的是重构前后的**数据等价**：顺序必须与接口的 `sortList` 一致
 * （线上实测顺序 Category / Plot / Area / Language / Year / **Sort**），
 * 每组先出一行标题、再出它的 chip；选中态跟着 `group.current`。
 *
 * 摊平的直接原因是嵌套 RecyclerView 形成独立焦点域，D-pad 在组末走不出去 ——
 * 用户报「只能切一个筛选组」「排序项看不到」，而服务端 `sortList` 里确实有 Sort。
 */
class CategoryFilterRowsTest {

    private fun group(key: String, title: String, options: List<String>, current: String = "") =
        CategoryFilterGroup(
            key = key,
            title = title,
            options = options.map { FilterTag(it, it) },
            current = current,
        )

    @Test
    fun `每组先出标题行 再出 chip`() {
        val rows = categoryFilterRows(
            listOf(
                group("Category", "类型", listOf("动作片", "喜剧片")),
                group("Sort", "排序", listOf("热度优先")),
            ),
        )
        // 类型(标题+2 chip) + 排序(标题+1 chip) = 5 行
        assertEquals(5, rows.size)
        assertEquals(CategoryFilterRow.Title("Category", "类型"), rows[0])
        assertEquals(CategoryFilterRow.Chip("Category", FilterTag("动作片", "动作片"), false), rows[1])
        assertEquals(CategoryFilterRow.Title("Sort", "排序"), rows[3])
        assertEquals(CategoryFilterRow.Chip("Sort", FilterTag("热度优先", "热度优先"), false), rows[4])
    }

    @Test
    fun `排序组不会被丢掉 它是最后一个组的标题加 chip`() {
        val rows = categoryFilterRows(
            listOf(
                group("Year", "年份", listOf("2027", "2026")),
                group("Sort", "排序", listOf("热度优先", "评分优先", "最新上线", "最近更新")),
            ),
        )
        assertEquals(CategoryFilterRow.Title("Sort", "排序"), rows[3])
        assertEquals(4, rows.drop(4).count { it is CategoryFilterRow.Chip })
    }

    @Test
    fun `选中态跟 group_current 一致`() {
        val rows = categoryFilterRows(listOf(group("Sort", "排序", listOf("热度优先", "评分优先"), current = "评分优先")))
        val chips = rows.filterIsInstance<CategoryFilterRow.Chip>()
        assertEquals(listOf(false, true), chips.map { it.selected })
    }

    @Test
    fun `空组只出标题行 不产生 chip`() {
        val rows = categoryFilterRows(listOf(group("Plot", "剧情", emptyList())))
        assertEquals(listOf(CategoryFilterRow.Title("Plot", "剧情")), rows)
    }
}
