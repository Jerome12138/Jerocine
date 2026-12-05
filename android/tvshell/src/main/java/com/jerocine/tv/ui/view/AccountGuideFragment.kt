package com.jerocine.tv.ui.view

import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.jerocine.shell.data.ServiceLocator
import com.jerocine.shell.vm.AccountGuideKind
import com.jerocine.shell.vm.RegisterEntryMode
import com.jerocine.shell.vm.RegisterEntryText
import com.jerocine.tv.R
import kotlinx.coroutines.launch

/**
 * 账号引导页（M6 Task 37 第二轮）。
 *
 * 规格硬约束，逐条守住：
 * 1. **不发任何注册 / 激活 / 重置请求**——本类只读一次 `auth/register-config`（只为选文案），
 *    其余没有任何写请求；
 * 2. **不内嵌 WebView**——没有 WebView、没有加载外部页面；
 * 3. **唯一可点按钮是「返回登录」**——`guide_back` 是布局里唯一的 Button/clickable；
 * 4. **站点地址来自既有站点配置**（`ServiceLocator.effectiveApiBase`），**不写字面量域名**。
 */
class AccountGuideFragment : Fragment(R.layout.fragment_account_guide) {

    private val kind: AccountGuideKind by lazy {
        val raw = requireArguments().getString(ARG_KIND)
        AccountGuideKind.values().firstOrNull { it.name == raw } ?: AccountGuideKind.REGISTER
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val subtitle = view.findViewById<TextView>(R.id.guide_subtitle)
        val lineA = view.findViewById<TextView>(R.id.guide_line_a)
        val lineB = view.findViewById<TextView>(R.id.guide_line_b)
        val site = view.findViewById<TextView>(R.id.guide_site)
        val back = view.findViewById<Button>(R.id.guide_back)

        fun render(mode: RegisterEntryMode) {
            val text = if (kind == AccountGuideKind.REGISTER) {
                RegisterEntryText.registerText(mode)
            } else {
                RegisterEntryText.text(kind)
            }
            subtitle.text = text.title
            lineA.text = text.lineA
            lineB.text = text.lineB
            // 站点地址：供用户手动去网页版操作。web 版不显示（用户已在站上），安卓显示是规格要求。
            val base = ServiceLocator.effectiveApiBase.orEmpty().trimEnd('/')
            site.isVisible = base.isNotBlank()
            site.text = "站点地址：$base"
        }

        // 注册分支先按「未开放」渲染，配置回来再按实际 mode 更新（失败也不影响文案可读）
        render(RegisterEntryMode.DISABLED)
        back.setOnClickListener { requireActivity().onBackPressedDispatcher.onBackPressed() }

        if (kind != AccountGuideKind.REGISTER) return

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                // 只读一次配置，用于选文案；**不发起注册**
                val config = runCatching { ServiceLocator.api.registerConfig() }.getOrNull()
                render(RegisterEntryText.entryMode(config?.mode, config?.smtpReady == true))
            }
        }
    }

    companion object {
        private const val ARG_KIND = "guide_kind"

        fun newInstance(kind: AccountGuideKind) = AccountGuideFragment().apply {
            arguments = bundleOf(ARG_KIND to kind.name)
        }
    }
}
