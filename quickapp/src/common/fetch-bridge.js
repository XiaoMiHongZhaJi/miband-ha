/*
 * FetchBridge v1 客户端（连接加固 + 诊断增强版）
 * ---------------------------------------------------------------------------
 * 小米手环 10 Pro 没有 @system.fetch，不能自己联网。
 * 本项目借助手机 AstroBox「网桥 FetchBridge」插件，通过 @system.interconnect
 * 蓝牙通道代发 HTTP 请求，再把响应原路回传。
 *
 * 协议（v1，永久兼容）：
 *   握手：  手环 -> {"tag":"__hs__","count":0}
 *           插件 -> {"tag":"__hs__","count":1,"caps":...}
 *           手环 -> {"tag":"__hs__","count":2}   （不带 caps = v1）
 *   请求：  {"tag":"fetch","id":"...","url":"...","options":{method,headers,body}}
 *   响应：  {"tag":"fetch","id":"...","resp":{ok,status,statusText,headers,body,raw,bodyEncoding}}
 *
 * 本版关键修复：
 *   1) 握手包必须等连接真正打开(onopen / getReadyState==1)后再发，并周期性重试；
 *      之前在 instance() 后立刻发，连接尚未建立，握手包丢失 -> 后续全部超时。
 *   2) 记录 lastError / 链路状态，UI 可显示具体失败原因，不再笼统报"连接失败"。
 *   3) 不使用 Map/Set（部分 Vela 精简引擎不支持，模块顶层 new Map 会黑屏）。
 *
 * 完整协议见 https://github.com/AstralSightStudios/AstroBox-NG-Plugin-MiWear-InterconnectFetch
 */

import interconnect from '@system.interconnect'
import { SETTINGS } from './config'

const HS_TAG = '__hs__'
const FETCH_TAG = 'fetch'

let connect = null
let seq = 0
let linkOpen = false   // interconnect 链路是否已建立
let hsDone = false     // 握手是否完成
let lastError = ''     // 最近一次错误（供 UI 诊断显示）
let lastRx = ''        // 最近收到的原始消息（供诊断）
let hsTimer = null     // 握手重试定时器
const pending = {}     // id -> { resolve, reject, timer }（用普通对象，不用 Map）

function log(s) { try { console.log('[FetchBridge] ' + s) } catch (e) {} }
function setErr(s) { lastError = String(s == null ? '' : s).slice(0, 200); log('ERR ' + lastError) }

/** 供页面读取的诊断快照 */
export function diag() {
  return {
    link: linkOpen ? 1 : 0,
    hs: hsDone ? 1 : 0,
    err: lastError,
    rx: lastRx.slice(0, 120),
    n: Object.keys(pending).length,
  }
}

function nextId() {
  seq += 1
  return 'r' + seq + '_' + Date.now().toString(36)
}

/* ------------------------------ base64 / hex 解码 ------------------------------ */

const B64 = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/'

function base64ToBytes(s) {
  const clean = String(s || '').replace(/[\r\n\s]/g, '').replace(/-/g, '+').replace(/_/g, '/').replace(/=+$/, '')
  const out = []
  let buf = 0
  let bits = 0
  for (let i = 0; i < clean.length; i += 1) {
    const idx = B64.indexOf(clean.charAt(i))
    if (idx < 0) continue
    buf = (buf << 6) | idx
    bits += 6
    if (bits >= 8) {
      bits -= 8
      out.push((buf >> bits) & 0xff)
    }
  }
  return out
}

function hexToBytes(s) {
  const str = String(s || '').replace(/[\r\n\s]/g, '')
  const out = []
  for (let i = 0; i + 1 < str.length; i += 2) {
    const b = parseInt(str.substr(i, 2), 16)
    if (!isNaN(b)) out.push(b)
  }
  return out
}

function utf8Decode(bytes) {
  let out = ''
  for (let i = 0; i < bytes.length;) {
    const b = bytes[i]
    if (b < 0x80) {
      out += String.fromCharCode(b)
      i += 1
    } else if (b < 0xe0) {
      out += String.fromCharCode(((b & 0x1f) << 6) | (bytes[i + 1] & 0x3f))
      i += 2
    } else if (b < 0xf0) {
      out += String.fromCharCode(((b & 0x0f) << 12) | ((bytes[i + 1] & 0x3f) << 6) | (bytes[i + 2] & 0x3f))
      i += 3
    } else {
      const cp = ((b & 0x07) << 18) | ((bytes[i + 1] & 0x3f) << 12) | ((bytes[i + 2] & 0x3f) << 6) | (bytes[i + 3] & 0x3f)
      const u = cp - 0x10000
      out += String.fromCharCode(0xd800 + (u >> 10), 0xdc00 + (u & 0x3ff))
      i += 4
    }
  }
  return out
}

function decodeBody(resp) {
  const enc = resp.bodyEncoding || (resp.raw ? 'base64' : 'text')
  if (enc === 'text') return String(resp.body == null ? '' : resp.body)
  const bytes = enc === 'hex' ? hexToBytes(resp.body) : base64ToBytes(resp.body)
  return utf8Decode(bytes)
}

/* ------------------------------ 连接管理 ------------------------------ */

