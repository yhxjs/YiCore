/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import request from '@/utils/http'
import type { PageResult } from '@/types/common/response'
import type { YcActionMethodVO } from './action'
export interface GatewayInstance { instanceId: string; endpoint: string; ip: string; registeredAt: string; heartbeatAt: string; online: boolean }
export interface GatewayForm { code: string; name: string; description: string; enabled: boolean }
export interface GatewayProvider extends GatewayForm { id: number; revision: number; accessKey: string; actions: YcActionMethodVO[]; instances: GatewayInstance[]; instancesTruncated: boolean }
export interface GatewayCredential { id: number; accessKey: string; secret: string }
const url = '/api/engine/gateway/providers'
export const fetchGatewayProviders = (params: { current: number; size: number }, signal?: AbortSignal) => request.get<PageResult<GatewayProvider>>({ url, params, signal })
export const createGatewayProvider = (data: GatewayForm) => request.post<GatewayCredential>({ url, data })
export const updateGatewayProvider = (id: number, data: GatewayForm & { revision: number }) => request.put<void>({ url: `${url}/${id}`, data })
export const rotateGatewayCredential = (id: number) => request.post<GatewayCredential>({ url: `${url}/${id}/rotate` })
