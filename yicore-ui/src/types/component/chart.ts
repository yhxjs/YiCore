/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
export interface LineDataItem {
  name: string
  data: (number | null)[]
  showAreaColor?: boolean
  areaStyle?: {
    startOpacity?: number
  }
}