function sendRaw(obj) {
  if (!connect) { setErr('无 interconnect 实例'); return false }
  // 【关键修复】Vela 官方 @system.interconnect 的 connect.send({data}) 要求 data 为 Object。
  // 之前传 JSON 字符串导致 code=202「参数错误」，数据根本没发出去，网桥收不到任何请求。
  // 必须传对象：框架会把它序列化成 JSON 文本作为 payloadText 送到手机端网桥。
  // 若 obj 本来就是字符串，先解析成对象再发。
  let payload = obj
  if (typeof obj === 'string') {
    try { payload = JSON.parse(obj) } catch (e) { payload = { data: obj } }
  }
  try {
    connect.send({
      data: payload,
      success: () => {},
      fail: (data, code) => {
        setErr('send失败 code=' + code + ' ' + ((data && data.data) || ''))
        linkOpen = false
      },
    })
    return true
  } catch (e) {
    setErr('send异常 ' + (e && e.message))
    return false
  }
}

function doHandshake() {
  // 不带 caps，明确走 v1：单消息响应、text/base64、不压缩、不分片
  sendRaw({ tag: HS_TAG, count: 0 })
  log('握手 count:0 已发')
}

function startHandshakeLoop() {
  if (!linkOpen) return
  doHandshake()
  if (!hsTimer) {
    hsTimer = setInterval(() => {
      if (hsDone) { clearInterval(hsTimer); hsTimer = null; return }
      if (linkOpen) doHandshake()
    }, 2500)
  }
}

function onRawMessage(evt) {
  let text = ''
  if (typeof evt === 'string') text = evt
  else if (evt && typeof evt.data === 'string') text = evt.data
  else if (evt && typeof evt.payloadText === 'string') text = evt.payloadText
  if (!text) return
  lastRx = text

  let msg
  try { msg = JSON.parse(text) } catch (e) { return }
  if (!msg || typeof msg !== 'object') return

  if (msg.tag === HS_TAG) {
    if (msg.count === 1 || msg.count === 2) {
      linkOpen = true
      hsDone = true
      if (msg.count === 1) sendRaw({ tag: HS_TAG, count: 2 }) // 完成三步握手
      if (hsTimer) { clearInterval(hsTimer); hsTimer = null }
      log('握手完成 (v1)')
    }
    return
  }

  if (msg.tag === FETCH_TAG && msg.id && pending[msg.id]) {
    const slot = pending[msg.id]
    delete pending[msg.id]
    if (slot.timer) clearTimeout(slot.timer)
    const resp = msg.resp || {}
    const body = decodeBody(resp)
    const status = resp.status || 0
    if (resp.ok && status >= 200 && status < 300) {
      slot.resolve({ ok: true, status, body })
    } else {
      const detail = 'HTTP ' + status + ' ' + (resp.statusText || '') + ' ' + body.slice(0, 120)
      setErr(detail)
      slot.reject(new Error(detail))
    }
  }
}

/** 初始化连接（幂等）。握手在连接打开后再发，并定时重试。 */
export function init() {
  if (connect) return connect
  try {
    connect = interconnect.instance()
  } catch (e) {
    setErr('instance 失败 ' + (e && e.message))
    return null
  }
  connect.onmessage = onRawMessage
  connect.onopen = () => {
    linkOpen = true
    log('链路 opened')
    startHandshakeLoop()
  }
  connect.onclose = () => { linkOpen = false; hsDone = false; setErr('链路 closed') }
  connect.onerror = (e) => { linkOpen = false; setErr('链路 error code=' + (e && e.code)) }

  // 主动查一次连接状态：若已连接则立即握手
  try {
    connect.getReadyState({
      success: (d) => {
        if (d && d.status === 1) { linkOpen = true; startHandshakeLoop() }
      },
      fail: () => {},
    })
  } catch (e) {}
  return connect
}

/** 查询蓝牙链路是否就绪（1=连接成功）。 */
export function isConnected(callback) {
  init()
  if (!connect) { callback && callback(false); return }
  try {
    connect.getReadyState({
      success: (data) => callback && callback(data && data.status === 1),
      fail: () => callback && callback(false),
    })
  } catch (e) {
    callback && callback(linkOpen)
  }
}

/**
 * 通过网桥发起一次 HTTP 请求。
 * @param {string} url 完整 URL
 * @param {object} options { method, headers, body }
 * @returns {Promise<{ok:boolean,status:number,body:string}>}
 */
export function fetchViaBridge(url, options) {
  init()
  if (!connect) {
    return new Promise((resolve, reject) => { reject(new Error('interconnect 不可用')) })
  }
  const id = nextId()
  const method = (options && options.method) || 'GET'
  const wireOptions = {
    method,
    headers: (options && options.headers) || {},
  }
  if (options && options.body != null) wireOptions.body = options.body

  const timeout = SETTINGS.requestTimeoutMs || 8000
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      if (pending[id]) {
        delete pending[id]
        const d = diag()
        const msg = '请求超时(链路=' + d.link + ',握手=' + d.hs + ') ' + (lastError || '检查 AstroBox 网桥是否监听本包名')
        setErr(msg)
        reject(new Error(msg))
      }
    }, timeout)

    pending[id] = { resolve, reject, timer }
    const sent = sendRaw({ tag: FETCH_TAG, id, url, options: wireOptions })
    if (!sent) {
      delete pending[id]
      clearTimeout(timer)
      reject(new Error('发送失败 ' + lastError))
    }
  })
}
