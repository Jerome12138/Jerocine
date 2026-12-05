package com.jerocine.shell.vm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 演员姓名的拆分与去重（M6 Task 34 第一轮）。 */
class ActorNamesTest {

    @Test
    fun `全角逗号与顿号都能拆分`() {
        assertEquals(listOf("张国荣", "梁朝伟"), ActorNames.split("张国荣，梁朝伟"))
        assertEquals(listOf("A", "B", "C"), ActorNames.split("A、B、C"))
        assertEquals(listOf("A", "B"), ActorNames.split("A,B"))
    }

    @Test
    fun `连续分隔符与空串被剔除`() {
        assertEquals(listOf("A", "B"), ActorNames.split("A,,B"))
        assertEquals(listOf("A", "B"), ActorNames.split("A、、 B"))
        assertEquals(listOf("A"), ActorNames.split(", ,A, ,"))
    }

    @Test
    fun `按拆分后的名字去重（含首尾空白差异）`() {
        assertEquals(listOf("张三"), ActorNames.split("张三,张三 , 张三"))
        assertEquals(listOf("张三", "李四"), ActorNames.split("张三,李四,张三"))
    }

    @Test
    fun `空字段返回空列表——视图整块隐藏`() {
        assertTrue(ActorNames.split(null).isEmpty())
        assertTrue(ActorNames.split("").isEmpty())
        assertTrue(ActorNames.split("  ,  , ").isEmpty())
    }

    @Test
    fun `不做简繁或智能归一——不同写法保留两条`() {
        // 简繁映射不在本任务范围：当成同一人反而会错配
        assertEquals(listOf("张国荣", "張國榮"), ActorNames.split("张国荣,張國榮"))
    }
}
