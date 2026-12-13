<script setup lang="ts">
import { ElMessage } from 'element-plus'
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ApiError } from '../api/http'
import {
  acceptWorkOrder,
  dispatchWorkOrder,
  fetchOrgs,
  fetchWorkOrder,
  rectifyWorkOrder,
  returnWorkOrder,
  startWorkOrder,
  verifyWorkOrder,
} from '../api/workOrders'
import type { OrgView, WorkOrderAction, WorkOrderDetail } from '../api/types'
import { useDemoClockStore } from '../stores/demoClock'
import { formatDateTime, formatTime } from '../utils/format'
import {
  STATUS_LABEL,
  WORK_ORDER_ACTION_LABEL,
  WORK_ORDER_STATUS_COLOR,
  WORK_ORDER_STATUS_LABEL,
  severityText,
  slaText,
} from '../utils/labels'

/** 工单详情（FR-W05，规划 §7.3 /work-orders/:id）：按后端给的“当前用户能做的操作”显示按钮，状态机由后端把关。 */
const route = useRoute()
const router = useRouter()
const demo = useDemoClockStore()
const id = computed(() => Number(route.params.id))
const detail = ref<WorkOrderDetail | null>(null)
const orgs = ref<OrgView[]>([])
const dispatchOrg = ref<number | null>(null)
const comment = ref('')
const photo = ref<File | null>(null)
const photoInput = ref<HTMLInputElement | null>(null)
const busy = ref(false)
const errorText = ref('')

const order = computed(() => detail.value?.order ?? null)
const ended = computed(() => order.value?.status === 'CLOSED' || order.value?.status === 'CANCELLED')

function can(action: WorkOrderAction): boolean {
  return detail.value?.allowedActions.includes(action) ?? false
}

async function load(): Promise<void> {
  try {
    detail.value = await fetchWorkOrder(id.value, 'GCJ02')
    errorText.value = ''
    if (can('DISPATCH') && orgs.value.length === 0) {
      orgs.value = await fetchOrgs()
    }
  } catch (e) {
    errorText.value = e instanceof Error ? e.message : String(e)
  }
}

async function run(task: () => Promise<unknown>, done: string, leaveAfter = false): Promise<void> {
  busy.value = true
  try {
    await task()
    ElMessage.success(done)
    comment.value = ''
    photo.value = null
    if (photoInput.value) photoInput.value.value = ''
    if (leaveAfter) {
      await router.push({ name: 'work-orders' })
    } else {
      await load()
    }
  } catch (e) {
    ElMessage.error(e instanceof ApiError ? e.message : String(e))
  } finally {
    busy.value = false
  }
}

function onDispatch(): void {
  if (dispatchOrg.value === null) {
    ElMessage.warning('请选择处置单位')
    return
  }
  const org = dispatchOrg.value
  void run(() => dispatchWorkOrder(id.value, org, comment.value || undefined), '已派单')
}

function onReturn(): void {
  if (!comment.value.trim()) {
    ElMessage.warning('请填写退回原因')
    return
  }
  // 退回后工单不再属于本单位，处置单位账号看不到它了，回到列表
  void run(() => returnWorkOrder(id.value, comment.value.trim()), '已退回', true)
}

function onPhoto(e: Event): void {
  photo.value = (e.target as HTMLInputElement).files?.[0] ?? null
}

function onRectify(): void {
  if (!photo.value) {
    ElMessage.warning('请先选择整改后的照片')
    return
  }
  const file = photo.value
  void run(() => rectifyWorkOrder(id.value, file, comment.value || undefined), '已上传整改照片，等待验收')
}

watch(id, () => void load())
onMounted(() => void load())
</script>

