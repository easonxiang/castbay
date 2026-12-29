import { execFileSync } from 'node:child_process';
import { existsSync } from 'node:fs';
import { cp, mkdir, readdir, readFile, rm, writeFile } from 'node:fs/promises';
import { pathToFileURL } from 'node:url';
import { Marked } from 'marked';
import buildLatestApk from '../integrations/latest-apk.mjs';
import buildLatestDesktop from '../integrations/latest-desktop.mjs';
import { releaseApks } from '../src/checksums.mjs';
import { APK_URL, BASE_URL, CERT_SHA256, PAGES, formatDate, otherLang, pagePath, strings } from '../src/i18n.mjs';
import { TESTED_DEVICES, loadDeviceStats } from '../src/device-stats.mjs';
import { voices } from '../src/voices.mjs';

const ROOT = new URL('../', import.meta.url);
const DIST = new URL('dist/', ROOT);
const PUBLIC = new URL('public/', ROOT);
const PAGES_DIR = new URL('src/pages/', ROOT);
const RELEASES_DIR = new URL('src/content/releases/', ROOT);
const DESKTOP_DIR = new URL('src/content/desktop/', ROOT);
const TEMPLATES_DIR = new URL('templates/', ROOT);

const escapeHtml = (s) =>
  String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');

const escapeXml = (s) =>
  String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;').replace(/'/g, '&apos;');

