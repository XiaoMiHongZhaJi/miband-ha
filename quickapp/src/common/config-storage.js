/*
 * 快应用本地配置存储（手机伴侣下发的 HA 地址与按钮清单）
 * 使用 @system.storage，key 不超过 32 字符且不含特殊符号。
 */
import storage from '@system.storage'
import { SETTINGS } from './config'

const KEY = SETTINGS.storageKey || 'ha_dyn_cfg'

export function loadConfig(callback) {
  try {
    storage.get({
      key: KEY,
      default: '',
      success: (data) => {
        let obj = null
        try {
          if (data) obj = JSON.parse(data)
        } catch (e) {
          obj = null
        }
        callback && callback(obj)
      },
      fail: () => callback && callback(null),
    })
  } catch (e) {
    callback && callback(null)
  }
}

export function saveConfig(obj, callback) {
  try {
    storage.set({
      key: KEY,
      value: JSON.stringify(obj || {}),
      success: () => callback && callback(true),
      fail: () => callback && callback(false),
    })
  } catch (e) {
    callback && callback(false)
  }
}

export function clearConfig(callback) {
  try {
    storage.delete({
      key: KEY,
      success: () => callback && callback(true),
      fail: () => callback && callback(false),
    })
  } catch (e) {
    callback && callback(false)
  }
}
