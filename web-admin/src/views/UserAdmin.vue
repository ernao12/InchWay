<script setup lang="ts">
import { ElMessage, ElMessageBox } from 'element-plus'
import { computed, onMounted, ref, watch } from 'vue'
import { ApiError } from '../api/http'
import { changeRole, disableUser, enableUser, fetchUsers } from '../api/system'
import { fetchOrgs } from '../api/workOrders'
import type { AdminUserView, OrgView, UserRole } from '../api/types'
import { useAuthStore } from '../stores/auth'
import { formatTime } from '../utils/format'
import { ROLE_LABEL } from '../utils/labels'

/*
 * 用户与角色（规划 §7.3 /system/users，P0 简版）：运营和超级管理员能看，只有超级管理员能改角色、停用和启用。
 * 不能改自己；处置单位要选组织；正在服务的志愿者不能停用或改走角色（后端把关）。都记审计日志。
 */
const ROLES: UserRole[] = ['SUPER_ADMIN', 'OPERATOR', 'REVIEWER', 'ORG_HANDLER', 'VOLUNTEER', 'PUBLIC', 'ASSISTED']

const auth = useAuthStore()
const canEdit = computed(() => auth.hasAnyRole(['SUPER_ADMIN']))
const role = ref<UserRole | ''>('')
const keyword = ref('')
const rows = ref<AdminUserView[]>([])
const total = ref(0)
const loading = ref(false)
const errorText = ref('')

const dialogOpen = ref(false)
const editing = ref<AdminUserView | null>(null)
const newRole = ref<UserRole>('PUBLIC')
const newOrg = ref<number | null>(null)
const orgs = ref<OrgView[]>([])
const saving = ref(false)

async function load(): Promise<void> {
  loading.value = true
  try {
    const page = await fetchUsers({ role: role.value || undefined, keyword: keyword.value.trim() || undefined })
    rows.value = page.records
    total.value = page.total
    errorText.value = ''
  } catch (e) {
    errorText.value = e instanceof Error ? e.message : String(e)
  } finally {
    loading.value = false
  }
}

async function openRole(u: AdminUserView): Promise<void> {
  editing.value = u
  newRole.value = u.role as UserRole
  newOrg.value = u.orgId
  if (orgs.value.length === 0) {
    try {
      orgs.value = await fetchOrgs()
    } catch {
      // 组织列表拿不到时，处置单位选项会提示
    }
  }
  dialogOpen.value = true
}

async function saveRole(): Promise<void> {
  const u = editing.value
  if (!u) return
  if (newRole.value === 'ORG_HANDLER' && newOrg.value === null) {
    ElMessage.warning('处置单位账号要选所属组织')
    return
  }
  saving.value = true
  try {
    await changeRole(u.id, { role: newRole.value, orgId: newRole.value === 'ORG_HANDLER' ? newOrg.value : null })
    ElMessage.success(`已把 ${u.displayName} 改为${ROLE_LABEL[newRole.value]}`)
    dialogOpen.value = false
    await load()
  } catch (e) {
    ElMessage.error(e instanceof ApiError ? e.message : String(e))
  } finally {
    saving.value = false
  }
}

async function toggleStatus(u: AdminUserView): Promise<void> {
  const disabling = u.status === 'ACTIVE'
  try {
    if (disabling) {
      await ElMessageBox.confirm(`停用后 ${u.displayName} 不能登录，已登录的会话会被踢下线。`, '停用账号', {
        confirmButtonText: '停用',
        cancelButtonText: '取消',
        confirmButtonClass: 'el-button--danger',
        type: 'warning',
      })
      await disableUser(u.id)
    } else {
      await enableUser(u.id)
    }
    ElMessage.success(disabling ? '已停用' : '已启用')
    await load()
  } catch (e) {
    if (e === 'cancel' || e === 'close') return
    ElMessage.error(e instanceof ApiError ? e.message : String(e))
  }
}

