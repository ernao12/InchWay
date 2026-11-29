<script setup lang="ts">
import { computed } from 'vue'
import type { TypeCount } from '../api/types'
import { CATEGORY_LABEL } from '../utils/labels'

/*
 * 障碍类型分布（规划 §7.3）：降序水平条形图，单一颜色（分类色第 1 位 #2a78d6），不用饼图。
 * 用 HTML 表格画：条形宽度按数量，数值标在条形末端，本身就是“表格视图”；悬停整行高亮并提示占比。
 * 条形最粗 14px、末端 4px 圆角、起点方角，从同一条基线长出来。
 */
const props = defineProps<{ rows: TypeCount[] }>()

const total = computed(() => props.rows.reduce((s, r) => s + r.count, 0))
const max = computed(() => props.rows.reduce((m, r) => Math.max(m, r.count), 0))

function width(count: number): string {
  return max.value === 0 ? '0%' : `${(count / max.value) * 100}%`
}

function share(count: number): string {
  return total.value === 0 ? '0%' : `${Math.round((count / total.value) * 100)}%`
}
</script>

<template>
  <p v-if="rows.length === 0" class="muted">这段时间没有新发现的障碍。</p>
  <table v-else class="bars">
    <caption class="sr-only">障碍类型分布，按事件数降序</caption>
    <thead class="sr-only">
      <tr>
        <th scope="col">类型</th>
        <th scope="col">事件数</th>
      </tr>
    </thead>
    <tbody>
      <tr v-for="r in rows" :key="r.typeCode" :title="`${r.typeCode} ${r.typeName}：${r.count} 起，占 ${share(r.count)}`">
        <th scope="row" class="name">
          <span class="code">{{ r.typeCode }}</span> {{ r.typeName }}
          <span class="sr-only">（{{ CATEGORY_LABEL[r.category] ?? r.category }}）</span>
        </th>
        <td class="bar-cell">
          <span class="bar-track">
            <span class="bar" :style="{ width: width(r.count) }" />
            <span class="value">{{ r.count }}</span>
          </span>
        </td>
      </tr>
    </tbody>
  </table>
</template>

<style scoped>
.bars {
  width: 100%;
  border-collapse: collapse;
  font-size: 13px;
}

.bars tr:hover {
  background: #f4f4f1;
}

.name {
  width: 40%;
  padding: 5px 10px 5px 0;
  font-weight: normal;
  text-align: left;
  color: #0b0b0b;
}

.code {
  color: #52514e;
  font-variant-numeric: tabular-nums;
}

.bar-cell {
  padding: 5px 0;
  border-left: 1px solid #c3c2b7;
}

/* 条形区比单元格窄 48px：最长的条形占满条形区，末端的数值落在留出的空白里，不会被挤压或裁掉 */
.bar-track {
  display: flex;
  align-items: center;
  gap: 6px;
  width: calc(100% - 48px);
}

.bar {
  display: block;
  flex: none;
  height: 14px;
  min-width: 2px;
  background: #2a78d6;
  border-radius: 0 4px 4px 0;
}

.value {
  flex-shrink: 0;
  color: #0b0b0b;
  font-variant-numeric: tabular-nums;
}

.muted {
  color: var(--iw-muted);
}
</style>
