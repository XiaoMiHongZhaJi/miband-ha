/*
 * Home Assistant REST API 客户端（v2.0）
 * ---------------------------------------------------------------------------
 * 手环只构造请求路径与参数，经 @system.interconnect 交给手机伴侣 App；
 * HA 地址由手机下发，长期访问令牌由手机端注入，手环端不保存令牌。
 *
 * 使用的 HA REST 接口：
 *   GET  /api/                              —— 连通性检测
 *   POST /api/services/<domain>/<service>   —— 调用服务
 *   GET  /api/states/<entity_id>            —— 回读实体状态
 */
import { HA } from './config'
import { fetchViaBridge } from './fetch-bridge'

let currentBaseUrl = String(HA.baseUrl || '').replace(/\/+$/, '')
let currentBaseAuth = String(HA.token || '')

/** 手机伴侣下发配置后更新 HA 地址 */
export function setBaseUrl(url) {
  currentBaseUrl = String(url || '').replace(/\/+$/, '')
}

/** 手机伴侣下发配置后更新 HA 地址 */
export function setBaseAuth(token) {
  currentBaseAuth = String(token || '')
}

function url(path) {
  return currentBaseUrl + path
}

function baseHeaders() {
  return {
    'Authorization': currentBaseAuth,
    'Content-Type': 'application/json',
    'Accept': 'application/json',
  }
}

export function ping() {
  return fetchViaBridge(url('/api/'), { method: 'GET', headers: baseHeaders() })
}

export function callService(domain, service, serviceData) {
  const body = JSON.stringify(serviceData || {})
  return fetchViaBridge(url('/api/services/' + domain + '/' + service), {
    method: 'POST',
    headers: baseHeaders(),
    body,
  })
}

export function getState(entityId) {
  return fetchViaBridge(url('/api/states/' + entityId), {
    method: 'GET',
    headers: baseHeaders(),
  }).then((res) => {
    let state = ''
    try {
      const obj = JSON.parse(res.body)
      state = obj.state || ''
    } catch (e) {
      // 忽略非 JSON 响应
    }
    return { ok: res.ok, status: res.status, state }
  })
}

export function runButton(button) {
  const call = button.call || {}
  return callService(call.domain, call.service, call.serviceData)
}

export function readButtonState(button) {
  if (button.kind !== 'toggle' || !button.state || !button.state.entityId) {
    return Promise.resolve('')
  }
  return getState(button.state.entityId).then((res) => res.state || '')
}
