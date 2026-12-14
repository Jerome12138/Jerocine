package com.jerocine.tv.ui.view

import android.graphics.Bitmap
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import android.app.Dialog
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.jerocine.shell.data.ServiceLocator
import com.jerocine.shell.platform.QrCache
import com.jerocine.shell.vm.AccountGuideKind
import com.jerocine.shell.vm.LoginUi
import com.jerocine.shell.vm.LoginViewModel
import com.jerocine.tv.NativeShellActivity
import com.jerocine.tv.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 扫码登录**弹窗**（2026-12-14 用户要求：做成弹窗，不要独立页面）。
 *
 * 上一版是普通 Fragment + `pushPage()`，靠 `onBackPressedDispatcher.onBackPressed()` 模拟关闭：
 * 视觉上像弹层，但**实际进了返回栈** —— 按返回会退一层页面栈、背景页面也被整个替换掉。
 * 现在改成真正的 `DialogFragment`：
 * - 不占返回栈：背景页面原样留着（弹窗自己画的压暗层就在它上面）
 * - modal：焦点被限制在弹窗内，关掉即回到原来的焦点
 * - 返回键关闭（Dialog 默认 cancelable），不触发页面导航
 *
 * 内容仍只有扫码（电视遥控器逐字输密码体验极差，web TV 端同样只提供扫码）。
 * QR 生成与配对轮询沿用 [LoginViewModel]，本轮只改窗口形态。
 */
class LoginDialogFragment : DialogFragment() {
    private val viewModel: LoginViewModel by viewModels()

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        // 全透明的全屏窗口：压暗层由弹窗自己的根布局画（fragment_login 的 #CC000000），
        // 窗口本身不能再有底色，否则卡片外圈会多出一层边。
        return Dialog(requireContext(), R.style.JcTransparentFullscreenDialog)
    }

    override fun onCreateView(
        inflater: android.view.LayoutInflater,
        container: android.view.ViewGroup?,
        savedInstanceState: Bundle?,
    ): View = inflater.inflate(R.layout.fragment_login, container, false)

    override fun onStart() {
        super.onStart()
        // 显式铺满整屏并把窗口底置透明。
        // `windowIsFloating=false` 在多数机型已是全屏，但部分 TV ROM 会按内容宽度收窄，
        // 压暗层就只盖住中间一块、四周露出底下的页面 —— 看着像「一个半透明小窗」。
        dialog?.window?.apply {
            setLayout(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val status = view.findViewById<TextView>(R.id.login_status)
        val retry = view.findViewById<Button>(R.id.login_retry)
        val close = view.findViewById<Button>(R.id.login_back)
        val guide = view.findViewById<Button>(R.id.login_guide)

        listOf<View>(retry, close, guide).forEach { it.installTvFocusAnimation() }

        // 弹层语义：返回键 = 关闭，不进入下一层
        close.setOnClickListener { closeDialog() }
        retry.setOnClickListener { viewModel.start() }
        guide.setOnClickListener {
            // 注册引导页是账号体系的唯一入口（Task 37）。
            // 先关弹窗再跳：不然弹窗会压在新页面上，用户得先按一次返回。
            closeDialog()
            (requireActivity() as NativeShellActivity).openAccountGuide(AccountGuideKind.REGISTER)
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect { state ->
                    when (state) {
                        LoginUi.Loading -> {
                            status.text = "正在获取配对码..."
                            retry.isVisible = false
                        }
                        is LoginUi.Pairing -> {
                            status.text = "用手机扫码确认后，此设备将自动登录"
                            retry.isVisible = false
                            bindQr(view, state.userCode)
                        }
                        // 已批准：关窗 + **通知底层页面按新登录态刷新**。
                        // 弹窗关掉不会重建底层页面，不通知的话金刚区还写着「登录」。
                        LoginUi.Approved -> {
                            val host = activity as? NativeShellActivity
                            closeDialog()
                            host?.onLoginSucceeded()
                        }
                        is LoginUi.Error -> {
                            status.text = state.message
                            retry.isVisible = true
                        }
                    }
                }
            }
        }
    }

    /**
     * 关窗。用私有名而不是 override `dismiss()`：
     * DialogFragment 自带 `dismiss()` / `dismissAllowingStateLoss()`，同名会被判「隐藏父类成员」；
     * 走 allowingStateLoss 是为了已批准/点关闭时即使此刻在保存状态也能关掉（不会抛异常）。
     */
    private fun closeDialog() {
        runCatching { dismissAllowingStateLoss() }
    }

    private fun bindQr(view: View, userCode: String) {
        view.findViewById<TextView>(R.id.login_code).text = userCode
        val content = ServiceLocator.serverBase.trimEnd('/') + "/device?code=" + userCode
        val qr = view.findViewById<ImageView>(R.id.login_qr)
        val spinner = view.findViewById<View>(R.id.login_qr_progress)

        // 2026-12-13 第 10 条：生成期间在二维码位置叠转圈。
        // 生成是纯 CPU 活（低端机上即使批量构造也要几十毫秒，冷启动首帧更慢），
        // 期间那里只是一块白底，不给动画就会被当成「界面卡住」。
        // 命中 QrCache 时同样先亮一下转圈再显示——统一节奏，避免「有时闪有时不闪」。
        spinner.isVisible = true
        viewLifecycleOwner.lifecycleScope.launch {
            // QrCache：配对轮询期间状态流会多次 emit，每次都调到这里。
            // 用缓存后同一段内容只生成一次（原实现每次重算 360x360 逐像素图，慢的根源）。
            val bitmap: Bitmap? = withContext(Dispatchers.Default) { QrCache.get(content, 360) }
            // 回调可能落在 view 销毁之后：runCatching 兜住，失败也要关掉转圈
            runCatching {
                if (bitmap != null) qr.setImageBitmap(bitmap)
                spinner.isVisible = false
            }
        }
    }

    companion object {
        const val TAG = "LoginDialog"
    }
}