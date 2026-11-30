<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import HexMap from '../components/HexMap.vue'
import TrendLine, { type TrendPoint } from '../components/TrendLine.vue'
import TypeBars from '../components/TypeBars.vue'
import { fetchCompliance, fetchKpi, fetchRecurrent, fetchTrend, fetchTypeCounts } from '../api/stats'
import type { ComplianceRow, KpiView, RecurrentPoint, TrendDay, TypeCount } from '../api/types'
import { MAP_CRS } from '../map/basemap'
import { useAuthStore } from '../stores/auth'
import { useDemoClockStore } from '../stores/demoClock'
import { formatClock, formatHours, formatPercent, formatTime } from '../utils/format'
import { STATUS_LABEL } from '../utils/labels'

/*
 * 统计看板（FR-W06，规划 §7.3 /dashboard）。筛选只有一行、放在最上面：统计窗口作用于 KPI 里的比例和时长、
 * 每日明细、类型分布和合规统计；蜂窝图和反复点位榜看的是“现在”，标题里写明了。
 * KPI 行是数字卡片，不画成图表；活跃障碍数是唯一的主数字。
 * 上报量和整改及时率是两张独立的折线图（量纲不同，不用双 Y 轴）；按天明细表是它们的表格视图。
 * 每天办结的工单很少，单日及时率大多没有值，所以及时率画 7 天滚动值。
 */
const WINDOWS = [7, 30, 90] as const
const REFRESH_MS = 60_000
/** 演示时钟加速时 5 秒刷新一次，数字的变化看得见（FR-W11）。 */
const FAST_REFRESH_MS = 5_000
const RECURRENT_LIMIT = 10

const auth = useAuthStore()
const demo = useDemoClockStore()
const days = ref<(typeof WINDOWS)[number]>(30)
const kpi = ref<KpiView | null>(null)
const trend = ref<TrendDay[]>([])
const types = ref<TypeCount[]>([])
const compliance = ref<ComplianceRow[]>([])
const recurrent = ref<RecurrentPoint[]>([])
const loading = ref(false)
const errorText = ref('')
const updatedAt = ref<Date | null>(null)
const hexMap = ref<InstanceType<typeof HexMap> | null>(null)

const handlerScoped = computed(() => auth.hasAnyRole(['ORG_HANDLER']))

const trendTotals = computed(() => {
  const reports = trend.value.reduce((s, d) => s + d.reports, 0)
  const closed = trend.value.reduce((s, d) => s + d.ordersClosed, 0)
  const onTime = trend.value.reduce((s, d) => s + d.ordersOnTime, 0)
  return { reports, closed, onTime, perDay: trend.value.length ? reports / trend.value.length : 0 }
})

const ROLLING_DAYS = 7

const reportPoints = computed<TrendPoint[]>(() =>
  trend.value.map((d) => ({ label: shortDay(d.day), value: d.reports })),
)

/** 每天往前 7 天（含当天）办结工单里按时的比例；这 7 天没有办结的为空（折线断开）。 */
const ratePoints = computed<TrendPoint[]>(() =>
  trend.value.map((d, i) => {
    const window = trend.value.slice(Math.max(0, i - ROLLING_DAYS + 1), i + 1)
    const closed = window.reduce((s, x) => s + x.ordersClosed, 0)
    const onTime = window.reduce((s, x) => s + x.ordersOnTime, 0)
    return { label: shortDay(d.day), value: closed ? onTime / closed : null }
  }),
)

const reportSummary = computed(() => {
  if (trend.value.length === 0) return '每天上报量折线图：暂无数据'
  const peak = trend.value.reduce((m, d) => (d.reports > m.reports ? d : m), trend.value[0])
  return `每天上报量折线图：近 ${trend.value.length} 天共 ${trendTotals.value.reports} 条，`
    + `最多一天 ${peak.reports} 条（${dayText(peak.day)}）。各天数值见按天明细表`
})

const rateSummary = computed(() => {
  const last = [...ratePoints.value].reverse().find((p) => p.value !== null)
  if (!last || last.value === null) return '整改及时率折线图：这段时间没有办结的工单'
  return `整改及时率（7 天滚动）折线图：截至 ${last.label} 为 ${formatPercent(last.value)}；`
    + `近 ${trend.value.length} 天办结 ${trendTotals.value.closed} 张，按时 ${trendTotals.value.onTime} 张`
})

/** 明细表新的日期在上面。 */
const trendRows = computed(() => [...trend.value].reverse())

