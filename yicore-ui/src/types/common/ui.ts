/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import type { VNode } from 'vue'

export type SearchModel = Record<string, unknown>

export type SearchControlType =
  | 'input'
  | 'select'
  | 'datetime'
  | 'date'
  | 'datetimerange'
  | 'daterange'

export interface SearchOption {
  label: string
  value: string | number | boolean | object
}

export interface SearchControlProps {
  placeholder?: string
  clearable?: boolean
  valueFormat?: string
  options?: SearchOption[]
}

export interface SearchFormItem {
  key: string
  label?: string | (() => string | VNode)
  type?: SearchControlType
  hidden?: boolean
  props?: SearchControlProps
}

export type TableColumnMobileRole =
  | 'title'
  | 'badge'
  | 'summary'
  | 'detail'
  | 'operation'

export type TableColumnFormatter = {
  bivarianceHack(
    row: object,
    column: TableColumn,
    cellValue: unknown,
    index: number
  ): string | VNode
}['bivarianceHack']

export interface TableColumn {
  prop?: string
  label?: string
  type?: string
  width?: string | number
  minWidth?: string | number
  align?: string
  headerAlign?: string
  showOverflowTooltip?: boolean
  fixed?: boolean | string
  useSlot?: boolean
  slotName?: string
  useHeaderSlot?: boolean
  headerSlotName?: string
  visible?: boolean
  mobileRole?: TableColumnMobileRole
  formatter?: TableColumnFormatter
}
