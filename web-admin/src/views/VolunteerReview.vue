<script setup lang="ts">
import { ElMessage, ElMessageBox } from 'element-plus'
import { onMounted, ref, watch } from 'vue'
import { ApiError } from '../api/http'
import { approveVolunteer, fetchVolunteers, rejectVolunteer, suspendVolunteer } from '../api/system'
import type { VolunteerStatus, VolunteerView } from '../api/types'
import { formatTime } from '../utils/format'
import { ROLE_LABEL, VOLUNTEER_STATUS_COLOR, VOLUNTEER_STATUS_LABEL } from '../utils/labels'

/*
 * 志愿者审核（FR-W10，规划 §7.3 /volunteers，P0 简版）：公众在小程序里申请，这里通过、驳回或停用。
 * 通过后账号角色改为志愿者，马上能用志愿者模式；驳回要写原因（申请人能看到）；停用时角色改回公众并强制下线。
 */
const TABS: (VolunteerStatus | '')[] = ['PENDING', 'APPROVED', 'REJECTED', 'SUSPENDED', '']

const status = ref<VolunteerStatus | ''>('PENDING')
const rows = ref<VolunteerView[]>([])
const total = ref(0)
const loading = ref(false)
const errorText = ref('')

async function load(): Promise<void> {
  loading.value = true
  try {
    const page = await fetchVolunteers({ status: status.value || undefined })
    rows.value = page.records
    total.value = page.total
    errorText.value = ''
  } catch (e) {
    errorText.value = e instanceof Error ? e.message : String(e)
  } finally {
    loading.value = false
  }
}

async function act(task: () => Promise<unknown>, done: string): Promise<void> {
  try {
    await task()
    ElMessage.success(done)
    await load()
  } catch (e) {
    if (e === 'cancel' || e === 'close') return
    ElMessage.error(e instanceof ApiError ? e.message : String(e))
  }
}

function approve(v: VolunteerView): void {
  void act(() => approveVolunteer(v.userId), `已通过：${v.displayName} 现在是志愿者`)
}

function reject(v: VolunteerView): void {
  void act(async () => {
    const { value } = await ElMessageBox.prompt('写明驳回原因，申请人会看到（如“请补充可服务的时间段”）', `驳回 ${v.displayName}`, {
      confirmButtonText: '驳回',
      cancelButtonText: '取消',
      confirmButtonClass: 'el-button--danger',
      inputValidator: (s: string) => (s.trim().length > 0 ? true : '请填写原因'),
    })
    await rejectVolunteer(v.userId, value.trim())
  }, '已驳回')
}

function suspend(v: VolunteerView): void {
  void act(async () => {
    const { value } = await ElMessageBox.prompt('停用后角色改回公众并强制下线，可以写一句原因（可选）', `停用 ${v.displayName}`, {
      confirmButtonText: '停用',
      cancelButtonText: '取消',
      confirmButtonClass: 'el-button--danger',
      inputValue: '',
    })
    await suspendVolunteer(v.userId, value.trim() || undefined)
  }, '已停用')
}

watch(status, () => void load())
onMounted(() => void load())
</script>

<template>
  <section class="volunteers">
    <div class="toolbar">
      <el-radio-group v-model="status" size="small" aria-label="按状态筛选">
        <el-radio-button v-for="s in TABS" :key="s || 'all'" :value="s">
          {{ s ? VOLUNTEER_STATUS_LABEL[s] : '全部' }}
        </el-radio-button>
      </el-radio-group>
      <el-button size="small" :loading="loading" @click="load">刷新</el-button>
      <span class="muted">共 {{ total }} 条</span>
    </div>
    <el-alert v-if="errorText" :title="errorText" type="error" show-icon :closable="false" />
    <div class="table-card">
      <el-table :data="rows" row-key="userId" empty-text="没有申请">
        <el-table-column label="申请人" min-width="150">
          <template #default="{ row }">
            <strong>{{ row.displayName }}</strong>
            <span class="muted">（{{ row.username }}）</span>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <span class="iw-chip" :style="{ '--chip-color': VOLUNTEER_STATUS_COLOR[row.status] }">
              {{ VOLUNTEER_STATUS_LABEL[row.status] }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="擅长" min-width="160">
          <template #default="{ row }">{{ row.skillLabels.join('、') }}</template>
        </el-table-column>
        <el-table-column label="自我介绍" min-width="200">
          <template #default="{ row }">{{ row.intro ?? '—' }}</template>
        </el-table-column>
        <el-table-column label="申请时间" width="120">
          <template #default="{ row }">{{ formatTime(row.appliedAt) }}</template>
        </el-table-column>
        <el-table-column label="审核" min-width="170">
          <template #default="{ row }">
            <template v-if="row.reviewedAt">
              {{ row.reviewerName ?? '系统' }} · {{ formatTime(row.reviewedAt) }}
              <div v-if="row.reviewComment" class="muted">原因：{{ row.reviewComment }}</div>
            </template>
            <span v-else class="muted">—</span>
          </template>
        </el-table-column>
        <el-table-column label="当前角色" width="100">
          <template #default="{ row }">{{ ROLE_LABEL[row.role] ?? row.role }}</template>
        </el-table-column>
        <el-table-column label="操作" width="170" fixed="right">
          <template #default="{ row }">
            <el-button v-if="row.status === 'PENDING'" link type="primary" @click="approve(row)">通过</el-button>
            <el-button v-if="row.status === 'PENDING'" link type="danger" @click="reject(row)">驳回</el-button>
            <el-button v-if="row.status === 'APPROVED'" link type="danger" @click="suspend(row)">停用</el-button>
            <el-button v-if="row.status === 'SUSPENDED'" link type="primary" @click="approve(row)">恢复</el-button>
          </template>
        </el-table-column>
      </el-table>
    </div>
    <p class="note">
      申请只收擅长的求助类型和一句自我介绍，不收身份证号、手机号。通过、驳回、停用都记审计日志。
    </p>
  </section>
</template>

<style scoped>
.volunteers {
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

.muted {
  color: var(--iw-muted);
}

.note {
  margin: 0;
  font-size: 12px;
  color: var(--iw-muted);
}
</style>
