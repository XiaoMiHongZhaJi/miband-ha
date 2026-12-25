/*
 * FetchBridge v1 客户端 + 手机伴侣配置下发协议（v2.0）
 * ---------------------------------------------------------------------------
 * 小米手环 10 Pro 没有 @system.fetch，不能自己联网。
 * 本项目借助手机伴侣 App，通过 @system.interconnect 与「小米运动健康」
 * XMS 中继通道代发 HTTP 请求，再把响应原路回传。手机端注入 HA 令牌。
 *
 * 协议：
 *   握手：  手环 -> {"tag":"__hs__","count":0}
 *           手机 -> {"tag":"__hs__","count":1,"caps":...}
 *           手环 -> {"tag":"__hs__","count":2}   （不带 caps = v1）
 *   上线：  手环 -> {"tag":"hello","ver":"2.0.0"}
 *           手机 -> {"tag":"hello-ack"} 并自动下发按钮配置
 *   请求：  {"tag":"fetch","id":"...","url":"...","options":{method,headers,body}}
 *   响应：  {"tag":"fetch","id":"...","resp":{ok,status,statusText,headers,body,raw,bodyEncoding}}
 *   配置：  手机 -> {"tag":"config-begin","id","total"}
 *                  {"tag":"config-part","id","index","data"}
 *                  {"tag":"config-end","id","count"}
 *           手环 -> {"tag":"config-ack","id","ok":true,"count":N}
 *
 * 注意：不使用 Map/Set（部分 Vela 精简引擎不支持）。
 */
import interconnect from '@system.interconnect'
import { SETTINGS } from './config'
import { saveConfig } from './config-storage'

const HS_TAG = '__hs__'
const FETCH_TAG = 'fetch'
const APP_VER = '2.0.4'

let connect = null
let seq = 0
let linkOpen = false
let hsDone = false
let helloAck = false
let lastRxAt = 0
let lastError = ''
let lastRx = ''
let hsTimer = null
let helloSent = false
let configListener = null
let linkListener = null
let cfgBuf = { id: '', total: 0, parts: {} }
const pending = {}
const waitQueue = []
// 静默态：不解绑/不轮询/不应答手机 ping，让 Vela 判定应用「不活跃」
let suspended = false
let detached = false

function log(s) { try { console.log('[FetchBridge] ' + s) } catch (e) {} }
function setErr(s) { lastError = String(s == null ? '' : s).slice(0, 200); log('ERR ' + lastError) }

export function diag() {
  return {
    link: linkOpen ? 1 : 0,
    hs: hsDone ? 1 : 0,
    err: lastError,
    rx: lastRx.slice(0, 120),
    n: Object.keys(pending).length,
  }
}

/** 链路状态快照，供页面按真实连接情况显示状态栏 */
export function getLinkState() {
  const now = Date.now()
  return {
    link: linkOpen ? 1 : 0,
    hs: hsDone ? 1 : 0,
    hello: helloAck ? 1 : 0,
    rxAgeMs: lastRxAt ? (now - lastRxAt) : -1,
    err: lastError,
    queue: waitQueue.length,
  }
}

/** 注册链路状态变化回调：callback({link, hs, hello, err, queue}) */
export function onLinkChange(cb) {
  linkListener = cb
}

function notifyLink() {
  if (linkListener) {
    try { linkListener(getLinkState()) } catch (e) {}
  }
}

/** 注册手机下发配置后的回调函数：callback({ha:{baseUrl}, buttons:[...]}) */
export function onConfig(cb) {
  configListener = cb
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
  if (suspended) return false
  if (!connect) { setErr('无 interconnect 实例'); return false }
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
  sendRaw({ tag: HS_TAG, count: 0 })
  log('握手 count:0 已发')
}

function sendHello() {
  if (helloSent) return
  helloSent = true
  sendRaw({ tag: 'hello', ver: APP_VER })
  log('hello 已发')
}

function startHandshakeLoop() {
  if (suspended) return
  if (linkOpen) {
    doHandshake()
    sendHello()
  }
  // 即便链路尚未 open 也启动重试，保证亮屏后 onopen 迟来时仍能自动握手
  if (!hsTimer) {
    hsTimer = setInterval(() => {
      if (suspended || hsDone) { clearInterval(hsTimer); hsTimer = null; return }
      if (linkOpen) doHandshake()
    }, 2500)
  }
}

