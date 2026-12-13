<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { fetchWorkOrders } from '../api/workOrders'
import type { WorkOrderStatus, WorkOrderSummary } from '../api/types'
import { useDemoClockStore } from '../stores/demoClock'
import { formatTime } from '../utils/format'
import { WORK_ORDER_STATUS_COLOR, WORK_ORDER_STATUS_LABEL, severityText, slaText } from '../utils/labels'

/** 工单列表（FR-W05，规划 §7.3 /work-orders）。超时的排前面；处置单位账号只看到本单位的。 */
const STATUSES: (WorkOrderStatus | '')[] = ['', 'TO_DISPATCH', 'DISPATCHED', 'ACCEPTED', 'PROCESSING', 'TO_VERIFY', 'CLOSED', 'CANCELLED']

const route = useRoute()
const router = useRouter()
// 剩余时限按服务端时刻算（演示时钟加速时同步变快）；页头已经启动了这个时钟的轮询
const demo = useDemoClockStore()
const status = ref<WorkOrderStatus | ''>('')
// 从看板的“超时未办”点进来时带 ?overdue=1，直接只看超时的
const overdueOnly = ref(route.query.overdue === '1')
const rows = ref<WorkOrderSummary[]>([])
const total = ref(0)
const loading = ref(false)
const errorText = ref('')

async function load(): Promise<void> {
  loading.value = true
  try {
    const page = await fetchWorkOrders({ status: status.value || undefined, overdue: overdueOnly.value || undefined })
    rows.value = page.records
    total.value = page.total
    errorText.value = ''
  } catch (e) {
    errorText.value = e instanceof Error ? e.message : String(e)
  } finally {
    loading.value = false
  }
}

function open(row: WorkOrderSummary): void {
  void router.push({ name: 'work-order-detail', params: { id: row.id } })
}

function ended(row: WorkOrderSummary): boolean {
  return row.status === 'CLOSED' || row.status === 'CANCELLED'
}

watch([status, overdueOnly], () => void load())
onMounted(() => void load())
</script>

<template>
  <section class="orders">
    <div class="toolbar">
      <el-radio-group v-model="status" size="small" aria-label="按状态筛选">
        <el-radio-button v-for="s in STATUSES" :key="s || 'all'" :value="s">
          {{ s ? WORK_ORDER_STATUS_LABEL[s] : '全部' }}
        </el-radio-button>
      </el-radio-group>
      <el-switch v-model="overdueOnly" active-text="只看超时" />
      <el-button size="small" :loading="loading" @click="load">刷新</el-button>
      <span class="muted">共 {{ total }} 张</span>
    </div>
    <el-alert v-if="errorText" :title="errorText" type="error" show-icon :closable="false" />
    <div class="table-card">
      <el-table :data="rows" row-key="id" empty-text="没有工单" @row-click="open">
        <el-table-column label="工单" width="90">
          <template #default="{ row }">
            <router-link :to="{ name: 'work-order-detail', params: { id: row.id } }" @click.stop>#{{ row.id }}</router-link>
          </template>
        </el-table-column>
        <el-table-column label="障碍" min-width="200">
          <template #default="{ row }">
            {{ row.typeCode }} {{ row.typeName }}
            <span v-if="row.recurrenceCount >= 2" class="iw-chip" style="--chip-color: #d03b3b">反复点位</span>
          </template>
        </el-table-column>
        <el-table-column label="严重度" width="100">
          <template #default="{ row }">{{ severityText(row.severity) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <span class="iw-chip" :style="{ '--chip-color': WORK_ORDER_STATUS_COLOR[row.status] }">
              {{ WORK_ORDER_STATUS_LABEL[row.status] ?? row.status }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="处置单位" min-width="150">
          <template #default="{ row }">{{ row.orgName ?? '—（待派单）' }}</template>
        </el-table-column>
        <el-table-column label="时限" width="150">
          <template #default="{ row }">
            <span v-if="ended(row)" class="muted">{{ formatTime(row.closedAt) }} 结束</span>
            <span v-else :class="{ overdue: row.overdue }">
              <template v-if="row.overdue">⚠ </template>{{ slaText(Date.parse(row.slaDeadline), demo.now) }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="建单时间" width="120">
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
      </el-table>
    </div>
  </section>
</template>

<style scoped>
.orders {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
}

.table-card {
  padding: 4px 12px;
  background: #fff;
  border: 1px solid var(--iw-border);
  border-radius: 6px;
}

.overdue {
  color: #b42318;
  font-weight: 600;
}

.muted {
  color: var(--iw-muted);
}

.table-card :deep(.el-table__row) {
  cursor: pointer;
}
</style>
