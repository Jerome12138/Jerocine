<script setup lang="ts">
import { reactive, ref } from 'vue'
import BaseButton from '@/components/base/BaseButton.vue'
import BaseIcon from '@/components/base/BaseIcon.vue'
import BaseTag from '@/components/base/BaseTag.vue'
import BaseSwitch from '@/components/base/BaseSwitch.vue'
import BaseSwitchRow from '@/components/base/BaseSwitchRow.vue'
import BaseEmpty from '@/components/base/BaseEmpty.vue'
import BasePagination from '@/components/base/BasePagination.vue'
import BaseSkeleton from '@/components/base/BaseSkeleton.vue'
import BaseDialog from '@/components/base/BaseDialog.vue'
import ManageButton from '@/components/manage/ManageButton.vue'
import ManageIconButton from '@/components/manage/ManageIconButton.vue'
import ManageInput from '@/components/manage/ManageInput.vue'
import ManageTextarea from '@/components/manage/ManageTextarea.vue'
import ManageSelect from '@/components/manage/ManageSelect.vue'
import ManageCheckbox from '@/components/manage/ManageCheckbox.vue'
import ManageSwitch from '@/components/manage/ManageSwitch.vue'
import ManageTabs from '@/components/manage/ManageTabs.vue'
import ManageCard from '@/components/manage/ManageCard.vue'
import ManageFormField from '@/components/manage/ManageFormField.vue'
import ManageFormActions from '@/components/manage/ManageFormActions.vue'
import ManageErrorState from '@/components/manage/ManageErrorState.vue'
import ManageSheet from '@/components/manage/ManageSheet.vue'
import ManageTable from '@/components/manage/ManageTable.vue'
import ManagePageHeader from '@/components/manage/ManagePageHeader.vue'
import ManagePanel from '@/components/manage/ManagePanel.vue'
import ManageFormGrid from '@/components/manage/ManageFormGrid.vue'
import StatusTag from '@/components/manage/StatusTag.vue'
import ManageCascader from '@/components/manage/ManageCascader.vue'
import ManageImageUpload from '@/components/manage/ManageImageUpload.vue'
import SchedulePicker from '@/components/manage/SchedulePicker.vue'
import ManageBatchBar from '@/components/manage/ManageBatchBar.vue'
import ManageRankList from '@/components/manage/ManageRankList.vue'
import type { ManageRankItem } from '@/components/manage/ManageRankList.vue'
import ManageEntityCell from '@/components/manage/ManageEntityCell.vue'
import BaseImage from '@/components/base/BaseImage.vue'
import BaseLightbox from '@/components/base/BaseLightbox.vue'
import BasePasswordField from '@/components/base/BasePasswordField.vue'
import type { FilmClass } from '@/types/manage'
import type { TabItem } from '@/components/manage/ManageTabs.vue'
import type { Column } from '@/components/manage/ManageTable.vue'
import type { StatusMap } from '@/components/manage/StatusTag.vue'

/**
 * 组件样式展示页（管理后台 · /manage/ui · 2026-12-18）
 * 目的：设计令牌 / 主题 / 公共组件的唯一可视化验收页。
 * 规则：本页只用公共组件 + 令牌（不允许颜色字面量，guard: design-system.spec.ts）。
 */

// ---- 色板：语义令牌（跟随主题实时变色） ----
const surfaceTokens: Array<[string, string]> = [
  ['--jc-bg-base', '页面底'],
  ['--jc-bg-surface', '卡片面'],
  ['--jc-bg-elevated', '浮层底'],
  ['--jc-bg-hover', '悬停底'],
  ['--jc-bg-active', '按下底'],
  ['--jc-bg-selected', '选中底'],
  ['--jc-bg-glass', '玻璃底']
]
const textTokens: Array<[string, string]> = [
  ['--jc-text-primary', '主文字'],
  ['--jc-text-secondary', '次文字'],
  ['--jc-text-muted', '弱文字'],
  ['--jc-text-disabled', '禁用文字'],
  ['--jc-text-link', '链接']
]
const lineTokens: Array<[string, string]> = [
  ['--jc-border-subtle', '细边框'],
  ['--jc-border-default', '默认边框'],
  ['--jc-border-strong', '强调边框'],
  ['--jc-border-ctrl', '控件边框'],
  ['--jc-border-ctrl-focus', '聚焦边框']
]
const statusTokens: Array<[string, string]> = [
  ['--jc-success', '成功'],
  ['--jc-warning', '警告'],
  ['--jc-danger', '危险'],
  ['--jc-info', '信息'],
  ['--jc-brand-primary', '品牌'],
  ['--jc-brand-purple', '品牌紫'],
  ['--jc-brand-cyan', '品牌青'],
  ['--jc-action', '主行动（后台主色）'],
  ['--jc-action-soft-ink', '主行动-soft 文字'],
  ['--jc-bg-selected', '选中底']
]
const shapeTokens: Array<[string, string]> = [
  ['--jc-radius-sm', '圆角 sm'],
  ['--jc-radius-md', '圆角 md'],
  ['--jc-radius-lg', '圆角 lg'],
  ['--jc-radius-xl', '圆角 xl'],
  ['--jc-shadow-sm', '阴影 sm'],
  ['--jc-shadow-md', '阴影 md'],
  ['--jc-shadow-lg', '阴影 lg']
]