/** 握手完成后再发送排队中的请求，避免「手机已执行、手环端响应丢失」造成按钮卡住 */
function flushWaitQueue() {
  if (suspended || !hsDone || waitQueue.length === 0) return
  const items = waitQueue.splice(0, waitQueue.length)
  for (let i = 0; i < items.length; i += 1) {
    const item = items[i]
    if (!pending[item.id]) continue
    const slot = pending[item.id]
    const sent = sendRaw({ tag: FETCH_TAG, id: item.id, url: item.url, options: item.options })
    if (!sent) {
      clearTimeout(slot.timer)
      delete pending[item.id]
      slot.reject(new Error('发送失败 ' + lastError))
    }
  }
}

/* ------------------------------ 配置分片接收 ------------------------------ */

function handleConfigMessage(msg) {
  const tag = msg.tag
  if (tag === 'config-begin') {
    cfgBuf = { id: msg.id || '', total: msg.total || 0, len: msg.len || 0, parts: {} }
    log('开始接收配置，共 ' + cfgBuf.total + ' 片')
    return
  }
  if (tag === 'config-part') {
    if (cfgBuf.id !== msg.id) return
    if (msg.index < 0 || msg.index >= cfgBuf.total) return
    cfgBuf.parts[msg.index] = msg.data || ''
    return
  }
  if (tag === 'config-end') {
    if (cfgBuf.id !== msg.id) {
      sendRaw({ tag: 'config-ack', id: msg.id, ok: false, err: '会话不匹配' })
      return
    }
    const missing = []
    for (let i = 0; i < cfgBuf.total; i += 1) {
      if (!cfgBuf.parts[i] && cfgBuf.parts[i] !== '') missing.push(i)
    }
    let text = ''
    for (let i = 0; i < cfgBuf.total; i += 1) {
      text += (cfgBuf.parts[i] || '')
    }
    const expectLen = cfgBuf.len || 0
    cfgBuf = { id: '', total: 0, len: 0, parts: {} }
    if (missing.length > 0) {
      setErr('配置分片缺失 ' + missing.join(','))
      sendRaw({ tag: 'config-ack', id: msg.id, ok: false, err: '分片缺失', missing: missing })
      return
    }
    if (expectLen && text.length !== expectLen) {
      setErr('配置长度不符 ' + text.length + '/' + expectLen)
      sendRaw({ tag: 'config-ack', id: msg.id, ok: false, err: '长度不符' })
      return
    }
    let obj = null
    try { obj = JSON.parse(text) } catch (e) {
      setErr('配置解析失败 ' + (e && e.message))
      sendRaw({ tag: 'config-ack', id: msg.id, ok: false, err: 'JSON解析失败' })
      return
    }
    const btns = Array.isArray(obj.buttons) ? obj.buttons : []
    saveConfig(obj, (ok) => {
      if (ok) {
        log('配置已保存，按钮 ' + btns.length + ' 个')
        if (configListener) {
          try { configListener(obj) } catch (e) { setErr('配置回调异常') }
        }
        sendRaw({ tag: 'config-ack', id: msg.id, ok: true, count: btns.length })
      } else {
        setErr('配置存储失败')
        sendRaw({ tag: 'config-ack', id: msg.id, ok: false, err: '存储失败' })
      }
    })
  }
}

