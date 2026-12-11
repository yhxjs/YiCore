/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
export function downloadBlob(blob: Blob, filename: string, mimeType?: string): void {
  const downloadBlobData = mimeType ? new Blob([blob], { type: mimeType }) : blob
  const url = window.URL.createObjectURL(downloadBlobData)
  const link = document.createElement('a')
  link.href = url
  link.download = filename
  link.style.display = 'none'
  document.body.appendChild(link)
  link.click()
  setTimeout(() => {
    document.body.removeChild(link)
    window.URL.revokeObjectURL(url)
  }, 100)
}
