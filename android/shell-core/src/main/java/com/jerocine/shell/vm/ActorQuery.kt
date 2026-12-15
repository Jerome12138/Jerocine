package com.jerocine.shell.vm

/**
 * 演员页筛选 → `GET /films/by-actor` 查询参数（M6 Task 34）。纯逻辑，**不发请求**。
 *
 * 两条硬约束：
 * 1. **未设置的字段绝不出现在 query 里**（不传空串）。空串会让服务端当成「按空值过滤」，
 *    把本该显示的片子滤掉；少传一个键比传空值安全。
 * 2. **年份区间反序时在本地交换**（不报错、不静默产出反序）。理由：用户拖左边拖到超过右边
 *    是常见误操作，静默产出的反序 query 在服务端大概率返回空列表，看起来像「这个演员没片」，
 *    这种「静默空结果」比一个明确的中文提示更难排查；交换一步就能得到用户本来想要的区间。
 */
object ActorQuery {

    /** 单页条数：与分类库一致，TV 4 列 × 4 行左右 */
    const val PAGE_SIZE = 24

    /**
     * @return query map；**姓名为空时返回 null**（不发起没有意义的请求）
     */
    fun of(
        name: String?,
        yearFrom: Int? = null,
        yearTo: Int? = null,
        pid: Long? = null,
        page: Int = 1,
    ): Map<String, String>? {
        val trimmedName = name?.trim().orEmpty()
        if (trimmedName.isEmpty()) return null

        val out = LinkedHashMap<String, String>()
        out["name"] = trimmedName

        // 反序就地交换
        val (from, to) = if (yearFrom != null && yearTo != null && yearFrom > yearTo) {
            yearTo to yearFrom
        } else {
            yearFrom to yearTo
        }
        if (from != null) out["yearFrom"] = from.toString()
        if (to != null) out["yearTo"] = to.toString()
        if (pid != null && pid > 0) out["pid"] = pid.toString()

        out["page"] = (if (page <= 0) 1 else page).toString()
        out["size"] = PAGE_SIZE.toString()
        return out
    }
}