function rate(p: number | null | undefined): string {
  return p === null || p === undefined ? '—' : formatPercent(p)
}

/** “10.3 小时”拆成数值和单位，单位用小一号的字。 */
function hoursParts(h: number): [string, string] {
  const [num, unit] = formatHours(h).split(' ')
  return [num, unit ?? '']
}

function dayRate(d: TrendDay): string {
  return d.ordersClosed === 0 ? '—' : formatPercent(d.ordersOnTime / d.ordersClosed)
}

/** 横轴用的短日期，如 11/28。 */
function shortDay(iso: string): string {
  const [, m, d] = iso.split('-')
  return `${Number(m)}/${Number(d)}`
}

function dayText(iso: string): string {
  const [, m, d] = iso.split('-')
  return `${Number(m)} 月 ${Number(d)} 日`
}

let seq = 0

async function load(): Promise<void> {
  const my = ++seq
  loading.value = true
  try {
    const d = days.value
    const [k, t, ty, c, r] = await Promise.all([
      fetchKpi(d),
      fetchTrend(d),
      fetchTypeCounts(d),
      fetchCompliance(d),
      fetchRecurrent(RECURRENT_LIMIT, MAP_CRS),
    ])
    // 等待期间又发起了新的请求（切换了窗口或刷新）：丢掉这次的旧结果
    if (my !== seq) {
      return
    }
    kpi.value = k
    trend.value = t
    types.value = ty
    compliance.value = c
    recurrent.value = r
    errorText.value = ''
    updatedAt.value = new Date()
  } catch (e) {
    if (my === seq) {
      errorText.value = e instanceof Error ? e.message : String(e)
    }
  } finally {
    if (my === seq) {
      loading.value = false
    }
  }
}

function refreshAll(): void {
  void load()
  hexMap.value?.refresh()
}

let timer: number | undefined
function restartTimer(): void {
  window.clearInterval(timer)
  timer = window.setInterval(refreshAll, demo.accelerated ? FAST_REFRESH_MS : REFRESH_MS)
}

watch(days, () => void load())
watch(() => demo.accelerated, restartTimer)
onMounted(() => {
  void load()
  restartTimer()
})
onBeforeUnmount(() => window.clearInterval(timer))
</script>

