import { request } from './http'
import type { Crs, NetworkData } from './types'

/** 试点路网（片区、边、地铁出入口和站厅）；zone 不传时返回全部片区。 */
export function fetchNetwork(crs: Crs, zone?: string): Promise<NetworkData> {
  return request<NetworkData>({ url: '/admin/network', params: { crs, zone } })
}