function onRawMessage(evt) {
  if (suspended) return
  let text = ''
  if (typeof evt === 'string') text = evt
  else if (evt && typeof evt.data === 'string') text = evt.data
  else if (evt && typeof evt.payloadText === 'string') text = evt.payloadText
  if (!text) return
  lastRx = text
  lastRxAt = Date.now()

  let msg
  try { msg = JSON.parse(text) } catch (e) { return }
  if (!msg || typeof msg !== 'object') return

  if (msg.tag === HS_TAG) {
    if (msg.count === 1 || msg.count === 2) {
      linkOpen = true
      hsDone = true
      if (msg.count === 1) sendRaw({ tag: HS_TAG, count: 2 })
      if (hsTimer) { clearInterval(hsTimer); hsTimer = null }
      log('握手完成 (v1)')
      notifyLink()
      flushWaitQueue()
    }
    return
  }

  if (msg.tag === 'config-begin' || msg.tag === 'config-part' || msg.tag === 'config-end') {
    handleConfigMessage(msg)
    return
  }

  if (msg.tag === 'hello-ack') {
    helloAck = true
    log('手机伴侣已确认 hello')
    notifyLink()
    return
  }

  if (msg.tag === 'ping') {
    sendRaw({ tag: 'ping-reply', t: Date.now() })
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

export function init() {
  if (suspended) return null
  if (!connect) {
    try {
      connect = interconnect.instance()
    } catch (e) {
      setErr('instance 失败 ' + (e && e.message))
      return null
    }
    detached = true
  }
  if (detached) {
    connect.onmessage = onRawMessage
    connect.onopen = () => {
      linkOpen = true
      log('链路 opened')
      startHandshakeLoop()
      notifyLink()
    }
    connect.onclose = () => {
      linkOpen = false; hsDone = false; helloAck = false; helloSent = false
      setErr('链路 closed'); notifyLink()
    }
    connect.onerror = (e) => {
      linkOpen = false; setErr('链路 error code=' + (e && e.code)); notifyLink()
    }
    detached = false
    try {
      connect.getReadyState({
        success: (d) => {
          if (d && d.status === 1) { linkOpen = true; startHandshakeLoop(); notifyLink() }
        },
        fail: () => {},
      })
    } catch (e) {}
  }
  return connect
}

/** 进入静默态：停止一切互联定时任务、解绑消息监听、清理在途请求，不再让系统判定为「后台活跃」 */
export function suspend() {
  suspended = true
  if (hsTimer) { clearInterval(hsTimer); hsTimer = null }
  const keys = Object.keys(pending)
  for (let i = 0; i < keys.length; i += 1) {
    const slot = pending[keys[i]]
    if (slot && slot.timer) clearTimeout(slot.timer)
    if (slot && slot.reject) {
      try { slot.reject(new Error('应用进入静默态')) } catch (e) {}
    }
    delete pending[keys[i]]
  }
  while (waitQueue.length > 0) {
    const item = waitQueue.shift()
    if (item && item.reject) {
      try { item.reject(new Error('应用进入静默态')) } catch (e) {}
    }
  }
  cfgBuf = { id: '', total: 0, len: 0, parts: {} }
  if (connect && !detached) {
    try {
      connect.onmessage = null
      connect.onopen = null
      connect.onclose = null
      connect.onerror = null
    } catch (e) {}
    detached = true
  }
  linkOpen = false
  hsDone = false
  helloAck = false
  helloSent = false
  log('已静默：释放互联监听与在途请求')
  notifyLink()
}

/** 回到活跃态：重新绑定互联监听并发起握手 */
export function resume() {
  suspended = false
  init()
  startHandshakeLoop()
  notifyLink()
  return connect
}

/** 亮屏后等待握手超时时强制重新发起握手 */
export function forceHandshake() {
  if (suspended) return
  hsDone = false
  helloAck = false
  helloSent = false
  if (hsTimer) { clearInterval(hsTimer); hsTimer = null }
  init()
  startHandshakeLoop()
  notifyLink()
}

export function isConnected(callback) {
  init()
  if (suspended || !connect) { callback && callback(false); return }
  // 已收到手机伴侣的握手应答即视为连接成功，不被 getReadyState 的瞬时状态覆盖
  if (hsDone) { callback && callback(true); return }
  try {
    connect.getReadyState({
      success: (data) => callback && callback(data && data.status === 1),
      fail: () => callback && callback(false),
    })
  } catch (e) {
    callback && callback(linkOpen)
  }
}

export function fetchViaBridge(url, options) {
  init()
  if (suspended || !connect) {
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
        const msg = '请求超时(链路=' + d.link + ',握手=' + d.hs + ') ' + (lastError || '检查手机伴侣是否运行')
        setErr(msg)
        reject(new Error(msg))
      }
    }, timeout)

    pending[id] = { resolve, reject, timer }
    if (hsDone) {
      const sent = sendRaw({ tag: FETCH_TAG, id, url, options: wireOptions })
      if (!sent) {
        delete pending[id]
        clearTimeout(timer)
        reject(new Error('发送失败 ' + lastError))
      }
    } else {
      // 握手尚未完成：先排队，握手完成后统一发出
      waitQueue.push({ id, url, options: wireOptions, reject })
      startHandshakeLoop()
    }
  })
}