const stripTags = (s) =>
  String(s).replace(/<[^>]+>/g, '').replace(/&quot;/g, '"').replace(/&#39;/g, "'").replace(/&amp;/g, '&').replace(/&lt;/g, '<').replace(/&gt;/g, '>').trim();

/** Parses simple YAML-style frontmatter at the top of .md and .html files. */
function parseFrontmatter(raw) {
  const match = /^---\r?\n([\s\S]*?)\r?\n---\r?\n([\s\S]*)$/.exec(raw);
  if (!match) return { data: {}, body: raw };
  const data = {};
  for (const line of match[1].split(/\r?\n/)) {
    const m = /^([A-Za-z0-9_-]+):\s*(.*)$/.exec(line.trim());
    if (!m) continue;
    let val = m[2].trim();
    if ((val.startsWith("'") && val.endsWith("'")) || (val.startsWith('"') && val.endsWith('"'))) {
      val = val.slice(1, -1);
    } else if (val === 'true') {
      val = true;
    } else if (val === 'false') {
      val = false;
    }
    data[m[1]] = val;
  }
  return { data, body: match[2] };
}

/** GitHub-compatible heading slugger (matches @astrojs/markdown-satteri output). */
function createSlugger() {
  const seen = new Map();
  return (rawText) => {
    const base = stripTags(rawText)
      .toLowerCase()
      .replace(/[^\p{L}\p{N}\s_-]/gu, '')
      .replace(/\s+/g, '-');
    const count = seen.get(base) ?? 0;
    seen.set(base, count + 1);
    return count === 0 ? base : `${base}-${count}`;
  };
}

/** Renders Markdown to HTML and collects h2/h3 headings for the TOC. */
function renderMarkdown(md) {
  const headings = [];
  const slug = createSlugger();
  const marked = new Marked({ gfm: true, breaks: false });
  marked.use({
    renderer: {
      heading({ tokens, depth }) {
        const html = this.parser.parseInline(tokens);
        const text = stripTags(html);
        const id = slug(text);
        if (depth === 2 || depth === 3) {
          headings.push({ depth, slug: id, text });
        }
        return `<h${depth} id="${escapeHtml(id)}">${html}</h${depth}>\n`;
      },
    },
  });
  return { html: marked.parse(md), headings };
}

const newestFirst = (a, b) => {
  const x = a.split('.').map(Number);
  const y = b.split('.').map(Number);
  for (let i = 0; i < Math.max(x.length, y.length); i++) {
    if ((x[i] ?? 0) !== (y[i] ?? 0)) return (y[i] ?? 0) - (x[i] ?? 0);
  }
  return 0;
};

async function loadReleases(baseDir, lang) {
  const dir = new URL(`${lang}/`, baseDir);
  const files = (await readdir(dir)).filter((f) => f.endsWith('.md'));
  const items = await Promise.all(
    files.map(async (file) => {
      const raw = await readFile(new URL(file, dir), 'utf8');
      const { data, body } = parseFrontmatter(raw);
      const date = new Date(`${data.date}T00:00:00Z`);
      const { html } = renderMarkdown(body);
      return { version: String(data.version), date, html };
    }),
  );
  return items.sort((a, b) => newestFirst(a.version, b.version));
}

function renderTemplate(tpl, vars) {
  return tpl.replace(/\{\{([A-Za-z0-9_]+)\}\}/g, (_, key) => vars[key] ?? '');
}

function renderPage(pageTemplate, { lang, page, title, description, extraHead = '', body }) {
  const s = strings[lang];
  const other = otherLang(lang);
  const url = page ? BASE_URL + pagePath(lang, page) : null;
  const current = page ? pagePath(lang, page) : null;

  const nav = [
    { href: pagePath(lang, 'guide'), text: s.guide },
    { href: pagePath(lang, 'tech'), text: s.tech },
    { href: pagePath(lang, 'changelog'), text: s.changelog },
    { href: pagePath(lang, 'faq'), text: s.faq },
    { href: pagePath(lang, 'voices'), text: s.voices },
    { href: 'https://github.com/weenas/castbay', text: 'GitHub' },
  ];

  const footerPages = ['index', 'download', 'guide', 'desktop-guide', 'tech', 'faq', 'changelog', 'compatibility', 'devices', 'compare', 'feedback', 'voices', 'privacy'];
  const labels = {
    index: s.home, download: s.download, guide: s.guide, 'desktop-guide': s.desktopGuide, tech: s.tech, faq: s.faq, changelog: s.changelog,
    compatibility: s.compatibility, devices: s.devices, compare: s.compare, feedback: s.feedback, voices: s.voices, privacy: s.privacy,
  };
  const X_ICON = '<svg width="14" height="14" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="M18.244 2.25h3.308l-7.227 8.26 8.502 11.24H16.17l-5.214-6.817L4.99 21.75H1.68l7.73-8.835L1.254 2.25H8.08l4.713 6.231zm-1.161 17.52h1.833L7.084 4.126H5.117z"/></svg>';
  const footerLinks = [
    ...footerPages.filter((p) => p !== page).map((p) => ({ href: pagePath(lang, p), text: labels[p] })),
    { href: 'https://launcher.castbay.app', text: lang === 'zh' ? '映湾桌面' : 'CastBay Launcher' },
    { href: 'https://github.com/weenas/castbay/releases', text: s.releases },
    { href: 'https://github.com/weenas/castbay', text: 'GitHub' },
    { href: 'https://x.com/weenas_studio', text: '@weenas_studio', icon: X_ICON, ariaLabel: 'X (@weenas_studio)' },
  ];

  const structuredData =
    page === 'index'
      ? `<script type="application/ld+json">${JSON.stringify(
          {
            '@context': 'https://schema.org',
            '@type': 'SoftwareApplication',
            name: 'CastBay',
            alternateName: '映湾投屏',
            url,
            description,
            inLanguage: s.htmlLang,
            applicationCategory: 'MultimediaApplication',
            operatingSystem: 'Android 6.0 or later (TVs, TV boxes, car displays, tablets)',
            offers: { '@type': 'Offer', price: '0', priceCurrency: 'USD' },
            downloadUrl: APK_URL,
            softwareHelp: 'https://github.com/weenas/castbay',
            license: 'https://www.gnu.org/licenses/gpl-3.0.html',
            isAccessibleForFree: true,
            image: `${BASE_URL}/assets/og.jpg?v=3`,
          },
          null,
          2,
        )}</script>`
      : '';

  const seoMeta = page
    ? [
        `<link rel="canonical" href="${escapeHtml(url)}">`,
        `<link rel="alternate" hreflang="en" href="${BASE_URL + pagePath('en', page)}">`,
        `<link rel="alternate" hreflang="zh-CN" href="${BASE_URL + pagePath('zh', page)}">`,
        `<link rel="alternate" hreflang="x-default" href="${BASE_URL + pagePath('en', page)}">`,
      ].join('\n  ')
    : '<meta name="robots" content="noindex">';

  const brandWordmark =
    lang === 'zh'
      ? '<img class="wm-dark" src="/assets/wordmark-zh-dark@2x.png?v=4" srcset="/assets/wordmark-zh-dark@2x.png?v=4 2x, /assets/wordmark-zh-dark@3x.png?v=4 3x" alt="映湾投屏" width="250" height="60"><img class="wm-light" src="/assets/wordmark-zh-light@2x.png?v=4" srcset="/assets/wordmark-zh-light@2x.png?v=4 2x, /assets/wordmark-zh-light@3x.png?v=4 3x" alt="映湾投屏" width="250" height="60">'
      : '<img class="wm-dark" src="/assets/wordmark-en-dark@2x.png?v=4" srcset="/assets/wordmark-en-dark@2x.png?v=4 2x, /assets/wordmark-en-dark@3x.png?v=4 3x" alt="CastBay" width="250" height="60"><img class="wm-light" src="/assets/wordmark-en-light@2x.png?v=4" srcset="/assets/wordmark-en-light@2x.png?v=4 2x, /assets/wordmark-en-light@3x.png?v=4 3x" alt="CastBay" width="250" height="60">';

  return renderTemplate(pageTemplate, {
    htmlLang: s.htmlLang,
    bilingualAttr: page ? '' : ' data-bilingual=""',
    title: escapeHtml(title),
    description: escapeHtml(description),
    seoMeta,
    ogLocale: s.ogLocale,
    ogLocaleAlt: strings[other].ogLocale,
    ogUrl: url ? `<meta property="og:url" content="${escapeHtml(url)}">` : '',
    rssTitle: lang === 'zh' ? '映湾投屏更新日志' : 'CastBay changelog',
    prefix: s.prefix,
    extraHead: [structuredData, extraHead].filter(Boolean).join('\n  '),
    brandWordmark,
    navLinks: nav
      .map(({ href, text }) => `<a href="${escapeHtml(href)}"${href === current ? ' aria-current="page"' : ''}>${escapeHtml(text)}</a>`)
      .join(''),
    downloadPath: pagePath(lang, 'download'),
    downloadLabel: s.download,
    themeTitle: s.themeTitle,
    themeToLight: s.themeToLight,
    themeToDark: s.themeToDark,
    otherLangPath: page ? pagePath(other, page) : strings[other].prefix,
    otherHtmlLang: strings[other].htmlLang,
    otherLang: other,
    otherLangLabel: strings[other].label,
    menuLabel: s.menu,
    body,
    copyright: lang === 'en' ? '<div>© 2026 CastBay · Weenas</div>' : '<div>© 2026 映湾投屏 · 映湾科技</div>',
    trademarks: s.trademarks,
    footerLinks: footerLinks
      .map(({ href, text, icon, ariaLabel }) =>
        icon
          ? `<a class="social-link" href="${escapeHtml(href)}" aria-label="${escapeHtml(ariaLabel)}" target="_blank" rel="noopener noreferrer">${icon}<span>${escapeHtml(text)}</span></a>`
          : `<a href="${escapeHtml(href)}">${escapeHtml(text)}</a>`,
      )
      .join(''),
  });
}

const TOC_SCRIPT = `<script>
  (() => {
    const links = [...document.querySelectorAll('.toc-side a')];
    const targets = links.map((a) => document.getElementById(decodeURIComponent(a.hash.slice(1))));
    const update = () => {
      let current = 0;
      targets.forEach((el, i) => { if (el && el.getBoundingClientRect().top < 160) current = i; });
      if (innerHeight + scrollY >= document.documentElement.scrollHeight - 4) current = links.length - 1;
      links.forEach((a, i) => (i === current ? a.setAttribute('aria-current', 'true') : a.removeAttribute('aria-current')));
    };
    addEventListener('scroll', update, { passive: true });
    update();
    document.querySelectorAll('.toc-inline a').forEach((a) =>
      a.addEventListener('click', () => a.closest('details').removeAttribute('open')));
  })();
</script>`;

function renderTocPage(docTemplate, { lang, entries, top, content }) {
  const label = lang === 'zh' ? '目录' : 'Contents';
  const items = entries.map((h) => `<li class="toc-${h.depth}"><a href="#${escapeHtml(h.slug)}">${escapeHtml(h.text)}</a></li>`).join('');
  return renderTemplate(docTemplate, {
    hasTocClass: entries.length > 0 ? ' has-toc' : '',
    tocSide: entries.length > 0 ? `<nav class="toc toc-side" aria-label="${label}"><div class="toc-title">${label}</div><ol>${items}</ol></nav>` : '',
    top,
    tocInline: entries.length > 0 ? `<details class="toc toc-inline"><summary>${label}</summary><ol>${items}</ol></details>` : '',
    content,
    tocScript: entries.length > 0 ? TOC_SCRIPT : '',
  });
}

function renderScreenshots(lang) {
  const zh = lang === 'zh';
  const shots = [
    { name: 'home', en: 'Home screen on a Sony BRAVIA, ready for a cast.', zh: 'Sony BRAVIA 上的主界面，随时等待投屏。' },
    { name: 'mirror', en: 'AirPlay screen mirroring from an iPhone on a Sony BRAVIA, with the playback stats overlay showing frame rate and network metrics.', zh: 'Sony BRAVIA 上来自 iPhone 的 AirPlay 屏幕镜像，开启了播放统计浮层，显示帧率和网络数据。' },
    { name: 'dlna', en: 'DLNA video playback and remote controls on a Sony BRAVIA. (Big Buck Bunny, Blender Foundation, CC BY 3.0.)', zh: 'Sony BRAVIA 上的 DLNA 视频播放与遥控器控制。（影片：Blender Foundation《Big Buck Bunny》，CC BY 3.0 授权。）' },
    { name: 'music', en: 'AirPlay and Xiaomi MiPlay music playback, with blurred cover art and synced lyrics. (“Code Monkey” by Jonathan Coulton, CC BY-NC.)', zh: 'AirPlay 与小米 MiPlay 音乐播放：模糊封面背景与同步歌词。（歌曲：Jonathan Coulton《Code Monkey》，CC BY-NC 授权。）' },
    { name: 'settings', en: 'Connection settings on a Sony BRAVIA, with Device Name, CastBay Desktop, DLNA and MiPlay options.', zh: 'Sony BRAVIA 上的连接设置，可配置设备名称、电脑投屏、DLNA 和 MiPlay 开关。' },
    { name: 'help', en: 'Help on the TV, for each way of casting.', zh: '电视上的帮助，每种投屏方式怎么用。' },
  ];
  return `<div class="shots">\n${shots
    .map((shot) => {
      const alt = escapeHtml(zh ? shot.zh : shot.en);
      return `  <figure>
    <a href="/assets/screens/${shot.name}-1920.webp">
      <img src="/assets/screens/${shot.name}-1280.webp" srcset="/assets/screens/${shot.name}-640.webp 640w, /assets/screens/${shot.name}-960.webp 960w, /assets/screens/${shot.name}-1280.webp 1280w" alt="${alt}" sizes="(max-width: 760px) 100vw, 560px" loading="lazy" decoding="async" width="1920" height="1080">
    </a>
    <figcaption>${alt}</figcaption>
  </figure>`;
    })
    .join('\n')}\n</div>`;
}

function renderCarAudio(lang) {
  const zh = lang === 'zh';
  const prefix = zh ? '/zh' : '';
  return `<section id="car-audio" class="alt" aria-labelledby="car-audio-title">
  <div class="wrap">
    <div class="section-head">
      <p class="eyebrow">${zh ? '车载音乐 · 不止于蓝牙' : 'In-car audio · Beyond Bluetooth'}</p>
      <h2 id="car-audio-title">${zh ? '为车载音乐增添 Wi-Fi 播放新选择' : 'More ways to enjoy your music'}</h2>
      <p>${zh
        ? '让兼容的 Android 车机通过 AirPlay 接收 iPhone 的音乐。无需更换车机，为熟悉的旅途增添一种无线播放方式。'
        : 'Let a compatible Android car display receive music from your iPhone over AirPlay. Add a Wi-Fi listening option without replacing your head unit.'}</p>
    </div>
    <div class="ways">
      <article class="card">
        <h3>${zh ? '通过 Wi-Fi 传输音乐' : 'Music over Wi-Fi'}</h3>
        <p>${zh
          ? '不依赖常规 iPhone 蓝牙音频连接的 SBC／AAC 有损传输路径。CastBay 支持接收 ALAC 无损编码音频；实际采用的格式取决于发送端和播放场景，并不保证音质一定优于蓝牙。'
          : 'An alternative to the SBC/AAC lossy audio path used by conventional iPhone Bluetooth connections. CastBay can receive ALAC lossless-encoded audio; the actual format depends on the sender and playback mode. Better sound than Bluetooth is not guaranteed.'}</p>
      </article>
      <article class="card">
        <h3>${zh ? '让音乐拥有自己的屏幕' : 'Give your music a screen'}</h3>
        <p>${zh
          ? '在支持的场景下显示歌曲信息、专辑封面及可选歌词。可用信息取决于音乐应用、内容来源和 CastBay 版本，歌词并非所有歌曲都可用。'
          : 'View track information, album artwork and optional lyrics where supported. Availability depends on the music app, content sources and CastBay version; lyrics are not available for every track.'}</p>
      </article>
    </div>
    <aside class="audio-note" aria-label="${zh ? '音质说明' : 'Audio quality note'}">
      <strong>${zh ? '支持无损格式，不等于端到端无损。' : 'Lossless format support is not an end-to-end lossless guarantee.'}</strong>
      <p>${zh
        ? '即使接收到 ALAC，音频此前仍可能经过有损编码或重采样。实际音质取决于音源、AirPlay 传输格式、CastBay 版本、Android 音频处理与输出链路，以及车载音响系统。'
        : 'Even an ALAC stream may contain audio that was previously lossily encoded or resampled. Sound quality depends on the source, AirPlay transport format, CastBay version, Android audio processing and output path, and the car’s sound system.'}</p>
    </aside>
    <div class="faq">
      <details>
        <summary>${zh ? '我的车机可以使用吗？' : 'Will it work with my car display?'}</summary>
        <p>${zh
          ? '需要支持安装第三方 APK 的兼容 Android 6.0 及以上车机。并非所有原厂车机都能安装，只有 Android Auto 或 CarPlay 功能也不代表可以运行 Android App。'
          : 'You need a compatible Android 6.0 or later head unit that permits third-party APK installation. Not all factory systems do; Android Auto or CarPlay support alone does not mean a system can run Android apps.'}</p>
        <p>${zh ? '安装前请查看' : 'Before installing, check the '}<a href="${prefix}/compatibility">${zh ? '设备兼容性列表' : 'device compatibility list'}</a>${zh ? '。' : '.'}</p>
      </details>
      <details>
        <summary>${zh ? '手机和车机如何连接？' : 'How do my phone and car display connect?'}</summary>
        <p>${zh
          ? '两者需要处于可互相发现和通信的同一 Wi-Fi 网络。热点方案是否可用取决于手机和车机，设备隔离可能阻止发现。音乐应用访问在线内容所需的互联网连接，也需要单独确认。'
          : 'Both devices need a shared Wi-Fi network that allows discovery and communication. Hotspot compatibility varies by phone and head unit; client isolation can block discovery. Separately check internet access if your music app needs online content.'}</p>
        <p>${zh ? '连接后，在 iPhone 的音频输出菜单中选择 CastBay。音乐播放无需开启屏幕镜像。' : 'Then choose CastBay in your iPhone’s audio output menu. Screen mirroring is not required for music playback.'}</p>
      </details>
      <details>
        <summary>${zh ? '这可以替代 CarPlay 吗？' : 'Does this replace CarPlay?'}</summary>
        <p>${zh
          ? '不可以。CastBay 在这里提供的是音乐接收能力，不提供 CarPlay 的导航、通话或车载系统集成。它也适合没有原生 CarPlay、但能够安装 Android App 的兼容设备。'
          : 'No. CastBay provides music reception, not CarPlay navigation, phone calls or vehicle-system integration. It is also an option for compatible devices that can install Android apps but lack native CarPlay.'}</p>
      </details>
    </div>
    <p class="car-safety">${zh ? '请在停车时完成安装、配对和设置；驾驶时不要操作屏幕。' : 'Install, pair and configure while parked. Do not operate the screen while driving.'}</p>
    <a class="btn btn-ghost" href="${prefix}/guide">${zh ? '查看安装与连接指南' : 'Installation & connection guide'}</a>
  </div>
</section>`;
}

function renderChangelogHtml(lang, androidReleases, desktopList, apks) {
  const zh = lang === 'zh';
  const downloadLabel = zh ? '下载' : 'Download';
  const prereleaseLabel = zh ? '（预发布版）' : ' (pre-release)';
  const releasePageLabel = zh ? '发布页' : 'Release page';

  const androidHtml = androidReleases
    .map((r) => {
      const apk = apks.get(r.version);
      const checksum = apk
        ? `<p class="checksum"><a href="${escapeHtml(apk.url)}">${downloadLabel} CastBay-${escapeHtml(r.version)}.apk</a>${apk.prerelease ? prereleaseLabel : ''} · SHA-256: <code>${apk.sha256}</code></p>`
        : '';
      return `<section class="release" id="v${escapeHtml(r.version)}">
  <h2>${escapeHtml(r.version)} <span class="release-date">${formatDate(lang, r.date)}</span></h2>
  ${r.html}
  ${checksum}
</section>`;
    })
    .join('\n');

  const desktopIntro = zh
    ? '映湾电脑端（CastBay for PC，适用于 Windows 和 Linux）的更新内容。程序里有新版本时，点"更新"即可安装；也可以在<a href="/zh/download">下载页</a>下载。'
    : 'What changed in CastBay for PC (Windows and Linux). When a new version is out, the Update button in the program installs it; the installers are on the <a href="/download">download page</a>.';

  const desktopHtml = `<section id="desktop">
  <h2>${zh ? '映湾电脑端（CastBay for PC）' : 'CastBay for PC'}</h2>
  <p>${desktopIntro}</p>
  ${desktopList
    .map(
      (r) => `<section class="release" id="desktop-v${escapeHtml(r.version)}">
    <h3>${escapeHtml(r.version)} <span class="release-date">${formatDate(lang, r.date)}</span></h3>
    ${r.html}
    <p class="checksum"><a href="https://github.com/weenas/castbay/releases/tag/desktop-v${escapeHtml(r.version)}">${releasePageLabel}</a></p>
  </section>`,
    )
    .join('\n')}
</section>`;

  return { androidHtml, desktopHtml };
}

function renderDevicesHtml(lang, stats) {
  const zh = lang === 'zh';
  const summary = stats?.summary || {};
  const models = Array.isArray(stats?.models) ? stats.models : [];
  const other = stats?.other || null;
  const threshold = summary.minThreshold ?? 3;
  const updatedDate = summary.updatedAt ? formatDate(lang, new Date(summary.updatedAt)) : formatDate(lang, new Date());

  const formatMirror = (maxMirror, maxScreen) => {
    if (maxMirror) return escapeHtml(maxMirror);
    if (maxScreen) return zh ? `${escapeHtml(maxScreen)}（屏幕）` : `${escapeHtml(maxScreen)} (screen)`;
    return '—';
  };
  const deviceTypeLabels = zh
    ? { tv: 'TV', box: '盒子', car: '车机', tablet: '平板', other: '其他' }
    : { tv: 'TV', box: 'Box', car: 'Car', tablet: 'Tablet', other: 'Other' };
  const formatDeviceType = (dt) => escapeHtml(deviceTypeLabels[dt] || deviceTypeLabels.other);
  const formatOtherTypes = (types) => {
    if (!Array.isArray(types) || !types.length) return '—';
    const mapped = [...new Set(types.map((t) => deviceTypeLabels[t] || deviceTypeLabels.other))];
    return escapeHtml(mapped.join(zh ? '、' : ', '));
  };
  const formatProtocols = (protocols) =>
    Array.isArray(protocols) && protocols.length ? escapeHtml(protocols.join(', ')) : '—';
  const formatCodec = (codec) => (codec ? escapeHtml(codec) : '—');
  const formatApp = (app) => (app ? escapeHtml(app) : '—');

  const testedRows = TESTED_DEVICES.map((d) => {
    const search = `${d.maker} ${d.model} ${d.android} ${d.maxMirror} ${d.status[lang]}`.toLowerCase();
    return `<tr data-device-row data-search="${escapeHtml(search)}">
      <td><strong>${escapeHtml(d.maker)}</strong> ${escapeHtml(d.model)}</td>
      <td>${escapeHtml(d.android)}</td>
      <td>${escapeHtml(d.maxMirror)}</td>
      <td>${escapeHtml(d.status[lang])}</td>
    </tr>`;
  }).join('\n');

  const modelRows = models.map((m) => {
    const androidText = Array.isArray(m.androidVersions) && m.androidVersions.length
      ? m.androidVersions.join(', ')
      : '—';
    const typeText = formatDeviceType(m.deviceType);
    const protocolsText = formatProtocols(m.protocols);
    const mirrorText = formatMirror(m.maxMirror, m.maxScreen);
    const codecText = formatCodec(m.maxCodec);
    const appText = formatApp(m.latestApp);
    const search = `${m.maker} ${m.model} ${typeText} ${protocolsText} ${mirrorText} ${codecText} ${androidText} ${appText}`.toLowerCase();
    return `<tr data-device-row data-search="${escapeHtml(search)}">
      <td><strong>${escapeHtml(m.maker)}</strong> ${escapeHtml(m.model)}</td>
      <td>${typeText}</td>
      <td>${Number(m.installs) > 0 ? Number(m.installs) : '—'}</td>
      <td>${protocolsText}</td>
      <td>${mirrorText}</td>
      <td>${codecText}</td>
      <td>${escapeHtml(androidText)}</td>
      <td>${appText}</td>
    </tr>`;
  }).join('\n');

  const otherRow = other && other.modelCount > 0
    ? `<tr class="devices-other-row" data-device-row data-search="${zh ? '其他 other' : 'other'}">
      <td>${zh ? `其他（${other.modelCount} 个小样本型号合并）` : `Other (${other.modelCount} models merged)`}</td>
      <td>${formatOtherTypes(other.deviceTypes)}</td>
      <td>${Number(other.installs) || 0}</td>
      <td>${formatProtocols(other.protocols)}</td>
      <td>${formatMirror(other.maxMirror, other.maxScreen)}</td>
      <td>${formatCodec(other.maxCodec)}</td>
      <td>—</td>
      <td>${formatApp(other.latestApp)}</td>
    </tr>`
    : '';

  return `<main class="wrap doc devices">
  <h1>${zh ? '支持设备列表' : 'Supported devices'}</h1>
  <p class="lead">${zh
    ? `结合官方实测与用户自愿开启的匿名使用统计、主动上传的诊断报告聚合生成，仅展示型号级汇总（装机数仅统计匿名统计；不含安装 ID、报告编号、IP 或设备名称）。`
    : `Combined from our direct tests, opted-in anonymous usage statistics, and uploaded diagnostics reports. Only model-level aggregates are shown (install counts come from usage statistics only; no installation IDs, report IDs, IPs, or device names).`}</p>

  <div class="devices-summary">
    <div class="devices-stat">
      <span class="devices-stat-label">${zh ? '统计总安装数' : 'Opted-in installs'}</span>
      <strong class="devices-stat-val">${Number(summary.totalInstalls) || 0}</strong>
    </div>
    <div class="devices-stat">
      <span class="devices-stat-label">${zh ? '已聚合诊断报告' : 'Diagnostic reports'}</span>
      <strong class="devices-stat-val">${Number(summary.totalReports) || 0}</strong>
    </div>
    <div class="devices-stat">
      <span class="devices-stat-label">${zh ? `单独展示型号（≥${threshold}）` : `Listed models (≥${threshold})`}</span>
      <strong class="devices-stat-val">${Number(summary.listedModels) || 0}</strong>
    </div>
    <div class="devices-stat">
      <span class="devices-stat-label">${zh ? `合并为“其他”（<${threshold}）` : `Merged in “Other” (<${threshold})`}</span>
      <strong class="devices-stat-val">${Number(summary.otherModels) || 0}</strong>
    </div>
    <div class="devices-stat">
      <span class="devices-stat-label">${zh ? '数据更新时间' : 'Last updated'}</span>
      <strong class="devices-stat-val">${escapeHtml(updatedDate)}</strong>
    </div>
  </div>

  <div class="devices-search-wrap">
    <label class="sr-only" for="device-search">${zh ? '搜索厂商、型号或 Android 版本' : 'Search maker, model or Android version'}</label>
    <input id="device-search" class="device-search" type="search" placeholder="${zh ? '搜索厂商、型号、Android 版本或分辨率（如 Sony、MIBOX4、2160p）…' : 'Search maker, model, Android version or resolution (e.g. Sony, MIBOX4, 2160p)…'}" autocomplete="off">
  </div>
  <p id="devices-empty" class="devices-empty" hidden>${zh ? '没有找到匹配的设备型号。' : 'No matching device models found.'}</p>

  <section>
    <h2>${zh ? '官方实测设备' : 'Tested by us'}</h2>
    <p>${zh
      ? '以下设备由开发团队直接测试验证；手机端、App 与媒体格式兼容性请查看 <a href="/zh/compatibility">兼容性说明</a>。'
      : 'Verified directly by the CastBay team. For phones, apps and media formats, see the <a href="/compatibility">compatibility guide</a>.'}</p>
    <div class="devices-table-wrap">
      <table>
        <thead>
          <tr>
            <th>${zh ? '厂商 / 型号' : 'Maker / Model'}</th>
            <th>Android</th>
            <th>${zh ? '最高镜像规格' : 'Max mirroring'}</th>
            <th>${zh ? '实测说明' : 'Notes'}</th>
          </tr>
        </thead>
        <tbody>
          ${testedRows}
        </tbody>
      </table>
    </div>
  </section>

  <section>
    <h2>${zh ? '统计与诊断日志聚合设备' : 'Community statistics & diagnostics (opt-in)'}</h2>
    <p>${zh
      ? `数据来自在“设置 → 通用”主动开启匿名统计的设备（保留最近 365 天）以及用户主动上传的诊断报告（保留最近 90 天）。装机数仅统计匿名统计；诊断报告仅补充型号覆盖、系统版本与解码器规格（纯日志型号装机数显示“—”）。样本少于 ${threshold} 的型号合并显示为“其他”。详见 <a href="/zh/privacy">隐私政策</a>。`
      : `Aggregated from opted-in anonymous usage statistics (365-day window) and uploaded diagnostics reports (90-day retention). Install counts come strictly from usage statistics; diagnostics reports only supplement model coverage, OS versions, and decoder capabilities (report-only models show “—” for installs). Models below ${threshold} samples are grouped under “Other”. See our <a href="/privacy">Privacy Policy</a>.`}</p>
    <div class="devices-table-wrap">
      <table>
        <thead>
          <tr>
            <th>${zh ? '厂商 / 型号' : 'Maker / Model'}</th>
            <th>${zh ? '设备类型' : 'Type'}</th>
            <th>${zh ? '装机数' : 'Installs'}</th>
            <th>${zh ? '支持协议' : 'Protocols'}</th>
            <th>${zh ? '最高镜像规格' : 'Max mirroring'}</th>
            <th>${zh ? '最高镜像编码' : 'Max codec'}</th>
            <th>${zh ? 'Android 版本' : 'Android'}</th>
            <th>${zh ? '最近活跃版本' : 'Latest version'}</th>
          </tr>
        </thead>
        <tbody>
          ${modelRows}
          ${otherRow}
        </tbody>
      </table>
    </div>
    <div class="devices-optin">
      <p>${zh
        ? '<strong>你的设备不在列表里？</strong>在 CastBay 设置 → 通用中开启「匿名使用统计」，你的设备型号就会自动出现在这个列表里，帮助其他用户确认兼容性。只统计型号和投屏成功率，不收集任何个人信息，可随时关闭。'
        : "<strong>Don't see your device?</strong> Turn on anonymous usage statistics in CastBay Settings → General, and your device model will appear here automatically, helping others check compatibility. Only the model and casting success rate are counted — no personal data, and you can turn it off anytime."}</p>
    </div>
  </section>

  <script>
  (function () {
    var input = document.getElementById('device-search');
    var empty = document.getElementById('devices-empty');
    if (!input) return;
    var rows = Array.prototype.slice.call(document.querySelectorAll('[data-device-row]'));
    input.addEventListener('input', function () {
      var q = input.value.trim().toLowerCase();
      var visible = 0;
      for (var i = 0; i < rows.length; i++) {
        var text = rows[i].getAttribute('data-search') || '';
        var match = !q || text.indexOf(q) !== -1;
        rows[i].hidden = !match;
        if (match) visible++;
      }
      if (empty) empty.hidden = visible > 0;
    });
  })();
  </script>
</main>`;
}

function renderVoicesHtml(lang) {
  const zh = lang === 'zh';
  const groups = [
    { platform: 'Threads', heading: 'Threads' },
    { platform: 'X', heading: 'X' },
    { platform: 'ZNDS', heading: 'ZNDS · 智能电视网' },
    { platform: 'GitHub', heading: 'GitHub' },
  ];
  const dateStr = (iso) => formatDate(lang, new Date(`${iso}T00:00:00Z`));
  const viewOriginal = zh ? '查看原文 ↗' : 'View original ↗';

  const sections = groups
    .map(({ platform, heading }) => {
      const cards = voices
        .filter((v) => v.platform === platform)
        .map((v) => {
          const avatar = v.avatar
            ? `<img class="avatar" src="${escapeHtml(v.avatar)}" alt="" width="44" height="44" loading="lazy">`
            : `<span class="avatar avatar-initial" aria-hidden="true">${escapeHtml(v.name.trim().charAt(0))}</span>`;
          const handle = v.handle ? `<span class="voice-handle"> ${escapeHtml(v.handle)}</span>` : '';
          const meta = `${dateStr(v.date)}${v.device ? ` · ${escapeHtml(v.device)}` : ''}`;
          const context = v.context ? `<p class="voice-context">${escapeHtml(v.context)}</p>` : '';
          return `<article class="voice-card">
        <header>
          ${avatar}
          <div>
            <div class="voice-name">${escapeHtml(v.name)}${handle}</div>
            <div class="voice-meta">${meta}</div>
          </div>
        </header>
        <blockquote>${escapeHtml(v.quote)}</blockquote>
        ${context}
        <p class="voice-source"><a href="${escapeHtml(v.url)}">${viewOriginal}</a></p>
      </article>`;
        })
        .join('\n');
      return `<section><h2>${escapeHtml(heading)}</h2><div class="voice-grid">${cards}</div></section>`;
    })
    .join('\n');

  const cta = zh
    ? `<section class="voice-cta">
    <h2>你也来试试</h2>
    <p>免费开源，没有广告。几分钟装到电视上，不用 root——用得顺手的话，也欢迎替映湾投屏说句话。</p>
    <p class="actions"><a class="btn btn-primary" href="/zh/download">下载映湾投屏</a></p>
  </section>`
    : `<section class="voice-cta">
    <h2>Try it yourself</h2>
    <p>Free, open source, no ads. Install it on a TV in a few minutes, no root needed — and if it works for you, share a word about it.</p>
    <p class="actions"><a class="btn btn-primary" href="/download">Download CastBay</a></p>
  </section>`;

  return `<main class="wrap doc voices">
  <h1>${zh ? '用户评价' : 'User reviews'}</h1>
  <p class="lead">${zh
    ? '用映湾投屏的人的真实评价——有推荐，也有确认问题已修好的反馈。每条都链到原帖或原评论，可以自己点进去核对。'
    : 'Real words from people using CastBay — recommendations, and confirmations that a fix works. Every card links to the original post or comment, so you can check it yourself.'}</p>
  ${sections}
  ${cta}
</main>`;
}

function renderRss(lang, androidReleases) {
  const channel =
    lang === 'zh'
      ? { title: '映湾投屏更新日志', description: '映湾投屏（安卓大屏上的 AirPlay 和 DLNA 接收器）每个版本的更新内容。', language: 'zh-CN' }
      : { title: 'CastBay changelog', description: "What's new in each version of CastBay, the AirPlay and DLNA receiver for Android TVs, car displays and tablets.", language: 'en' };
  const page = BASE_URL + pagePath(lang, 'changelog');
  const items = androidReleases
    .map((entry) => {
      const link = `${page}#v${entry.version}`;
      const title = `${lang === 'zh' ? '映湾投屏' : 'CastBay'} ${entry.version}`;
      return `    <item>
      <title>${escapeXml(title)}</title>
      <link>${escapeXml(link)}</link>
      <guid isPermaLink="true">${escapeXml(link)}</guid>
      <pubDate>${entry.date.toUTCString()}</pubDate>
      <content:encoded><![CDATA[${entry.html}]]></content:encoded>
    </item>`;
    })
    .join('\n');

  return `<?xml version="1.0" encoding="UTF-8"?>
<rss version="2.0" xmlns:content="http://purl.org/rss/1.0/modules/content/">
  <channel>
    <title>${escapeXml(channel.title)}</title>
    <description>${escapeXml(channel.description)}</description>
    <link>${BASE_URL}</link>
    <language>${channel.language}</language>
${items}
  </channel>
</rss>
`;
}

function renderSitemap(latestAndroid, latestDesktop) {
  const git = (...args) => {
    try {
      return execFileSync('git', args, { cwd: ROOT, encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'], timeout: 60_000 }).trim();
    } catch {
      return '';
    }
  };
  if (git('rev-parse', '--is-shallow-repository') === 'true') {
    git('fetch', '--quiet', '--unshallow', '--filter=blob:none');
  }
  const fullHistory = git('rev-parse', '--is-shallow-repository') === 'false';

  const sourceDate = (lang, page) => {
    if (!fullHistory) return '';
    const dir = lang === 'en' ? 'src/pages/' : `src/pages/${lang}/`;
    const candidates = [`.md`, `.html`].map((ext) => dir + page + ext);
    if (page === 'voices') candidates.push('src/voices.mjs');
    if (page === 'devices') candidates.push('src/device-stats.mjs', 'src/data/device-stats.fallback.json');
    if (page === 'changelog') candidates.push(`src/content/releases/${lang}`);
    const file = candidates.find((f) => existsSync(new URL(f, ROOT)));
    return file ? git('log', '-1', '--format=%cs', '--', file) : '';
  };

  const day = (date) => date.toISOString().slice(0, 10);
  const newest = (...dates) => dates.filter(Boolean).sort().at(-1) ?? '';
  const released = newest(latestAndroid ? day(latestAndroid.date) : '', latestDesktop ? day(latestDesktop.date) : '');
  const showsReleases = new Set(['index', 'download', 'changelog']);

  const urls = PAGES.flatMap((page) =>
    ['en', 'zh'].map((lang) => {
      const lastmod = newest(sourceDate(lang, page), showsReleases.has(page) ? released : '');
      return [
        '  <url>',
        `    <loc>${BASE_URL}${pagePath(lang, page)}</loc>`,
        ...(lastmod ? [`    <lastmod>${lastmod}</lastmod>`] : []),
        `    <xhtml:link rel="alternate" hreflang="en" href="${BASE_URL}${pagePath('en', page)}"/>`,
        `    <xhtml:link rel="alternate" hreflang="zh-CN" href="${BASE_URL}${pagePath('zh', page)}"/>`,
        `    <xhtml:link rel="alternate" hreflang="x-default" href="${BASE_URL}${pagePath('en', page)}"/>`,
        '  </url>',
      ].join('\n');
    }),
  );

  return [
    '<?xml version="1.0" encoding="UTF-8"?>',
    '<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9" xmlns:xhtml="http://www.w3.org/1999/xhtml">',
    ...urls,
    '</urlset>',
    '',
  ].join('\n');
}

async function writeDist(relPath, content) {
  const out = new URL(relPath, DIST);
  await mkdir(new URL('.', out), { recursive: true });
  await writeFile(out, content, 'utf8');
}

async function main() {
  const t0 = Date.now();
  await rm(DIST, { recursive: true, force: true });
  await mkdir(DIST, { recursive: true });
  await cp(PUBLIC, DIST, { recursive: true });

  const [pageTemplate, docTemplate] = await Promise.all([
    readFile(new URL('page.html', TEMPLATES_DIR), 'utf8'),
    readFile(new URL('doc.html', TEMPLATES_DIR), 'utf8'),
  ]);

  const [enReleases, zhReleases, enDesktop, zhDesktop, apks, deviceStats] = await Promise.all([
    loadReleases(RELEASES_DIR, 'en'),
    loadReleases(RELEASES_DIR, 'zh'),
    loadReleases(DESKTOP_DIR, 'en'),
    loadReleases(DESKTOP_DIR, 'zh'),
    releaseApks(),
    loadDeviceStats(console),
  ]);

  const releasesByLang = { en: enReleases, zh: zhReleases };
  const desktopByLang = { en: enDesktop, zh: zhDesktop };

  // 1. Markdown & HTML pages from src/pages/
  for (const lang of ['en', 'zh']) {
    const dir = lang === 'en' ? PAGES_DIR : new URL('zh/', PAGES_DIR);
    const prefix = lang === 'en' ? '' : 'zh/';
    for (const file of await readdir(dir)) {
      if (file.endsWith('.md')) {
        const raw = await readFile(new URL(file, dir), 'utf8');
        const { data, body } = parseFrontmatter(raw);
        const { html, headings } = renderMarkdown(body);
        let extraHead = '';
        if (data.faq) {
          const questions = [...html.matchAll(/<h3[^>]*>(.*?)<\/h3>([\s\S]*?)(?=<h[23]|$)/g)].map(([, q, a]) => ({
            '@type': 'Question',
            name: stripTags(q).replace(/\s+/g, ' ').trim(),
            acceptedAnswer: { '@type': 'Answer', text: stripTags(a).replace(/\s+/g, ' ').trim() },
          }));
          extraHead = `<script type="application/ld+json">${JSON.stringify({ '@context': 'https://schema.org', '@type': 'FAQPage', mainEntity: questions }, null, 2)}</script>`;
        }
        const entries = data.toc ? headings.filter((h) => h.depth === 2 || h.depth === 3) : [];
        const docHtml = renderTocPage(docTemplate, {
          lang,
          entries,
          top: `<h1>${escapeHtml(data.heading)}</h1>\n<p class="date">${data.intro}</p>`,
          content: html,
        });
        const fullHtml = renderPage(pageTemplate, {
          lang,
          page: data.page,
          title: data.title,
          description: data.description,
          extraHead,
          body: docHtml,
        });
        await writeDist(`${prefix}${file.replace(/\.md$/, '.html')}`, fullHtml);
      } else if (file.endsWith('.html')) {
        const raw = await readFile(new URL(file, dir), 'utf8');
        const { data, body } = parseFrontmatter(raw);
        const [latestAndroid] = releasesByLang[lang];
        const [latestDesktop] = desktopByLang[lang];
        const renderedBody = renderTemplate(body, {
          APK_URL,
          CERT_SHA256,
          LATEST_VERSION: latestAndroid.version,
          LATEST_DATE: formatDate(lang, latestAndroid.date),
          ANDROID_VERSION: latestAndroid.version,
          ANDROID_DATE: formatDate(lang, latestAndroid.date),
          DESKTOP_VERSION: latestDesktop.version,
          DESKTOP_DATE: formatDate(lang, latestDesktop.date),
          CAR_AUDIO: renderCarAudio(lang),
          SCREENSHOTS: renderScreenshots(lang),
        });
        const fullHtml = renderPage(pageTemplate, {
          lang,
          page: data.page,
          title: data.title,
          description: data.description,
          body: renderedBody,
        });
        await writeDist(`${prefix}${file}`, fullHtml);
      }
    }
  }

  // 2. Changelog & Voices & RSS
  for (const lang of ['en', 'zh']) {
    const prefix = lang === 'en' ? '' : 'zh/';
    const zh = lang === 'zh';
    const androidList = releasesByLang[lang];
    const desktopList = desktopByLang[lang];
    const entries = [
      { depth: 2, slug: 'android', text: zh ? '映湾投屏' : 'CastBay' },
      ...androidList.map((r) => ({ depth: 2, slug: `v${r.version}`, text: r.version })),
      { depth: 2, slug: 'desktop', text: zh ? '映湾电脑端' : 'CastBay for PC' },
      ...desktopList.map((r) => ({ depth: 3, slug: `desktop-v${r.version}`, text: r.version })),
    ];
    const { androidHtml, desktopHtml } = renderChangelogHtml(lang, androidList, desktopList, apks);
    const top = zh
      ? `<h1>更新日志</h1>
    <p class="date">每个版本更新了什么。最新版可以直接下载 <a href="/apk">CastBay.apk</a>，其他版本在<a href="https://github.com/weenas/castbay/releases">发布页</a>。可以通过 <a href="/zh/changelog.xml">RSS</a> 订阅新版本。</p>
    <details class="verify">
      <summary>校验下载的安装包</summary>
      <p>下面每个版本都列出了 APK 的 SHA-256 校验值，可以和下载的文件对比：Mac 或 Linux 上运行 <code>shasum -a 256 CastBay-1.9.0.apk</code>，Windows 上运行 <code>certutil -hashfile CastBay-1.9.0.apk SHA256</code>。（最新版的 <code>CastBay.apk</code> 和带版本号的那个文件完全相同。）</p>
      <p>所有版本都用同一个证书签名（CN=CastBay, O=weenas），证书的 SHA-256 指纹是 <code>${CERT_SHA256}</code>，可以用 Android SDK 里的 <code>apksigner verify --print-certs</code> 查看。安卓也不允许用其他证书签名的安装包覆盖更新映湾投屏。</p>
      <p>如果想退回旧版本，需要先卸载映湾投屏（安卓不允许用旧版本覆盖安装新版本），再安装旧版本，设置也会随之清除。</p>
    </details>`
      : `<h1>Changelog</h1>
    <p class="date">What changed in each version. Download the latest from <a href="/apk">CastBay.apk</a>, or any version from the <a href="https://github.com/weenas/castbay/releases">releases page</a>. Follow new versions with <a href="/changelog.xml">RSS</a>.</p>
    <details class="verify">
      <summary>Verify your download</summary>
      <p>Each version below lists its APK's SHA-256. Compare it with the file you downloaded: <code>shasum -a 256 CastBay-1.9.0.apk</code> on a Mac or Linux, <code>certutil -hashfile CastBay-1.9.0.apk SHA256</code> on Windows. (<code>CastBay.apk</code>, the latest version, is the same file as its numbered one.)</p>
      <p>Every release is signed with the same certificate (CN=CastBay, O=weenas), whose SHA-256 fingerprint is <code>${CERT_SHA256}</code>. <code>apksigner verify --print-certs</code>, from the Android SDK, shows it. Android also refuses to update CastBay with an APK signed by any other.</p>
      <p>To go back to an older version, uninstall CastBay first (Android won't install an older version over a newer one), then install it. Your settings are cleared with it.</p>
    </details>`;

    const changelogDoc = renderTocPage(docTemplate, {
      lang,
      entries,
      top,
      content: `<h2 id="android">${zh ? '映湾投屏' : 'CastBay'}</h2>\n${androidHtml}\n${desktopHtml}`,
    });
    await writeDist(
      `${prefix}changelog.html`,
      renderPage(pageTemplate, {
        lang,
        page: 'changelog',
        title: zh ? '更新日志 – 映湾投屏' : 'Changelog – CastBay',
        description: zh ? '映湾投屏每个版本的更新内容。' : "What's new in each version of CastBay.",
        body: changelogDoc,
      }),
    );

    await writeDist(
      `${prefix}voices.html`,
      renderPage(pageTemplate, {
        lang,
        page: 'voices',
        title: zh ? '用户评价 · 映湾投屏' : 'User reviews · CastBay',
        description: zh
          ? '映湾投屏用户的真实评价：Threads、X 与 ZNDS 上的推荐，以及 GitHub 上确认问题已修好的反馈。每条都链到原帖或原评论。'
          : 'Real words from CastBay users: recommendations on Threads, X and ZNDS, and confirmations on GitHub that a fix works. Every card links to the original post or comment.',
        body: renderVoicesHtml(lang),
      }),
    );

    await writeDist(
      `${prefix}devices.html`,
      renderPage(pageTemplate, {
        lang,
        page: 'devices',
        title: zh ? '支持设备列表 – 映湾投屏' : 'Supported devices – CastBay',
        description: zh
          ? '映湾投屏官方实测与匿名统计聚合的 Android TV、电视盒子和车机支持设备列表，支持按型号搜索。'
          : 'Searchable list of Android TVs, TV boxes and car displays supported by CastBay, combining direct tests and opted-in anonymous usage statistics.',
        body: renderDevicesHtml(lang, deviceStats),
      }),
    );

    await writeDist(`${prefix}changelog.xml`, renderRss(lang, androidList));
  }

  // 3. Sitemap
  await writeDist('sitemap.xml', renderSitemap(enReleases[0], enDesktop[0]));

  // 4. Release binaries & redirects
  if (!process.env.SKIP_DOWNLOADS) {
    await buildLatestApk({ dir: DIST, logger: console });
    await buildLatestDesktop({ dir: DIST, logger: console });
  }

  console.log(`[build] Complete in ${((Date.now() - t0) / 1000).toFixed(2)}s`);
}

if (import.meta.url === pathToFileURL(process.argv[1]).href) {
  await main();
}
