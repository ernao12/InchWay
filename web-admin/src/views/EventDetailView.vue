<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useDemoClockStore } from '../stores/demoClock'
import { fetchEventTimeline } from '../api/admin'
import type { EventTimeline } from '../api/types'
import CredibilityTimeline from '../components/CredibilityTimeline.vue'
import { AMAP_CRS } from '../map/amap'
import { formatDateTime, formatPercent, formatTime } from '../utils/format'
import { CATEGORY_LABEL, EVIDENCE_LABEL, STATUS_COLOR, STATUS_LABEL, severityText } from '../utils/labels'

/**
 * 事件详情 + 可信度时间线（规划 §7.3 页面清单 /events/:id ★）。活事件每 15 秒刷新一次，曲线随时间向右延伸；
 * 演示时钟加速时改为 2 秒一次（规划 §7.3：演示时钟加速时，曲线实时向右延伸）。
 */
const REFRESH_MS = 15_000
const FAST_REFRESH_MS = 2_000

const route = useRoute()
const router = useRouter()
const demo = useDemoClockStore()
const refreshMs = computed(() => (demo.accelerated ? FAST_REFRESH_MS : REFRESH_MS))
const id = computed(() => Number(route.params.id))
const timeline = ref<EventTimeline | null>(null)
const loading = ref(false)
const errorText = ref('')
const autoRefresh = ref(true)
let timer: number | undefined

const event = computed(() => timeline.value?.event ?? null)
const live = computed(() => !!event.value && ['PENDING', 'ACTIVE'].includes(event.value.status))
const halfLifeText = computed(() => {
  const h = event.value?.halfLifeHours
  if (h == null) return '永久（不随时间衰减）'
  return h >= 24 ? `${(h / 24).toFixed(h % 24 === 0 ? 0 : 1)} 天` : `${h} 小时`
})

async function load(): Promise<void> {
  if (!Number.isFinite(id.value)) {
    errorText.value = '事件编号不对'
    return
  }
  loading.value = true
  try {
    timeline.value = await fetchEventTimeline(id.value, AMAP_CRS)
    errorText.value = ''
  } catch (e) {
    errorText.value = e instanceof Error ? e.message : String(e)
  } finally {
    loading.value = false
  }
}

function restartTimer(): void {
  window.clearInterval(timer)
  timer = window.setInterval(() => {
    if (autoRefresh.value && live.value && !document.hidden) void load()
  }, refreshMs.value)
}

watch(refreshMs, restartTimer)

function showOnMap(): void {
  const e = event.value
  if (!e) return
  void router.push({ name: 'map', query: { lat: e.lat.toFixed(6), lng: e.lng.toFixed(6), event: String(e.id) } })
}

function signed(v: number): string {
  return `${v >= 0 ? '+' : '−'}${Math.abs(v).toFixed(2)}`
}

watch(id, () => void load())

onMounted(() => {
  void load()
  restartTimer()
})

onBeforeUnmount(() => window.clearInterval(timer))
</script>