// ---- 交互态 ----
const btnLoading = ref(false)
const inputVal = ref('')
const selectVal = ref<string | number>('movie')
const selectOpts = [
  { label: '电影', value: 'movie' },
  { label: '连续剧', value: 'tv' },
  { label: '综艺', value: 'show' },
  { label: '动漫', value: 'anime' }
]
/** 多选下拉示例（2026-12-28）：点整行即勾选、左侧复选框打勾、选完不收起 */
const multiSelectVal = ref<string[]>(['movie', 'anime'])
const textareaVal = ref('')
const checkboxA = ref(true)
const checkboxB = ref(false)
const switchBase = ref(true)
const switchRow = ref(false)
const manageSwitch = ref(true)
const tabVal = ref<'all' | 'on' | 'off'>('all')
const TABS: TabItem<'all' | 'on' | 'off'>[] = [
  { value: 'all', label: '全部', count: 12 },
  { value: 'on', label: '启用', count: 9 },
  { value: 'off', label: '停用', count: 3 }
]
const tabChip = ref('all')
const TABS_CHIP: TabItem[] = [
  { value: 'all', label: '全部', count: 12 },
  { value: 'healthy', label: '健康', count: 8 },
  { value: 'degraded', label: '降级', count: 1 }
]
const tabLine = ref('1')
const TABS_LINE: TabItem[] = [
  { value: '1', label: '基本信息' },
  { value: '2', label: '播放源' },
  { value: '3', label: '调度' }
]
const page = ref(2)
const pageSize = ref(10)
const tableSel = ref<Array<string | number>>([2])
const tableExp = ref<Array<string | number>>([1])
const batchCount = ref(3)
const rankItems: ManageRankItem[] = [
  { key: 1, name: '深空回响', value: '8,921' },
  { key: 2, name: '潮汐之上', value: '6,204' },
  { key: 3, name: '风起青萍', value: '5,118' }
]
const switchRowVal = ref(true)
const pwVal = ref('secret')
const pwVisible = ref(false)
const imgUrl = ref('')
const schedVal = ref('每天 04:00')
const cls = (id: number, pid: number, name: string, children?: FilmClass[]): FilmClass => ({
  id, pid, name, show: true, sidebarShow: true, filmVisible: true, ...(children ? { children } : {})
})
const cascaderNodes: FilmClass[] = [
  cls(1, 0, '电影片', [cls(6, 1, '动作片'), cls(7, 1, '喜剧片')]),
  cls(2, 0, '连续剧', [cls(8, 2, '国产剧')])
]
const cascaderSel = ref<Set<number>>(new Set([6]))
function toggleCascader(id: number): void {
  const next = new Set(cascaderSel.value)
  if (next.has(id)) next.delete(id)
  else next.add(id)
  cascaderSel.value = next
}
const lightboxSrc = ref('')
const dialogOpen = ref(false)
const sheetOpen = ref(false)

const STATUS_MAP: StatusMap = {
  on: { label: '启用', variant: 'success' },
  off: { label: '已停用', variant: 'default' },
  warn: { label: '待处理', variant: 'warning' },
  err: { label: '失败', variant: 'danger' }
}

