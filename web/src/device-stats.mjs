import { readFile } from 'node:fs/promises';

const DEVICE_STATS_URL = process.env.DEVICE_STATS_URL || 'https://cast.weenas.com/api/stats/devices';
const FALLBACK_PATH = new URL('./data/device-stats.fallback.json', import.meta.url);

/** Official devices tested directly by the CastBay team. */
export const TESTED_DEVICES = [
  {
    maker: 'Sony',
    model: 'BRAVIA XR-55X90L (4K)',
    android: '12',
    maxMirror: '2160p (H.265)',
    status: {
      en: 'Tested: 4K H.265 mirroring, music, video, DLNA',
      zh: '已测试：H.265 4K 屏幕镜像及其他全部功能',
    },
  },
  {
    maker: 'TCL',
    model: 'TCL TV',
    android: '9',
    maxMirror: '1080p',
    status: {
      en: 'Tested: AirPlay mirroring, music, video',
      zh: '已测试：AirPlay 镜像、音乐、视频',
    },
  },
  {
    maker: 'Xiaomi',
    model: 'Xiaomi TV 4 (MiTV4, Amlogic, 32-bit)',
    android: '6.0.1',
    maxMirror: '1080p',
    status: {
      en: 'Tested: iPhone mirroring, music (~0.3 s decode latency)',
      zh: '已测试：iPhone 屏幕镜像、音乐（解码延迟约 0.3 秒）',
    },
  },
  {
    maker: 'Google',
    model: 'Google TV Streamer',
    android: '14',
    maxMirror: '2160p (H.265)',
    status: {
      en: 'Tested: hardware HEVC (4K mirroring on a 4K screen)',
      zh: '已安装运行，带硬件 HEVC 解码（接 4K 屏幕时可 4K 镜像）',
    },
  },
  {
    maker: 'BYD',
    model: 'DiLink 5.0 (Car display, touch screen)',
    android: '12',
    maxMirror: '1080p',
    status: {
      en: 'Tested: mirroring, music, video, steering-wheel controls',
      zh: '已测试：屏幕镜像、音乐、视频、方向盘按键切歌和暂停',
    },
  },
];

/**
 * Loads aggregated device statistics from cast-ops, falling back to the local snapshot
 * when offline or when the endpoint is not yet reachable.
 */
export async function loadDeviceStats(logger = console) {
  if (!process.env.SKIP_DEVICE_STATS_FETCH) {
    try {
      const controller = new AbortController();
      const timer = setTimeout(() => controller.abort(), 5000);
      const res = await fetch(DEVICE_STATS_URL, {
        signal: controller.signal,
        headers: { Accept: 'application/json' },
      });
      clearTimeout(timer);
      if (res.ok) {
        const data = await res.json();
        if (data && Array.isArray(data.models) && data.summary) {
          return data;
        }
      }
    } catch (err) {
      logger.warn?.(`[devices] Failed to fetch ${DEVICE_STATS_URL}, using fallback snapshot: ${err?.message || err}`);
    }
  }
  const raw = await readFile(FALLBACK_PATH, 'utf8');
  return JSON.parse(raw);
}