<template>
  <section class="dashboard">
    <div class="filters">
      <span id="window-label" class="filter-label">统计窗口</span>
      <el-radio-group v-model="days" size="small" aria-labelledby="window-label">
        <el-radio-button v-for="w in WINDOWS" :key="w" :value="w">近 {{ w }} 天</el-radio-button>
      </el-radio-group>
      <el-button size="small" :loading="loading" @click="refreshAll">刷新</el-button>
      <span v-if="updatedAt" class="muted">更新于 {{ formatClock(updatedAt) }}</span>
      <span v-if="handlerScoped" class="muted">工单类指标只统计本单位</span>
    </div>
    <el-alert v-if="errorText" :title="errorText" type="error" show-icon :closable="false" />

    <div v-if="kpi" class="kpis" :class="{ stale: loading }" aria-label="关键指标">
      <div class="tile hero">
        <span class="label">生效中的障碍</span>
        <span class="value hero-value">{{ kpi.activeEvents }}</span>
        <span class="sub">另有疑似 {{ kpi.pendingEvents }} 个待确认</span>
      </div>
      <div class="tile">
        <span class="label">今日上报</span>
        <span class="value">{{ kpi.reportsToday }}</span>
        <span class="sub">北京时间今天提交的</span>
      </div>
      <div class="tile">
        <span class="label">AI 初筛通过率</span>
        <span class="value">{{ rate(kpi.aiPassRate) }}</span>
        <span class="sub">
          <template v-if="kpi.aiScreened">{{ kpi.aiPassed }} / {{ kpi.aiScreened }} 条判断有障碍</template>
          <template v-else>近 {{ kpi.days }} 天没有 AI 结论</template>
        </span>
      </div>
      <div class="tile">
        <span class="label">平均处置时长</span>
        <span class="value">
          <template v-if="kpi.avgHandlingHours === null">—</template>
          <template v-else>{{ hoursParts(kpi.avgHandlingHours)[0] }}<span class="unit">{{ hoursParts(kpi.avgHandlingHours)[1] }}</span></template>
        </span>
        <span class="sub">
          <template v-if="kpi.ordersClosed">近 {{ kpi.days }} 天办结 {{ kpi.ordersClosed }} 张，建单到办结</template>
          <template v-else>近 {{ kpi.days }} 天没有办结的工单</template>
        </span>
      </div>
      <div class="tile">
        <span class="label">整改及时率</span>
        <span class="value">{{ rate(kpi.onTimeRate) }}</span>
        <span class="sub">
          <template v-if="kpi.ordersClosed">{{ kpi.ordersOnTime }} / {{ kpi.ordersClosed }} 张在时限内办结</template>
          <template v-else>近 {{ kpi.days }} 天没有办结的工单</template>
        </span>
      </div>
      <router-link class="tile tile-link" :to="{ name: 'work-orders', query: { overdue: '1' } }">
        <span class="label">超时未办</span>
        <span class="value">
          <span v-if="kpi.ordersOverdue > 0" class="alert-icon" aria-hidden="true">⚠</span>{{ kpi.ordersOverdue }}
        </span>
        <span class="sub">未办结共 {{ kpi.ordersOpen }} 张 · 去督办 →</span>
      </router-link>
    </div>

    <div class="grid">
      <section class="card wide" aria-labelledby="trend-title">
        <h2 id="trend-title">上报与整改（近 {{ days }} 天）</h2>
        <div :class="{ stale: loading }">
          <div class="charts">
            <figure class="chart">
              <figcaption>每天上报量</figcaption>
              <TrendLine :points="reportPoints" kind="count" series-name="上报量" :summary="reportSummary" />
            </figure>
            <figure class="chart">
              <figcaption>整改及时率（7 天滚动）</figcaption>
              <TrendLine :points="ratePoints" kind="percent" series-name="整改及时率" :summary="rateSummary" />
            </figure>
          </div>
          <p class="summary">
            共 <strong>{{ trendTotals.reports }}</strong> 条上报，日均 {{ trendTotals.perDay.toFixed(1) }} 条；
            办结工单 <strong>{{ trendTotals.closed }}</strong> 张，其中按时
            {{ trendTotals.onTime }} 张（整改及时率
            {{ trendTotals.closed ? formatPercent(trendTotals.onTime / trendTotals.closed) : '—' }}）。
          </p>
          <details>
            <summary>按天明细（表格视图）</summary>
            <table class="data">
              <thead>
                <tr>
                  <th scope="col">日期</th>
                  <th scope="col" class="num">上报</th>
                  <th scope="col" class="num">办结</th>
                  <th scope="col" class="num">按时</th>
                  <th scope="col" class="num">及时率</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="d in trendRows" :key="d.day">
                  <th scope="row">{{ dayText(d.day) }}</th>
                  <td class="num">{{ d.reports }}</td>
                  <td class="num">{{ d.ordersClosed }}</td>
                  <td class="num">{{ d.ordersOnTime }}</td>
                  <td class="num">{{ dayRate(d) }}</td>
                </tr>
              </tbody>
            </table>
          </details>
        </div>
      </section>

      <section class="card" aria-labelledby="types-title">
        <h2 id="types-title">障碍类型分布（近 {{ days }} 天新发现）</h2>
        <div :class="{ stale: loading }">
          <TypeBars :rows="types" />
        </div>
      </section>

      <section class="card" aria-labelledby="recurrent-title">
        <h2 id="recurrent-title">反复点位榜（同一位置出现 3 次及以上）</h2>
        <p v-if="recurrent.length === 0" class="muted">还没有反复点位。</p>
        <div v-else :class="{ stale: loading }" class="table-scroll">
          <table class="data recurrent">
            <thead>
              <tr>
                <th scope="col" class="num">排名</th>
                <th scope="col">类型</th>
                <th scope="col" class="num">复发次数</th>
                <th scope="col">最新状态</th>
                <th scope="col">最近发现</th>
                <th scope="col"><span class="sr-only">操作</span></th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="(p, i) in recurrent" :key="p.eventId">
                <td class="num">{{ i + 1 }}</td>
                <th scope="row">{{ p.typeCode }} {{ p.typeName }}</th>
                <td class="num">{{ p.recurrenceCount }}</td>
                <td>{{ STATUS_LABEL[p.status] ?? p.status }}</td>
                <td>{{ formatTime(p.firstSeenAt) }}</td>
                <td class="actions">
                  <router-link :to="{ name: 'event-detail', params: { id: p.eventId } }">可信度时间线</router-link>
                  <router-link :to="{ name: 'map', query: { lat: p.lat, lng: p.lng, event: p.eventId } }">
                    在地图上查看
                  </router-link>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>

      <section class="card wide" aria-labelledby="hex-title">
        <h2 id="hex-title">当前活事件分布</h2>
        <HexMap ref="hexMap" />
      </section>

      <section class="card wide" aria-labelledby="compliance-title">
        <h2 id="compliance-title">合规统计（近 {{ days }} 天新发现）</h2>
        <div :class="{ stale: loading }" class="table-scroll">
          <table class="data">
            <thead>
              <tr>
                <th scope="col">类别</th>
                <th scope="col" class="num">问题数</th>
                <th scope="col" class="num">未处置</th>
                <th scope="col" class="num">已整改</th>
                <th scope="col" class="num">整改率</th>
                <th scope="col" class="num">整改满 30 天</th>
                <th scope="col" class="num">30 天内复发</th>
                <th scope="col" class="num">复发率</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="c in compliance" :key="c.group">
                <th scope="row">{{ c.label }} <span class="muted">{{ c.typeCodes.join('、') }}</span></th>
                <td class="num">{{ c.problems }}</td>
                <td class="num">{{ c.open }}</td>
                <td class="num">{{ c.rectified }}</td>
                <td class="num">{{ rate(c.rectificationRate) }}</td>
                <td class="num">{{ c.observed }}</td>
                <td class="num">{{ c.recurred }}</td>
                <td class="num">{{ rate(c.recurrenceRate) }}</td>
              </tr>
            </tbody>
          </table>
        </div>
        <p class="note">
          统计对象是窗口内首次发现的事件（不含被驳回的）；“已整改”指经工单验收。复发率只算整改已满 30 天的事件，
          30 天内同一位置再出现同类问题算复发。
        </p>
      </section>

    </div>
  </section>