interface DemoRow {
  id: number
  name: string
  status: string
  count: number
}
const cols: Column<DemoRow>[] = [
  { key: 'id', label: 'ID', width: '70px' },
  { key: 'name', label: '名称' },
  { key: 'status', label: '状态', width: '110px' },
  { key: 'count', label: '数量', width: '90px', align: 'right' }
]
const rows = reactive<DemoRow[]>([
  { id: 1, name: '深空回响', status: 'on', count: 12 },
  { id: 2, name: '潮汐之上', status: 'warn', count: 8 },
  { id: 3, name: '长夜将明', status: 'off', count: 0 }
])
</script>

<template>
  <div class="jc-gallery flex min-h-0 flex-col gap-[var(--jc-space-6)]">
    <ManagePageHeader>
      <template #sub>
        公共组件 + 设计令牌的唯一可视化验收页 · 当前仅暗色主题（亮色主题已禁用，调好后再启用）
      </template>
    </ManagePageHeader>

    <!-- 1. 色板 -->
    <section class="jc-gallery__panel">
      <h2 class="jc-gallery__title">语义令牌 · 表面</h2>
      <div class="jc-gallery__swatches">
        <div
          v-for="[token, label] in surfaceTokens"
          :key="token"
          class="jc-gallery__swatch"
        >
          <span
            class="jc-gallery__chip"
            :style="{ background: `var(${token})` }"
          />
          <span class="jc-gallery__sw-label">{{ label }}</span>
          <code class="jc-gallery__sw-token">{{ token }}</code>
        </div>
      </div>

      <h2 class="jc-gallery__title jc-gallery__title--gap">语义令牌 · 文字</h2>
      <div class="jc-gallery__texts">
        <span
          v-for="[token, label] in textTokens"
          :key="token"
          :style="{ color: `var(${token})` }"
        >{{ label }} <code>{{ token }}</code></span>
      </div>

      <h2 class="jc-gallery__title jc-gallery__title--gap">语义令牌 · 边框 / 状态 / 形状</h2>
      <div class="jc-gallery__swatches">
        <div v-for="[token, label] in lineTokens" :key="token" class="jc-gallery__swatch">
          <span class="jc-gallery__chip" :style="{ boxShadow: `inset 0 0 0 2px var(${token})` }" />
          <span class="jc-gallery__sw-label">{{ label }}</span>
          <code class="jc-gallery__sw-token">{{ token }}</code>
        </div>
        <div v-for="[token, label] in statusTokens" :key="token" class="jc-gallery__swatch">
          <span class="jc-gallery__chip" :style="{ background: `var(${token})` }" />
          <span class="jc-gallery__sw-label">{{ label }}</span>
          <code class="jc-gallery__sw-token">{{ token }}</code>
        </div>
        <div v-for="[token, label] in shapeTokens" :key="token" class="jc-gallery__swatch">
          <span
            class="jc-gallery__chip jc-gallery__chip--shape"
            :style="{
              borderRadius: token.includes('radius') ? `var(${token})` : 'var(--jc-radius-md)',
              boxShadow: token.includes('shadow') ? `var(${token})` : 'none'
            }"
          />
          <span class="jc-gallery__sw-label">{{ label }}</span>
          <code class="jc-gallery__sw-token">{{ token }}</code>
        </div>
      </div>
    </section>

    <!-- 2. 按钮 -->
    <section class="jc-gallery__panel">
      <h2 class="jc-gallery__title">按钮 · BaseButton（前台/通用）</h2>
      <div class="jc-gallery__row">
        <BaseButton variant="primary">主按钮</BaseButton>
        <BaseButton variant="gradient">渐变按钮</BaseButton>
        <BaseButton variant="ghost">幽灵按钮</BaseButton>
        <BaseButton variant="outline">描边按钮</BaseButton>
        <BaseButton variant="danger">危险按钮</BaseButton>
        <BaseButton variant="primary" :loading="true">加载中</BaseButton>
        <BaseButton variant="primary" :disabled="true">已禁用</BaseButton>
      </div>
      <div class="jc-gallery__row">
        <BaseButton size="sm">小号 sm</BaseButton>
        <BaseButton size="md">标准 md</BaseButton>
        <BaseButton size="lg">大号 lg</BaseButton>
        <BaseButton variant="ghost" size="sm">
          <template #icon><BaseIcon name="plus" size="14px" /></template>
          图标按钮
        </BaseButton>
      </div>

      <h2 class="jc-gallery__title jc-gallery__title--gap">按钮 · ManageButton（管理端 EP 风格）</h2>
      <div class="jc-gallery__row">
        <ManageButton>默认</ManageButton>
        <ManageButton type="primary">主要</ManageButton>
        <ManageButton type="success">成功</ManageButton>
        <ManageButton type="warning">警告</ManageButton>
        <ManageButton type="danger">危险</ManageButton>
        <ManageButton type="info">信息</ManageButton>
        <ManageButton type="primary" plain>朴素</ManageButton>
        <ManageButton text>文字按钮</ManageButton>
        <ManageButton link>链接按钮</ManageButton>
        <ManageButton type="primary" loading>加载中</ManageButton>
        <ManageButton disabled>已禁用</ManageButton>
      </div>
      <div class="jc-gallery__row">
        <ManageButton size="small" type="primary">小号</ManageButton>
        <ManageButton size="default" type="primary">标准</ManageButton>
        <ManageButton size="large" type="primary">大号</ManageButton>
        <ManageButton variant="gradient">渐变（旧 API）</ManageButton>
        <ManageIconButton icon="trash" label="删除" />
        <ManageIconButton icon="settings" label="设置" disabled />
      </div>
    </section>

    <!-- 3. 表单控件 -->
    <section class="jc-gallery__panel">
      <h2 class="jc-gallery__title">表单控件</h2>
      <div class="jc-gallery__grid2">
        <ManageFormField label="输入框" hint="这里是提示文案">
          <ManageInput v-model="inputVal" placeholder="请输入内容" />
        </ManageFormField>
        <ManageFormField label="下拉选择" required>
          <ManageSelect v-model="selectVal" :options="selectOpts" aria-label="下拉选择示例" />
        </ManageFormField>
        <ManageFormField label="下拉多选" hint="点整行即勾选/取消，选完不收起">
          <ManageSelect
            v-model="multiSelectVal"
            :options="selectOpts"
            multiple
            aria-label="下拉多选示例"
          />
        </ManageFormField>
        <ManageFormField label="错误态" :error="'名称不能为空'">
          <ManageInput v-model="inputVal" placeholder="校验失败示例" />
        </ManageFormField>
        <ManageFormField label="多行文本">
          <ManageTextarea v-model="textareaVal" :rows="3" placeholder="多行输入…" />
        </ManageFormField>
      </div>
      <div class="jc-gallery__row jc-gallery__row--gap">
        <div class="w-[220px]">
          <ManageInput v-model="inputVal" placeholder="搜索（prefix-icon）" prefix-icon="search" />
        </div>
        <ManageInput v-model="inputVal" size="sm" placeholder="小号输入框" />
        <ManageInput v-model="inputVal" size="default" placeholder="标准输入框" />
        <ManageInput v-model="inputVal" size="lg" placeholder="大号输入框" />
        <ManageInput :model-value="'禁用示例'" disabled />
      </div>
      <div class="jc-gallery__row jc-gallery__row--gap">
        <ManageCheckbox v-model="checkboxA" label="已选复选框" />
        <ManageCheckbox v-model="checkboxB" label="未选复选框" />
        <ManageCheckbox :model-value="false" indeterminate label="半选复选框" />
        <ManageCheckbox :model-value="false" disabled label="禁用复选框" />
      </div>
      <div class="jc-gallery__row jc-gallery__row--gap">
        <ManageSwitch v-model="manageSwitch" active-text="开" inactive-text="关" />
        <ManageSwitch :model-value="false" size="small" />
        <ManageSwitch :model-value="true" disabled />
        <ManageSwitch :model-value="true" loading />
        <span class="jc-gallery__inline-label">BaseSwitch</span>
        <BaseSwitch v-model="switchBase" />
        <span class="jc-gallery__inline-label">BaseSwitchRow</span>
      </div>
      <div class="jc-gallery__switchrow">
        <BaseSwitchRow v-model="switchRow" title="开关行标题" desc="开关行的说明文案，开关在行的最右侧。" />
      </div>
      <div class="jc-gallery__row jc-gallery__row--gap">
        <ManageFormActions
          confirm-text="保存"
          :sticky="false"
          :busy="btnLoading"
          @confirm="btnLoading = !btnLoading"
          @cancel="btnLoading = false"
        />
      </div>
    </section>

    <!-- 4. 标签 -->
    <section class="jc-gallery__panel">
      <h2 class="jc-gallery__title">标签 · BaseTag / StatusTag</h2>
      <div class="jc-gallery__row">
        <BaseTag variant="default">默认</BaseTag>
        <BaseTag variant="brand">品牌</BaseTag>
        <BaseTag variant="purple">紫</BaseTag>
        <BaseTag variant="success">成功</BaseTag>
        <BaseTag variant="warning">警告</BaseTag>
        <BaseTag variant="danger">危险</BaseTag>
        <BaseTag variant="info">信息</BaseTag>
        <BaseTag variant="purple" outlined>描边紫</BaseTag>
        <BaseTag variant="success" size="xs">xs</BaseTag>
        <BaseTag variant="success" size="md">md</BaseTag>
      </div>
      <div class="jc-gallery__row jc-gallery__row--gap">
        <StatusTag value="on" :map="STATUS_MAP" />
        <StatusTag value="off" :map="STATUS_MAP" />
        <StatusTag value="warn" :map="STATUS_MAP" />
        <StatusTag value="err" :map="STATUS_MAP" />
        <StatusTag value="unknown" :map="STATUS_MAP" />
      </div>
    </section>

    <!-- 4.5 页面骨架（2026-12-18 后台列表/表单页按设计稿统一） -->
    <section class="jc-gallery__panel">
      <h2 class="jc-gallery__title">页面骨架 · ManagePageHeader（副信息 + 操作行；页面标题在顶栏） / ManagePanel / ManageFormGrid</h2>
      <ManagePageHeader sub="副信息：共 12,486 条 · 最近同步 3 分钟前">
        <template #actions>
          <ManageButton variant="ghost">导出</ManageButton>
          <ManageButton variant="gradient">＋ 新增</ManageButton>
        </template>
      </ManagePageHeader>
      <ManagePanel
        title="分区卡示例"
        desc="后台设置/表单页唯一卡壳：卡片面 + 圆角 + 卡片阴影 + 标题行，标题不再手写 h2"
        class="mt-[var(--jc-space-4)]"
      >
        <template #actions>
          <ManageButton variant="ghost" size="sm">重新加载</ManageButton>
        </template>
        <ManageFormGrid>
          <ManageFormField label="字段 A" hint="≥768px 两列，窄屏自动一列">
            <ManageInput model-value="示例值" />
          </ManageFormField>
          <ManageFormField label="字段 B" required>
            <ManageInput model-value="" placeholder="必填项示例" />
          </ManageFormField>
        </ManageFormGrid>
      </ManagePanel>
    </section>

    <!-- 5. 数据展示 -->
    <section class="jc-gallery__panel">
      <h2 class="jc-gallery__title">统计卡 · ManageCard</h2>
      <div class="jc-gallery__cards">
        <ManageCard :value="1286" label="影片总数" icon="film" tone="purple" />
        <ManageCard :value="24" label="今日新增" icon="plus" tone="warning" />
        <ManageCard :value="9" label="启用采集源" icon="magic" tone="brand" />
        <ManageCard :value="3" label="今日失败" icon="refresh" tone="danger" danger />
        <ManageCard :value="4" label="在线任务" icon="clock" tone="success" />
        <ManageCard :value="99" label="中性色调" icon="chart" tone="neutral" />
        <ManageCard :value="1286" label="带趋势与涨跌 pill" icon="chart" tone="purple" :sparkline="[3, 5, 4, 6, 8, 7, 9]" delta="+8.2% 较昨日" delta-dir="up" />
        <ManageCard :value="37" label="失败采集（down pill）" icon="refresh" tone="danger" danger :sparkline="[9, 8, 6, 7, 4, 5, 2]" delta="-2 条 · 待处理" delta-dir="down" />
      </div>

      <h2 class="jc-gallery__title jc-gallery__title--gap">页签 · ManageTabs</h2>
      <div class="jc-gallery__row">
        <ManageTabs v-model="tabVal" variant="segment" :tabs="TABS" />
        <ManageTabs v-model="tabLine" variant="underline" :tabs="TABS_LINE" />
        <ManageTabs v-model="tabChip" variant="chip" :tabs="TABS_CHIP" />
      </div>

      <h2 class="jc-gallery__title jc-gallery__title--gap">表格 · ManageTable</h2>
      <ManageTable
        :columns="cols"
        :rows="rows"
        row-key="id"
        empty="暂无数据"
        :total="rows.length"
        :page-size="10"
        :current="1"
        :min-height="'auto'"
        selectable
        expandable
        v-model:selected-keys="tableSel"
        v-model:expanded-keys="tableExp"
      >
        <template #expand="{ row }">
          <p class="text-xs text-secondary">展开内容：{{ row.name }}（#{{ row.id }}）—— 详情/明细放这里</p>
        </template>
      </ManageTable>

      <h2 class="jc-gallery__title jc-gallery__title--gap">批量条 / 排行 / 名称单元 / 开关行 / 操作卡</h2>
      <div class="jc-gallery__row jc-gallery__row--gap">
        <ManageBatchBar :count="batchCount" @clear="batchCount = 0">
          <ManageButton size="sm" variant="outline">批量启用</ManageButton>
          <ManageButton size="sm" variant="outline">批量停用</ManageButton>
        </ManageBatchBar>
        <ManageButton size="sm" class="ml-auto" @click="batchCount = 3">重置批量条</ManageButton>
      </div>
      <div class="jc-gallery__grid2">
        <div class="jc-gallery__box">
          <ManageRankList :items="rankItems" />
        </div>
        <div class="jc-gallery__box flex flex-col gap-2">
          <ManageEntityCell title="深空回响" sub="ID 10482" :image="''" />
          <ManageEntityCell title="潮汐之上" sub="ID 10478" />
          <BaseSwitchRow v-model="switchRowVal" title="启用采集" desc="关闭后采集任务不再执行（开关行统一用 BaseSwitchRow：原 ManageSwitchRow 已删）" />
          <BaseSwitchRow :model-value="false" title="另一开关行" desc="开关行未选中态也要看得见轨道（--jc-toggle-off）" />
        </div>
      </div>
      <ManageFormActions
        bar
        note="底部操作卡（.sticky-actions）：左侧说明 + 右侧按钮"
        confirm-text="保存"
        cancel-text="重置"
      />

      <h2 class="jc-gallery__title jc-gallery__title--gap">其它控件 · 级联 / 图片上传 / 定时 / 密码 / 图片 / 灯箱</h2>
      <ManageFormGrid>
        <ManageFormField label="ManageCascader（分类树多选）">
          <ManageCascader :nodes="cascaderNodes" :selected="cascaderSel" @toggle="toggleCascader" />
        </ManageFormField>
        <ManageFormField label="ManageImageUpload（单图上传）">
          <ManageImageUpload v-model="imgUrl" ratio="16/9" />
        </ManageFormField>
        <ManageFormField label="SchedulePicker（定时表达式）">
          <SchedulePicker v-model="schedVal" />
        </ManageFormField>
        <ManageFormField label="BasePasswordField（密码 + 显隐）">
          <BasePasswordField v-model="pwVal" v-model:visible="pwVisible" />
        </ManageFormField>
        <ManageFormField label="BaseImage / BaseLightbox">
          <div class="flex items-center gap-3">
            <div class="w-[96px] rounded-[var(--jc-radius-md)] overflow-hidden cursor-pointer" @click="lightboxSrc = 'https://jerocine.art/filestore/backdrop/170474.webp'">
              <BaseImage src="https://jerocine.art/filestore/backdrop/170474.webp" alt="示例图" ratio="16/9" />
            </div>
            <span class="text-xs text-muted">点图打开 BaseLightbox</span>
          </div>
        </ManageFormField>
      </ManageFormGrid>
      <BaseLightbox v-model:src="lightboxSrc" alt="示例图" />

      <h2 class="jc-gallery__title jc-gallery__title--gap">状态占位 · BaseSkeleton / BaseEmpty / ManageErrorState</h2>
      <div class="jc-gallery__grid3">
        <div class="jc-gallery__box">
          <BaseSkeleton shape="rect" height="72px" />
          <BaseSkeleton shape="text" width="60%" />
          <BaseSkeleton shape="text" width="40%" />
        </div>
        <div class="jc-gallery__box">
          <BaseEmpty title="暂无内容" description="换个筛选条件试试" />
        </div>
        <div class="jc-gallery__box">
          <ManageErrorState
            title="加载失败"
            description="接口返回 500，请稍后重试"
            variant="card"
          />
        </div>
      </div>

      <h2 class="jc-gallery__title jc-gallery__title--gap">分页 · BasePagination（设计稿 .pager：左「共 N 条」+「N / 页」，右页码）</h2>
      <BasePagination
        v-model:current="page"
        :total="128"
        :page-size="pageSize"
        show-total
        unit="条"
        :page-sizes="[10, 20, 50, 100]"
        @update:page-size="pageSize = $event"
      />
    </section>

    <!-- 6. 弹层 -->
    <section class="jc-gallery__panel">
      <h2 class="jc-gallery__title">弹层 · BaseDialog / ManageSheet</h2>
      <div class="jc-gallery__row">
        <ManageButton type="primary" @click="dialogOpen = true">打开 BaseDialog</ManageButton>
        <ManageButton @click="sheetOpen = true">打开 ManageSheet</ManageButton>
      </div>
      <p class="jc-gallery__hint">
        桌面为居中弹窗；ManageSheet 在移动端（&lt;768）自动降级为底部抽屉。
      </p>

      <BaseDialog :visible="dialogOpen" title="对话框标题" @update:visible="dialogOpen = $event">
        <p class="text-secondary text-sm">
          对话框正文区域。确认/取消一律用 ManageButton，保持表单动作条一致。
        </p>
        <template #footer>
          <ManageButton @click="dialogOpen = false">取消</ManageButton>
          <ManageButton type="primary" @click="dialogOpen = false">确定</ManageButton>
        </template>
      </BaseDialog>

      <ManageSheet v-model="sheetOpen" title="抽屉/弹层标题">
        <p class="text-secondary text-sm">表单或详情内容放这里。</p>
        <template #footer>
          <ManageButton @click="sheetOpen = false">取消</ManageButton>
          <ManageButton type="primary" @click="sheetOpen = false">保存</ManageButton>
        </template>
      </ManageSheet>
    </section>
  </div>