<template>
  <section class="detail">
    <div class="topbar">
      <el-button text @click="router.push({ name: 'work-orders' })">← 工单列表</el-button>
      <el-button :disabled="busy" @click="load">刷新</el-button>
    </div>
    <el-alert v-if="errorText" :title="errorText" type="error" show-icon :closable="false" />

    <template v-if="detail && order">
      <section class="card" aria-labelledby="order-title">
        <h2 id="order-title">工单 #{{ order.id }} · {{ order.typeCode }} {{ order.typeName }}</h2>
        <p class="tags">
          <span class="iw-chip" :style="{ '--chip-color': WORK_ORDER_STATUS_COLOR[order.status] }">
            {{ WORK_ORDER_STATUS_LABEL[order.status] ?? order.status }}
          </span>
          <span v-if="order.overdue" class="overdue">⚠ 已超时</span>
          <span v-if="order.recurrenceCount >= 2" class="iw-chip" style="--chip-color: #d03b3b">
            反复点位（已复发 {{ order.recurrenceCount }} 次）
          </span>
        </p>
        <dl class="facts">
          <div>
            <dt>事件</dt>
            <dd>
              <router-link :to="{ name: 'event-detail', params: { id: order.eventId } }">#{{ order.eventId }}</router-link>
              · {{ STATUS_LABEL[order.eventStatus] ?? order.eventStatus }}
            </dd>
          </div>
          <div><dt>严重度</dt><dd>{{ severityText(order.severity) }}</dd></div>
          <div><dt>处置单位</dt><dd>{{ order.orgName ?? '—（待派单）' }}</dd></div>
          <div>
            <dt>时限</dt>
            <dd>
              {{ formatTime(order.slaDeadline) }}
              <template v-if="!ended">（{{ slaText(Date.parse(order.slaDeadline), demo.now) }}）</template>
            </dd>
          </div>
          <div><dt>建单</dt><dd>{{ formatTime(order.createdAt) }}</dd></div>
          <div v-if="order.closedAt"><dt>结束</dt><dd>{{ formatTime(order.closedAt) }}</dd></div>
          <div><dt>位置</dt><dd>{{ detail.lng.toFixed(6) }}, {{ detail.lat.toFixed(6) }}（GCJ-02，与地图一致）</dd></div>
        </dl>
        <p class="muted small">时间均为北京时间。</p>
      </section>

      <section v-if="detail.allowedActions.length" class="card actions" aria-labelledby="actions-title">
        <h2 id="actions-title">处理</h2>
        <div v-if="can('DISPATCH')" class="row">
          <el-select v-model="dispatchOrg" placeholder="选择处置单位" aria-label="处置单位" class="org-select">
            <el-option v-for="o in orgs" :key="o.id" :value="o.id" :label="o.name" />
          </el-select>
        </div>
        <div v-if="can('RECTIFY')" class="row">
          <label class="file-label">
            整改后的照片
            <input ref="photoInput" type="file" accept="image/jpeg,image/png" @change="onPhoto" />
          </label>
        </div>
        <el-input
          v-model="comment"
          type="textarea"
          :rows="2"
          maxlength="200"
          show-word-limit
          :placeholder="can('RETURN') ? '说明（退回时必填，写明原因）' : '说明（可选）'"
          aria-label="说明"
        />
        <div class="buttons">
          <el-button v-if="can('DISPATCH')" type="primary" :loading="busy" @click="onDispatch">派单</el-button>
          <el-button v-if="can('ACCEPT')" type="primary" :loading="busy" @click="run(() => acceptWorkOrder(id), '已接单')">
            接单
          </el-button>
          <el-button v-if="can('RETURN')" :loading="busy" @click="onReturn">退回（不是本单位职责）</el-button>
          <el-button v-if="can('START')" type="primary" :loading="busy" @click="run(() => startWorkOrder(id), '已开始处置')">
            开始处置
          </el-button>
          <el-button v-if="can('RECTIFY')" type="primary" :loading="busy" @click="onRectify">上传整改照片</el-button>
          <el-button
            v-if="can('VERIFY_PASS')"
            type="success"
            :loading="busy"
            @click="run(() => verifyWorkOrder(id, true, comment || undefined), '验收通过，工单已办结')"
          >
            验收通过
          </el-button>
          <el-button
            v-if="can('VERIFY_FAIL')"
            type="danger"
            plain
            :loading="busy"
            @click="run(() => verifyWorkOrder(id, false, comment || undefined), '验收不通过，已退回处置')"
          >
            验收不通过
          </el-button>
        </div>
      </section>

      <section class="card" aria-labelledby="logs-title">
        <h2 id="logs-title">流转记录</h2>
        <el-timeline>
          <el-timeline-item v-for="log in detail.logs" :key="log.id" :timestamp="formatDateTime(log.createdAt)" placement="top">
            <p class="log-title">
              {{ WORK_ORDER_ACTION_LABEL[log.action] ?? log.action }}
              <span class="muted">
                {{ log.fromStatus ? `${WORK_ORDER_STATUS_LABEL[log.fromStatus]} → ` : '' }}{{ WORK_ORDER_STATUS_LABEL[log.toStatus] }}
              </span>
            </p>
            <p class="muted small">
              {{ log.operatorName ?? '系统自动' }}<template v-if="log.orgName"> · 派给 {{ log.orgName }}</template>
            </p>
            <p v-if="log.comment">{{ log.comment }}</p>
            <a v-if="log.photoUrl" :href="log.photoUrl" target="_blank" rel="noopener" class="photo-link">
              <img :src="log.photoUrl" alt="整改照片" class="photo" />
            </a>
          </el-timeline-item>
        </el-timeline>
      </section>

      <section class="card" aria-labelledby="history-title">
        <h2 id="history-title">这个位置的历史（30 米内、近 180 天）</h2>
        <p v-if="detail.history.length === 0" class="muted">没有其他事件。</p>
        <ul v-else class="history">
          <li v-for="h in detail.history" :key="h.eventId">
            <router-link :to="{ name: 'event-detail', params: { id: h.eventId } }">#{{ h.eventId }}</router-link>
            {{ h.typeCode }} {{ h.typeName }} · {{ STATUS_LABEL[h.status] ?? h.status }} · {{ formatTime(h.firstSeenAt) }}
            · {{ Math.round(h.distanceM) }} 米
            <span v-if="h.recurrenceCount >= 2" class="iw-chip" style="--chip-color: #d03b3b">反复点位</span>
          </li>
        </ul>
      </section>
    </template>
  </section>
</template>

<style scoped>
.detail {
  display: flex;
  flex-direction: column;
  gap: 12px;
  max-width: 1000px;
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
  gap: 8px 12px;
  margin: 0 0 8px;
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

.actions {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.org-select {
  width: 280px;
}

.file-label {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 14px;
}

.buttons {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.log-title {
  margin: 0;
  font-weight: 600;
}

.card p {
  margin: 2px 0;
}

.photo {
  max-width: 200px;
  max-height: 150px;
  margin-top: 4px;
  border-radius: 4px;
  border: 1px solid var(--iw-border);
}

.history {
  margin: 0;
  padding-left: 18px;
  font-size: 14px;
  line-height: 1.9;
}

.overdue {
  color: #b42318;
  font-weight: 600;
}

.muted {
  color: var(--iw-muted);
}

.small {
  font-size: 12px;
}
</style>