<template>
  <section class="detail">
    <div class="topbar">
      <el-button text @click="router.back()">← 返回</el-button>
      <el-switch v-model="autoRefresh" :active-text="`活事件每 ${refreshMs / 1000} 秒刷新`" />
      <el-button :loading="loading" @click="load">刷新</el-button>
    </div>

    <el-alert v-if="errorText" :title="errorText" type="error" show-icon :closable="false" />

    <template v-if="event && timeline">
      <section class="card head" aria-labelledby="event-title">
        <h2 id="event-title">事件 #{{ event.id }} · {{ event.typeCode }} {{ event.typeName }}</h2>
        <p class="tags">
          <span class="iw-chip" :style="{ '--chip-color': STATUS_COLOR[event.status] }">
            {{ STATUS_LABEL[event.status] ?? event.status }}
          </span>
          <span>当前可信度 <strong>{{ formatPercent(event.credibility) }}</strong></span>
          <span>{{ severityText(event.severity) }}</span>
          <span>{{ event.category }} {{ CATEGORY_LABEL[event.category] ?? '' }}</span>
        </p>
        <dl class="facts">
          <div><dt>证据</dt><dd>{{ event.evidenceCount }} 条，独立上报 {{ event.reporterCount }} 人</dd></div>
          <div><dt>复发</dt><dd>{{ event.recurrenceCount >= 2 ? `反复点位，已复发 ${event.recurrenceCount} 次` : `${event.recurrenceCount} 次` }}</dd></div>
          <div><dt>首次发现</dt><dd>{{ formatTime(event.firstSeenAt) }}</dd></div>
          <div><dt>最近证据</dt><dd>{{ formatTime(event.lastEvidenceAt) }}</dd></div>
          <div><dt>半衰期</dt><dd>{{ halfLifeText }}；先验 π = {{ event.prior }}</dd></div>
          <div v-if="event.expectedEndAt"><dt>预计结束</dt><dd>{{ formatTime(event.expectedEndAt) }}（到期前不衰减）</dd></div>
          <div><dt>位置</dt><dd>{{ event.lng.toFixed(6) }}, {{ event.lat.toFixed(6) }}（GCJ-02，与地图一致）</dd></div>
        </dl>
        <p class="muted small">时间均为北京时间。</p>
        <el-button size="small" @click="showOnMap">在地图上查看</el-button>
      </section>

      <section class="card" aria-labelledby="timeline-title">
        <h2 id="timeline-title">可信度时间线</h2>
        <p class="muted small">曲线由服务端按融合引擎的衰减公式计算；证据处的竖直跳变是这条证据带来的变化。</p>
        <CredibilityTimeline :timeline="timeline" />
        <p v-if="live && event.nextTransitionAt" class="muted small">
          没有新证据的话，下一次状态检查在 {{ formatTime(event.nextTransitionAt) }}（解析求出的阈值穿越时刻）。
        </p>
      </section>

      <section class="card" aria-labelledby="evidence-title">
        <h2 id="evidence-title">证据表</h2>
        <el-table :data="timeline.evidence" row-key="id" empty-text="没有证据">
          <el-table-column label="时间" width="150">
            <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
          </el-table-column>
          <el-table-column label="证据" width="120">
            <template #default="{ row }">{{ EVIDENCE_LABEL[row.kind] ?? row.kind }}</template>
          </el-table-column>
          <el-table-column label="Δℓ" width="80" align="right">
            <template #default="{ row }">{{ signed(row.deltaLogOdds) }}</template>
          </el-table-column>
          <el-table-column label="可信度（前 → 后）" width="150">
            <template #default="{ row }">
              {{ formatPercent(row.credibilityBefore) }} → {{ formatPercent(row.credibilityAfter) }}
            </template>
          </el-table-column>
          <el-table-column label="之后状态" width="90">
            <template #default="{ row }">{{ STATUS_LABEL[row.statusAfter] ?? row.statusAfter }}</template>
          </el-table-column>
          <el-table-column label="用户（信誉）" min-width="130">
            <template #default="{ row }">
              {{ row.userName ? `${row.userName}（${row.reliability?.toFixed(2) ?? '—'}）` : '—' }}
            </template>
          </el-table-column>
          <el-table-column label="AI 概率" width="90" align="right">
            <template #default="{ row }">{{ row.aiProb == null ? '—' : formatPercent(row.aiProb) }}</template>
          </el-table-column>
          <el-table-column label="权重" width="70" align="right">
            <template #default="{ row }">{{ row.weight.toFixed(2) }}</template>
          </el-table-column>
          <el-table-column label="上报" width="80">
            <template #default="{ row }">{{ row.reportId == null ? '—' : `#${row.reportId}` }}</template>
          </el-table-column>
        </el-table>
      </section>
    </template>
    <p v-else-if="loading" class="muted">加载中……</p>
  </section>
</template>

<style scoped>
.detail {
  display: flex;
  flex-direction: column;
  gap: 12px;
  max-width: 1200px;
}

.topbar {
  display: flex;
  align-items: center;
  gap: 12px;
}

.card {
  padding: 14px 18px;
  background: #fff;
  border: 1px solid var(--iw-border);
  border-radius: 6px;
}

.card h2 {
  margin: 0 0 8px;
  font-size: 16px;
}

.tags {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 16px;
  margin: 0 0 8px;
  font-size: 14px;
}

.facts {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(260px, 1fr));
  gap: 4px 24px;
  margin: 0 0 8px;
  font-size: 14px;
}

.facts div {
  display: flex;
  gap: 8px;
}

.facts dt {
  flex-shrink: 0;
  width: 64px;
  color: var(--iw-muted);
}

.facts dd {
  margin: 0;
}

.muted {
  color: var(--iw-muted);
}

.small {
  font-size: 12px;
}
</style>
