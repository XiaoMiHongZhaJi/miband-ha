/*
 * Home Assistant REST API 客户端
 * ---------------------------------------------------------------------------
 * 所有请求都经由 FetchBridge 网桥转发（手环本身不能联网）。
 * HA 地址与 Token 写死在 config.js。
 *
 * 使用的 HA REST 接口：
 *   GET  /api/                      —— 连通性/令牌检测
 *   POST /api/services/<domain>/<service>  —— 调用服务（开关/灯/自动化/脚本/场景/按钮）
 *   GET  /api/states/<entity_id>    —— 回读实体状态
 */

import { HA } from './config'
import { fetchViaBridge } from './fetch-bridge'

function url(path) {
  return String(HA.baseUrl).replace(/\/+$/, '') + path
}

function authHeaders() {
  return {
    Authorization: 'Bearer ' + HA.token,
    'Content-Type': 'application/json',
    Accept: 'application/json',
  }
}

/** 检测 HA 连通性与令牌是否有效 */
export function ping() {
  return fetchViaBridge(url('/api/'), { method: 'GET', headers: authHeaders() })
}

/** 调用一个 HA service */
export function callService(domain, service, serviceData) {
  const body = JSON.stringify(serviceData || {})
  return fetchViaBridge(url('/api/services/' + domain + '/' + service), {
    method: 'POST',
    headers: authHeaders(),
    body,
  })
}

/** 回读实体状态，返回 state 字符串 */
export function getState(entityId) {
  return fetchViaBridge(url('/api/states/' + entityId), {
    method: 'GET',
    headers: authHeaders(),
  }).then((res) => {
    let state = ''
    try {
      const obj = JSON.parse(res.body)
      state = obj.state || ''
    } catch (e) {
      // 响应可能不是 JSON，忽略
    }
    return { ok: res.ok, status: res.status, state }
  })
}

/** 按按钮配置执行动作 */
export function runButton(button) {
  const call = button.call || {}
  return callService(call.domain, call.service, call.serviceData)
}

/** 按按钮配置回读开关状态，返回 'on' / 'off' / '' */
export function readButtonState(button) {
  if (button.kind !== 'toggle' || !button.state || !button.state.entityId) {
    return Promise.resolve('')
  }
  return getState(button.state.entityId).then((res) => res.state || '')
}
