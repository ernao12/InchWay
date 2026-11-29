import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { fetchDemoClock, updateDemoClock } from '../api/demoClock'
import type { DemoClockRequest, DemoClockView } from '../api/types'

/**
 * 演示时钟（FR-W11）。页头角标每秒按倍速在本地推算演示时间，每 30 秒和服务端对一次；
 * 加速时地图、事件详情改为几秒刷新一次，让衰减过程看得见。
 */
export const useDemoClockStore = defineStore('demoClock', () => {
  const enabled = ref(false)
  const speed = ref(1)
  const serverNow = ref(0)
  const fetchedAt = ref(0)
  const tick = ref(0)
  let ticker: number | undefined
  let poller: number | undefined

  /** 当前演示时间（毫秒时间戳）。 */
  const now = computed(() => serverNow.value + (tick.value - fetchedAt.value) * speed.value)
  const accelerated = computed(() => enabled.value && speed.value > 1)

  function apply(v: DemoClockView): void {
    enabled.value = v.enabled
    speed.value = v.speed
    serverNow.value = Date.parse(v.now)
    fetchedAt.value = Date.now()
    tick.value = fetchedAt.value
  }

  async function load(): Promise<void> {
    apply(await fetchDemoClock())
  }

  async function update(body: DemoClockRequest): Promise<void> {
    apply(await updateDemoClock(body))
  }

  function start(): void {
    if (ticker !== undefined) return
    void load().catch(() => undefined)
    ticker = window.setInterval(() => {
      tick.value = Date.now()
    }, 1000)
    poller = window.setInterval(() => void load().catch(() => undefined), 30_000)
  }

  function stop(): void {
    window.clearInterval(ticker)
    window.clearInterval(poller)
    ticker = undefined
    poller = undefined
  }

  return { enabled, speed, now, accelerated, load, update, start, stop }
})
