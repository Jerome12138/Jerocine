package com.jerocine.tv.ui.view

import android.graphics.Bitmap
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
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
 * 登录弹层（2026-12-12 item6）。
 *
 * 从「整页登录（扫码 + 账号密码 + 软键盘 + 模式切换）」改成「居中弹层 + 只扫码」：
 * - 电视遥控器逐字输入账号密码体验极差，web TV 端本身也只提供扫码；
 * - 一进页面焦点就落在「关闭」以外的操作上，二维码首屏可见，不用翻页找。
 *
 * QR 生成与轮询逻辑沿用原实现（[LoginViewModel]），本次只改版式与入口集合。
 */
class LoginFragment : Fragment(R.layout.fragment_login) {
    private val viewModel: LoginViewModel by viewModels()

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val status = view.findViewById<TextView>(R.id.login_status)
        val retry = view.findViewById<Button>(R.id.login_retry)
        val close = view.findViewById<Button>(R.id.login_back)
        val guide = view.findViewById<Button>(R.id.login_guide)

        listOf<View>(retry, close, guide).forEach { it.installTvFocusAnimation() }

        // 弹层语义：返回键 = 关闭，不进入下一层
        close.setOnClickListener { dismiss() }
        retry.setOnClickListener { viewModel.start() }
        guide.setOnClickListener {
            // 注册引导页是账号体系的唯一入口（Task 37）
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
                        // 已批准：弹层关掉即回到来源页（不 popBackStack，避免把来源页也弹掉）
                        LoginUi.Approved -> dismiss()
                        is LoginUi.Error -> {
                            status.text = state.message
                            retry.isVisible = true
                        }
                    }
                }
            }
        }
    }

    private fun dismiss() {
        runCatching { requireActivity().onBackPressedDispatcher.onBackPressed() }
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
        fun newInstance() = LoginFragment()
    }
}