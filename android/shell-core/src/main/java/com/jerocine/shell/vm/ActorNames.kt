package com.jerocine.shell.vm

/**
 * `FilmDetail.actor` / `director` 这类人名字段的拆分（M6 Task 34）。纯逻辑，不发请求。
 *
 * 分隔符要覆盖中文语料里实际出现的三种：半角逗号 `,`、全角逗号 `，`、顿号 `、`。
 * **不做简繁/异体/拼音归一**——「张国荣」与「張國榮」在本任务里是两个人：
 * 简繁映射不在范围内，硬归一反而会把不同演员错配成同一人。只做 trim 后按名字去重。
 */
object ActorNames {

    private val SEPARATORS = charArrayOf(',', '，', '、')

    /**
     * @return 拆分后的姓名列表；**无有效名字时返回空列表**（视图据此整块隐藏，
     *   不渲染一个空的「演员：」标签）
     */
    fun split(raw: String?): List<String> = raw.orEmpty()
        .split(*SEPARATORS)
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
}