function isSelf(u: AdminUserView): boolean {
  return auth.user?.id === u.id
}

watch(role, () => void load())
onMounted(() => void load())
</script>

<template>
  <section class="users">
    <div class="toolbar">
      <el-select v-model="role" placeholder="全部角色" clearable aria-label="按角色筛选" class="role-select">
        <el-option label="全部角色" value="" />
        <el-option v-for="r in ROLES" :key="r" :label="ROLE_LABEL[r]" :value="r" />
      </el-select>
      <el-input v-model="keyword" placeholder="用户名或显示名" clearable aria-label="搜索用户" class="search"
                @keyup.enter="load" @clear="load" />
      <el-button size="default" :loading="loading" @click="load">搜索</el-button>
      <span class="muted">共 {{ total }} 个账号</span>
      <span v-if="!canEdit" class="muted">只有超级管理员能修改</span>
    </div>
    <el-alert v-if="errorText" :title="errorText" type="error" show-icon :closable="false" />
    <div class="table-card">
      <el-table :data="rows" row-key="id" empty-text="没有账号">
        <el-table-column label="账号" min-width="170">
          <template #default="{ row }">
            <strong>{{ row.displayName }}</strong>
            <span class="muted">（{{ row.username }}）</span>
          </template>
        </el-table-column>
        <el-table-column label="角色" width="110">
          <template #default="{ row }">{{ ROLE_LABEL[row.role] ?? row.role }}</template>
        </el-table-column>
        <el-table-column label="所属组织" min-width="140">
          <template #default="{ row }">{{ row.orgName ?? '—' }}</template>
        </el-table-column>
        <el-table-column label="状态" width="90">
          <template #default="{ row }">
            <span class="iw-chip" :style="{ '--chip-color': row.status === 'ACTIVE' ? '#1baf7a' : '#d03b3b' }">
              {{ row.status === 'ACTIVE' ? '正常' : '已停用' }}
            </span>
          </template>
        </el-table-column>
        <el-table-column label="最近登录" width="120">
          <template #default="{ row }">{{ formatTime(row.lastLoginAt) }}</template>
        </el-table-column>
        <el-table-column v-if="canEdit" label="操作" width="150" fixed="right">
          <template #default="{ row }">
            <template v-if="!isSelf(row)">
              <el-button link type="primary" @click="openRole(row)">改角色</el-button>
              <el-button link :type="row.status === 'ACTIVE' ? 'danger' : 'primary'" @click="toggleStatus(row)">
                {{ row.status === 'ACTIVE' ? '停用' : '启用' }}
              </el-button>
            </template>
            <span v-else class="muted">当前账号</span>
          </template>
        </el-table-column>
      </el-table>
    </div>

    <el-dialog v-model="dialogOpen" :title="`改角色：${editing?.displayName ?? ''}`" width="420px">
      <el-form label-width="80px">
        <el-form-item label="新角色">
          <el-select v-model="newRole" aria-label="新角色" class="full">
            <el-option v-for="r in ROLES" :key="r" :label="ROLE_LABEL[r]" :value="r" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="newRole === 'ORG_HANDLER'" label="所属组织">
          <el-select v-model="newOrg" placeholder="选择处置单位" aria-label="所属组织" class="full">
            <el-option v-for="o in orgs" :key="o.id" :label="o.name" :value="o.id" />
          </el-select>
        </el-form-item>
        <p class="muted small">改为志愿者时资格记为已通过；从志愿者改走时资格停用并强制下线。</p>
      </el-form>
      <template #footer>
        <el-button @click="dialogOpen = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="saveRole">保存</el-button>
      </template>
    </el-dialog>
  </section>
</template>

<style scoped>
.users {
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

.role-select {
  width: 160px;
}

.search {
  width: 220px;
}

.full {
  width: 100%;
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

.small {
  font-size: 12px;
  margin: 0;
}
</style>
