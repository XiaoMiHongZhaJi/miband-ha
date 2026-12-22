/*
 * ============================================================================
 *  配置文件 —— 你以后只需要改这一个文件
 * ============================================================================
 *
 *  这里写死 Home Assistant 的地址、Token 和所有按钮。
 *  因为手环 10 Pro 不能联网，HTTP 请求由手环构造、经手机上的
 *  AstroBox「网桥 FetchBridge」插件转发，所以地址和 Token 写在手环端即可。
 *
 *  修改步骤：
 *    1. 改下面的 HA.baseUrl 为你自己的 HA 地址（局域网 IP + 端口）
 *    2. 改 HA.token 为你在 HA 里生成的「长期访问令牌」
 *    3. 按你的实际实体，改 BUTTONS 数组（每个按钮对应一个 HA service 调用）
 *    4. 重新 npm run build 生成 rpk，装到手环
 *
 *  ⚠️ 令牌是敏感信息。建议单独建一个专用长期令牌，随时可在 HA 里撤销。
 *     不要把填好令牌的 config.js 或编译出的 rpk 提交/分享到公开仓库。
 * ============================================================================
 */

export const HA = {
  // Home Assistant 地址。必须是手机能访问到的局域网地址（手机负责转发请求）。
  // 例：http://192.168.1.100:8123  或  http://homeassistant.local:8123
  // ⚠️ 不要用 localhost —— 请求是手机发出的，localhost 指向手机自己。
  baseUrl: 'http://192.168.1.100:8123',

  // 长期访问令牌：HA 网页 → 左下角头像 → 安全 → 长期访问令牌 → 创建令牌
  token: 'PASTE_YOUR_LONG_LIVED_ACCESS_TOKEN_HERE',
}

export const SETTINGS = {
  // 开关类按钮状态自动刷新间隔（毫秒）。设 0 则关闭轮询，只在点击后刷新一次。
  stateRefreshMs: 15000,
  // 单个 HTTP 请求超时（毫秒）。蓝牙转发 + HA 响应需要时间，太短会误判失败。
  requestTimeoutMs: 8000,
  // 点击成功提示停留时间（毫秒）
  toastMs: 1200,
}

/*
 * 按钮清单。每个按钮就是一次 HA service 调用：
 *
 *   kind: 'toggle'  —— 开关类。有开/关状态，按钮底色随状态变化，点击执行 call 后回读状态。
 *   kind: 'action'  —— 动作类。自动化 / 脚本 / 场景 / 按钮。点击执行一次 call，不回读状态。
 *
 *   call: { domain, service, serviceData }
 *         对应 HA 的 POST /api/services/<domain>/<service>
 *         serviceData 通常含 entity_id，也可带其它参数。
 *
 *   state: (仅 toggle 需要) { entityId, onValue, offValue }
 *         回读 GET /api/states/<entityId>，用 state 字段和 onValue/offValue 比对。
 *
 * ---------------------------------------------------------------------------
 * 常见写法速查（domain / service / entity_id）：
 *   开关：      switch.turn_on / switch.turn_off / switch.toggle   entity: switch.xxx
 *   灯：        light.turn_on / light.turn_off / light.toggle      entity: light.xxx
 *   自动化：    automation.trigger                                entity: automation.xxx
 *   脚本：      script.turn_on                                    entity: script.xxx
 *   场景：      scene.turn_on                                     entity: scene.xxx
 *   输入按钮：  input_button.press                                entity: input_button.xxx
 *   按钮实体：  button.press                                      entity: button.xxx
 *   输入布尔：  input_boolean.toggle                              entity: input_boolean.xxx
 *   罩/窗帘：   cover.open_cover / cover.close_cover              entity: cover.xxx
 * ---------------------------------------------------------------------------
 * 下面是一组示例按钮，请把 entity_id 换成你自己的实体。
 * 按钮数量不限：每页显示 6 个，左右滑动切换页面，下方圆点显示当前页并可点击跳转。
 * 最多支持 8 页（48 个按钮），超出部分会被忽略。
 */
export const BUTTONS = [
  {
    id: 'light',
    label: '客厅灯',
    kind: 'toggle',
    call: { domain: 'light', service: 'toggle', serviceData: { entity_id: 'light.living_room' } },
    state: { entityId: 'light.living_room', onValue: 'on', offValue: 'off' },
  },
  {
    id: 'switch',
    label: '插座',
    kind: 'toggle',
    call: { domain: 'switch', service: 'toggle', serviceData: { entity_id: 'switch.ac' } },
    state: { entityId: 'switch.ac', onValue: 'on', offValue: 'off' },
  },
  {
    id: 'script',
    label: '脚本',
    kind: 'action',
    call: { domain: 'script', service: 'turn_on', serviceData: { entity_id: 'script.movie_mode' } },
  },
  {
    id: 'scene',
    label: '回家场景',
    kind: 'action',
    call: { domain: 'scene', service: 'turn_on', serviceData: { entity_id: 'scene.home' } },
  },
  {
    id: 'automation',
    label: '晚安',
    kind: 'action',
    call: { domain: 'automation', service: 'trigger', serviceData: { entity_id: 'automation.goodnight' } },
  },
]
