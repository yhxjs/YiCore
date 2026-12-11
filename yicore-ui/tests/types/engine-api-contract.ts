/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
import type { FlowSummary } from '@/types/engine/business-flow'
import type { YcComponentVO } from '@/api/engine/component'
import type {
  InteractionConsumerView,
  InteractionKeyRequest
} from '@/api/engine/interaction-config'
import type { YcScriptDTO, YcScriptValidateDTO, YcScriptVO } from '@/api/engine/script'
import type { YcExecLogVO, YcExecStepVO } from '@/api/engine/trace'

type Equal<Left, Right> =
  (<Type>() => Type extends Left ? 1 : 2) extends
  (<Type>() => Type extends Right ? 1 : 2) ? true : false
type Present<Type> = Exclude<Type, null | undefined>

type Assert<Value extends true> = Value

export type EngineApiContract = [
  Assert<{ scopeType: 'GLOBAL'; cryptoSuite: 'RSA_AES' } extends InteractionKeyRequest ? true : false>,
  Assert<'language' extends keyof YcComponentVO ? false : true>,
  Assert<Equal<FlowSummary['id'], string>>,
  Assert<Equal<Present<YcScriptVO['id']>, string>>,
  Assert<Equal<Present<YcExecLogVO['id']>, string>>,
  Assert<Equal<Present<YcExecStepVO['id']>, string>>,
  Assert<Equal<Present<YcExecStepVO['execId']>, string>>,
  Assert<Equal<Present<InteractionConsumerView['id']>, string>>,
  Assert<Equal<Present<YcScriptDTO['id']>, string>>,
  Assert<Equal<YcScriptValidateDTO['id'], string>>
]