</template>

<style scoped>
.dashboard {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.filters {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 12px;
}

.filter-label {
  font-size: 14px;
}

.stale {
  opacity: 0.6;
  transition: opacity 0.15s;
}

.kpis {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
  gap: 12px;
}

.tile {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 12px 16px;
  background: #fff;
  border: 1px solid var(--iw-border);
  border-radius: 6px;
  color: #0b0b0b;
  text-decoration: none;
}

.tile-link:hover,
.tile-link:focus-visible {
  border-color: #2a78d6;
}

.label {
  font-size: 13px;
  color: #52514e;
}

.value {
  font-size: 28px;
  font-weight: 600;
  line-height: 1.25;
}

.unit {
  margin-left: 4px;
  font-size: 15px;
  font-weight: normal;
  color: #52514e;
}

.hero-value {
  font-size: 48px;
  line-height: 1.1;
}

.alert-icon {
  margin-right: 4px;
  font-size: 22px;
  color: #d03b3b;
  vertical-align: 3px;
}

.sub {
  font-size: 12px;
  color: var(--iw-muted);
}

.grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.card {
  min-width: 0;
  padding: 14px 18px;
  background: #fff;
  border: 1px solid var(--iw-border);
  border-radius: 6px;
}

.card.wide {
  grid-column: 1 / -1;
}

.card h2 {
  margin: 0 0 10px;
  font-size: 16px;
}

.charts {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
  margin-bottom: 8px;
}

.chart {
  margin: 0;
  min-width: 0;
}

.chart figcaption {
  font-size: 13px;
  color: #52514e;
}

.summary {
  margin: 0 0 8px;
  font-size: 14px;
  line-height: 1.8;
}

details summary {
  cursor: pointer;
  font-size: 13px;
}

.table-scroll {
  overflow-x: auto;
}

.data {
  width: 100%;
  margin-top: 6px;
  border-collapse: collapse;
  font-size: 13px;
}

.data th,
.data td {
  padding: 6px 10px;
  border-bottom: 1px solid #e1e0d9;
  text-align: left;
  white-space: nowrap;
}

.data thead th {
  color: #52514e;
  font-weight: 600;
}

.data tbody th {
  font-weight: normal;
}

.data .num {
  text-align: right;
  font-variant-numeric: tabular-nums;
}

.recurrent th,
.recurrent td {
  padding: 6px;
}

.recurrent tbody th {
  white-space: normal;
}

/* 半行宽的反复点位榜里，两个链接上下排，表格不出横向滚动条 */
.actions {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.note {
  margin: 8px 0 0;
  font-size: 12px;
  color: var(--iw-muted);
  line-height: 1.7;
}

.muted {
  color: var(--iw-muted);
}

@media (max-width: 900px) {
  .grid,
  .charts {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
