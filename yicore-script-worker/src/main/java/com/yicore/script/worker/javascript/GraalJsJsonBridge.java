/*
 * Copyright (c) 2026 YiCore Contributors
 * SPDX-License-Identifier: MIT
 */
package com.yicore.script.worker.javascript;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.yicore.script.api.protocol.ProtocolJsonValues;
import com.yicore.script.worker.WorkerScriptFailure;

import java.util.Map;

/** Converts protocol values to and from guest-owned JSON values. */
public final class GraalJsJsonBridge {
    private static final ObjectMapper MAPPER = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    private GraalJsJsonBridge() {
    }

    public static String serializeInput(Map<String, Object> input) throws WorkerScriptFailure {
        try {
            return MAPPER.writeValueAsString(ProtocolJsonValues.immutableMapCopy(input));
        } catch (JsonProcessingException | RuntimeException exception) {
            throw WorkerScriptFailure.runtime(exception);
        }
    }

    public static Object parseOutput(String json) throws WorkerScriptFailure {
        try {
            return ProtocolJsonValues.immutableCopy(MAPPER.readValue(json, Object.class));
        } catch (JsonProcessingException | RuntimeException exception) {
            throw WorkerScriptFailure.runtime(exception);
        }
    }

    public static String inputExpression(String json) throws WorkerScriptFailure {
        try {
            String quoted = MAPPER.writeValueAsString(json);
            return "(function(value) {"
                    + " const seen = new WeakSet();"
                    + " function freeze(value) {"
                    + "  if (value === null || typeof value !== 'object' || seen.has(value)) return value;"
                    + "  seen.add(value); Object.freeze(value);"
                    + "  for (const key of Object.keys(value)) freeze(value[key]);"
                    + "  return value;"
                    + " }"
                    + " return freeze(value);"
                    + "})(JSON.parse(" + quoted + "))";
        } catch (JsonProcessingException exception) {
            throw WorkerScriptFailure.runtime(exception);
        }
    }

    public static String outputNormalizer() {
        return "(function() {"
                + " const apply = Reflect.apply;"
                + " const ownKeys = Reflect.ownKeys;"
                + " const finite = Number.isFinite;"
                + " const stringify = JSON.stringify;"
                + " const getPrototypeOf = Object.getPrototypeOf;"
                + " const getDescriptor = Object.getOwnPropertyDescriptor;"
                + " const defineProperty = Object.defineProperty;"
                + " const create = Object.create;"
                + " const setPrototypeOf = Object.setPrototypeOf;"
                + " const objectPrototype = Object.prototype;"
                + " const hasOwnProperty = Object.prototype.hasOwnProperty;"
                + " const objectToString = Object.prototype.toString;"
                + " const numberValueOf = Number.prototype.valueOf;"
                + " const booleanValueOf = Boolean.prototype.valueOf;"
                + " const stringValueOf = String.prototype.valueOf;"
                + " const bigintValueOf = BigInt.prototype.valueOf;"
                + " const symbolValueOf = Symbol.prototype.valueOf;"
                + " const regexpExec = RegExp.prototype.exec;"
                + " const arrayIsArray = Array.isArray;"
                + " const arrayBufferIsView = ArrayBuffer.isView;"
                + " const arrayBufferByteLength = getDescriptor(ArrayBuffer.prototype, 'byteLength').get;"
                + " const dateGetTime = Date.prototype.getTime;"
                + " const promiseThen = Promise.prototype.then;"
                + " const mapHas = Map.prototype.has;"
                + " const setHas = Set.prototype.has;"
                + " const weakMapHas = WeakMap.prototype.has;"
                + " const WeakSetType = WeakSet;"
                + " const weakSetHas = WeakSet.prototype.has;"
                + " const weakSetAdd = WeakSet.prototype.add;"
                + " const weakSetDelete = WeakSet.prototype.delete;"
                + " return function(value) {"
                + "  const ancestors = new WeakSetType();"
                + "  function call(functionValue, receiver, argumentsValue) { return apply(functionValue, receiver, argumentsValue); }"
                + "  function property(result, key, value) {"
                + "   call(defineProperty, Object, [result, key, { value: value, enumerable: true, writable: true, configurable: true }]);"
                + "  }"
                + "  function hasBrand(functionValue, value, argumentsValue) {"
                + "   try { call(functionValue, value, argumentsValue); return true; } catch (ignored) { return false; }"
                + "  }"
                + "  function normalize(value, root) {"
                + "   if (value === undefined) { if (root) return null; throw new Error('undefined'); }"
                + "   if (value === null || typeof value === 'boolean' || typeof value === 'string') return value;"
                + "   if (typeof value === 'number') { if (!call(finite, Number, [value])) throw new Error('number'); return value; }"
                + "   if (typeof value !== 'object') throw new Error('type');"
                + "   if (hasBrand(dateGetTime, value, [])"
                + "       || hasBrand(promiseThen, value, [undefined, undefined])"
                + "       || hasBrand(mapHas, value, [null])"
                + "       || hasBrand(setHas, value, [null])"
                + "       || hasBrand(weakMapHas, value, [null])"
                + "       || hasBrand(weakSetHas, value, [null])"
                + "       || hasBrand(numberValueOf, value, [])"
                + "       || hasBrand(booleanValueOf, value, [])"
                + "       || hasBrand(stringValueOf, value, [])"
                + "       || hasBrand(bigintValueOf, value, [])"
                + "       || hasBrand(symbolValueOf, value, [])"
                + "       || hasBrand(regexpExec, value, [''])"
                + "       || hasBrand(arrayBufferByteLength, value, [])"
                + "       || call(arrayBufferIsView, ArrayBuffer, [value])) throw new Error('object');"
                + "   const array = call(arrayIsArray, Array, [value]);"
                + "   if (!array && call(objectToString, value, []) !== '[object Object]') throw new Error('object');"
                + "   const prototype = call(getPrototypeOf, Object, [value]);"
                + "   if (!array && prototype !== objectPrototype && prototype !== null) throw new Error('prototype');"
                + "   if (call(weakSetHas, ancestors, [value])) throw new Error('cycle');"
                + "   call(weakSetAdd, ancestors, [value]);"
                + "   try {"
                + "    const keys = call(ownKeys, Reflect, [value]);"
                + "    if (array) {"
                + "     if (keys.length !== value.length + 1) throw new Error('property');"
                + "     const result = [];"
                + "     call(setPrototypeOf, Object, [result, null]);"
                + "     for (let index = 0; index < value.length; index++) {"
                + "      const descriptor = call(getDescriptor, Object, [value, index]);"
                + "      if (descriptor === undefined || !descriptor.enumerable"
                + "          || !call(hasOwnProperty, descriptor, ['value'])) throw new Error('property');"
                + "      property(result, index, normalize(descriptor.value, false));"
                + "     }"
                + "     return result;"
                + "    }"
                + "    const result = call(create, Object, [null]);"
                + "    for (let index = 0; index < keys.length; index++) {"
                + "     const key = keys[index];"
                + "     const descriptor = call(getDescriptor, Object, [value, key]);"
                + "     if (typeof key !== 'string' || !descriptor.enumerable"
                + "         || !call(hasOwnProperty, descriptor, ['value'])) throw new Error('property');"
                + "     property(result, key, normalize(descriptor.value, false));"
                + "    }"
                + "    return result;"
                + "   } finally {"
                + "    call(weakSetDelete, ancestors, [value]);"
                + "   }"
                + "  }"
                + "  return call(stringify, JSON, [normalize(value, true)]);"
                + " };"
                + "})()";
    }
}
