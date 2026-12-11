/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import { ref, reactive, onMounted, onUnmounted } from 'vue'
import type { PageResult } from '@/types/common/response'
import type { TableColumn } from '@/types/common/ui'
import {
  beginRequest,
  cancelRequest,
  createRequestOwner,
  ownsRequest,
  settleRequest
} from '@/utils/request-owner'

interface PaginatedQuery {
  current?: number
  size?: number
}

export interface UseTableConfig<T = unknown, P extends PaginatedQuery = PaginatedQuery> {
  core: {
    apiFn: (params: P, signal: AbortSignal) => Promise<PageResult<T>>
    apiParams?: Partial<P>
    columnsFactory: () => TableColumn[]
  }
  hooks?: {
    onSuccess?: (data: T[], response: PageResult<T>) => void
  }
}

export function useTable<T, P extends PaginatedQuery = PaginatedQuery>(config: UseTableConfig<T, P>) {
  const {
    core: { apiFn, apiParams = {}, columnsFactory },
    hooks: { onSuccess } = {}
  } = config

  const loading = ref(false)
  const data = ref<T[]>([])
  const error = ref<string | null>(null)

  const initialSearchParams = {
    current: 1,
    size: 10,
    ...apiParams
  } as P & Required<PaginatedQuery>
  const searchParams = reactive(initialSearchParams)

  const pagination = reactive({
    current: (searchParams.current as number) || 1,
    size: (searchParams.size as number) || 10,
    total: 0
  })

  const columns = columnsFactory()

  const listOwner = createRequestOwner()

  const fetchData = async (params?: Partial<P>) => {
    const { sequence, controller } = beginRequest(listOwner)

    loading.value = true
    error.value = null
    try {
      const requestParams = {
        ...searchParams,
        current: pagination.current,
        size: pagination.size,
        ...(params || {})
      } as P
      const response = await apiFn(requestParams, controller.signal)
      if (!ownsRequest(listOwner, sequence, controller)) return

      const list = response.list
      data.value = list as typeof data.value
      pagination.total = response.total
      pagination.current = response.current
      pagination.size = response.size

      searchParams.current = pagination.current
      searchParams.size = pagination.size

      onSuccess?.(list, response)
      return response
    } catch (requestError: unknown) {
      if ((requestError instanceof Error && requestError.message === '请求已取消')
          || !ownsRequest(listOwner, sequence, controller)) return
      error.value = '请求失败，请稍后重试'
    } finally {
      if (settleRequest(listOwner, sequence, controller)) {
        loading.value = false
      }
    }
  }

  const getData = async (params?: Partial<P>) => {
    pagination.current = 1
    searchParams.current = 1
    return fetchData(params)
  }

  const refreshData = async () => fetchData()
  const retry = async () => fetchData()

  const resetSearchParams = () => {
    Object.keys(searchParams).forEach((key) => Reflect.deleteProperty(searchParams, key))
    Object.assign(searchParams, {
      ...apiParams,
      current: 1,
      size: pagination.size || 10
    })
    pagination.current = 1
    pagination.size = (searchParams.size as number) || 10
  }

  const handleSizeChange = async (newSize: number) => {
    if (newSize <= 0) return
    pagination.size = newSize
    pagination.current = 1
    searchParams.size = newSize
    searchParams.current = 1
    await fetchData()
  }

  const handleCurrentChange = async (newCurrent: number) => {
    if (newCurrent <= 0 || pagination.current === newCurrent) return
    pagination.current = newCurrent
    searchParams.current = newCurrent
    await fetchData()
  }

  onMounted(() => {
    fetchData()
  })

  onUnmounted(() => {
    cancelRequest(listOwner)
  })

  return {
    data,
    loading,
    error,
    pagination,
    handleSizeChange,
    handleCurrentChange,
    searchParams,
    resetSearchParams,
    getData,
    refreshData,
    retry,
    columns
  }
}
