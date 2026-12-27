package com.jerocine.tv.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 首页 hero 蒙层口径（2026-12-27 用户：蒙层有点厚，看不清图）。
 *
 * 改前首页 hero 叠了两层整幅/底部渐变：
 *   整幅 jc_title_scrim（#CC0B0B0F 80% → #800B0B0F 50% → 透明）
 *   + 底部 148dp jc_hero_bottom_scrim（#E60B0B0F 90% → #800B0B0F 50% → 透明）。
 * 改后：整幅那层摘掉，只保底部 148dp，并用首页专用 jc_home_hero_scrim 降一档
 * （#CC0B0B0F 80% → #730B0B0F 45% → 透明）。
 *
 * 锁三件事：
 * 1. 首页 hero 不再挂整幅 jc_title_scrim（上半幅放开）；
 * 2. 首页专用的底部渐变数值就是减弱后的那组（防有人顺手改回厚值/直接复用详情页那支）；
 * 3. 详情页共用的 jc_hero_bottom_scrim / 播放器的 jc_title_scrim 没被牵连改动。
 */
class HeroScrimTest {

    private val moduleDir = File(".").absoluteFile
    private val headerLayout = File(moduleDir, "src/main/res/layout/item_home_dashboard_header.xml")
    private val detailLayout = File(moduleDir, "src/main/res/layout/fragment_detail.xml")
    private val homeScrim = File(moduleDir, "src/main/res/drawable/jc_home_hero_scrim.xml")
    private val sharedScrim = File(moduleDir, "src/main/res/drawable/jc_hero_bottom_scrim.xml")

    private fun parse(file: File): Element {
        assertTrue("文件不存在: ${file.absolutePath}", file.exists())
        return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement
    }

    /** 读 gradient 的某个属性（找不到返回 null） */
    private fun gradientAttr(root: Element, attr: String): String? {
        val list = root.getElementsByTagName("gradient")
        if (list.length == 0) return null
        val e = list.item(0) as Element
        return e.getAttribute(attr).ifEmpty { null }
    }

    @Test
    fun `首页 hero 不再挂整幅遮罩 只保底部渐变`() {
        val text = headerLayout.readText()
        assertFalse(
            "首页 hero 不得再引用整幅 @drawable/jc_title_scrim（上半幅要放开，2026-12-27 减弱口径）",
            text.contains("@drawable/jc_title_scrim"),
        )
        assertTrue("首页 hero 底部必须仍有可读性衬底", text.contains("@drawable/jc_home_hero_scrim"))
        assertTrue("底部遮罩高度保持 148dp", text.contains("android:layout_height=\"148dp\""))
    }

    @Test
    fun `首页底部渐变就是减弱后的数值`() {
        val root = parse(homeScrim)
        assertEquals("90", gradientAttr(root, "android:angle"))
        assertEquals("#CC0B0B0F", gradientAttr(root, "android:startColor"))
        assertEquals("#730B0B0F", gradientAttr(root, "android:centerColor"))
        assertEquals("@android:color/transparent", gradientAttr(root, "android:endColor"))
    }

    @Test
    fun `详情页共用的底部遮罩与播放器整幅遮罩未被牵连`() {
        // 详情页仍用共用那支（原值不动）
        assertTrue(
            "详情页的底部遮罩不应被本次首页调整改动",
            detailLayout.readText().contains("@drawable/jc_hero_bottom_scrim"),
        )
        val shared = parse(sharedScrim)
        assertEquals("#E60B0B0F", gradientAttr(shared, "android:startColor"))
        assertEquals("#800B0B0F", gradientAttr(shared, "android:centerColor"))

        // 播放器共用的整幅遮罩文件本身未被改（仍是 80%→50%→透明）
        val titleScrim = File(moduleDir.parentFile, "player-core/src/main/res/drawable/jc_title_scrim.xml")
        if (titleScrim.exists()) {
            val root = parse(titleScrim)
            assertEquals("#800B0B0F", gradientAttr(root, "android:centerColor"))
            assertEquals("@android:color/transparent", gradientAttr(root, "android:endColor"))
        }
    }
}