</template>

<style scoped>
.jc-gallery__panel {
  background: var(--jc-bg-surface);
  border-radius: var(--jc-radius-lg);
  box-shadow: var(--jc-shadow-card);
  padding: var(--jc-space-5);
  display: flex;
  flex-direction: column;
  gap: var(--jc-space-3);
}
.jc-gallery__title {
  font-size: var(--jc-fs-md);
  font-weight: var(--jc-fw-bold);
  color: var(--jc-text-primary);
}
.jc-gallery__title--gap {
  margin-top: var(--jc-space-4);
}
.jc-gallery__row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--jc-space-3);
}
.jc-gallery__row--gap {
  margin-top: var(--jc-space-2);
}
.jc-gallery__grid2 {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(240px, 1fr));
  gap: var(--jc-space-4);
}
.jc-gallery__grid3 {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
  gap: var(--jc-space-4);
}
.jc-gallery__cards {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(200px, 1fr));
  gap: var(--jc-space-3);
}
.jc-gallery__box {
  background: var(--jc-bg-inset);
  border-radius: var(--jc-radius-md);
  padding: var(--jc-space-4);
  display: flex;
  flex-direction: column;
  gap: var(--jc-space-3);
  min-height: 140px;
}
.jc-gallery__swatches {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(150px, 1fr));
  gap: var(--jc-space-3);
}
.jc-gallery__swatch {
  display: flex;
  flex-direction: column;
  gap: var(--jc-space-1);
  min-width: 0;
}
.jc-gallery__chip {
  height: 34px;
  border-radius: var(--jc-radius-sm);
  box-shadow: inset 0 0 0 1px var(--jc-border-subtle);
  display: block;
}
.jc-gallery__chip--shape {
  background: var(--jc-bg-elevated);
}
.jc-gallery__sw-label {
  font-size: var(--jc-fs-sm);
  color: var(--jc-text-secondary);
}
.jc-gallery__sw-token {
  font-size: var(--jc-fs-xs);
  color: var(--jc-text-muted);
  font-family: ui-monospace, SFMono-Regular, Consolas, monospace;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.jc-gallery__texts {
  display: flex;
  flex-wrap: wrap;
  gap: var(--jc-space-4);
  align-items: baseline;
  font-size: var(--jc-fs-md);
  font-weight: var(--jc-fw-semibold);
}
.jc-gallery__texts code {
  font-size: var(--jc-fs-xs);
  color: var(--jc-text-muted);
  font-weight: var(--jc-fw-regular);
}
.jc-gallery__inline-label {
  font-size: var(--jc-fs-sm);
  color: var(--jc-text-muted);
}
.jc-gallery__switchrow {
  max-width: 480px;
}
.jc-gallery__hint {
  font-size: var(--jc-fs-xs);
  color: var(--jc-text-muted);
}
</style>