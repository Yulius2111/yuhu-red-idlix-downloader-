// Pustaka lokal: membaca nama file/folder video lalu mengelompokkannya per film / serial.
// Parser ini dipindah dari proyek LibraryVideo (lebih tahan banting: tag grup, nama situs, S01E02, 1x02, "Season 1 Episode 2", folder Season N).
const JUNK = /^(480p|540p|576p|720p|1080[pi]|1440p|2160p|4k|uhd|fhd|bluray|blu-ray|brrip|bdrip|bdremux|remux|web-?dl|web-?rip|web|hdrip|dvdrip|dvdscr|hdtv|hdcam|camrip|cam|hdts|telesync|x264|x265|h264|h265|hevc|avc|av1|xvid|divx|10bit|8bit|hdr|hdr10|dv|aac|aac2|ac3|eac3|dd5|ddp5|dd|ddp|dts|truehd|atmos|flac|mp3|5\.1|7\.1|nf|amzn|dsnp|hmax|repack|proper|extended|uncut|unrated|remastered|imax|multi|dual|dubbed|subbed|softsub|hardsub|subindo|indosub|sub|yify|yts|rarbg|pahe|psa)$/i;
const VIDEO_EXT = /\.(mkv|mp4|avi|mov|wmv|flv|webm|m4v|ts|m2ts|mpe?g|3gp|vob|ogv|rmvb)$/i;
const SEASON_DIR = /^(season|musim|s)\s*\d+$/i;
const dirOf = (path) => path.slice(0, Math.max(path.lastIndexOf('/'), 0));
const parsePath = (path) => {
    const parts = path.split('/');
    const file = parts.pop();
    const s = file.replace(VIDEO_EXT, '')
        .replace(/^\s*(\[[^\]]*\]|\([^)]*\))\s*/, '')
        .replace(/^(www\.)?[\w-]+\.(com|net|org|id|me|to|cc|xyz)\s*[-_ ]+/i, '')
        .replace(/_/g, ' ')
        .replace(/\.(?!\d\b)|(?<!\b\d)\./g, ' ')
        .replace(/['’]/g, '');
    let season = null;
    let ep = null;
    let cut = s.length;
    const pats = [
        /\bS(\d{1,2})\s*[ .-]?\s*E(\d{1,4})/i,
        /\b(\d{1,2})x(\d{2,3})\b/,
        /\bSeason\s*(\d{1,2}).*?\bEp(?:isode|s)?\s*(\d{1,4})/i,
        /\b(?:Episode|Eps?|E)\s*(\d{1,4})\b/i,
        /\s-\s(\d{1,4})(?:v\d)?(?=\s*$|\s*[[(])/,
    ];
    for (let i = 0; i < pats.length; i++) {
        const m = s.match(pats[i]);
        if (m) {
            season = i < 3 ? +m[1] : 1;
            ep = +(i < 3 ? m[2] : m[1]);
            cut = m.index ?? s.length;
            break;
        }
    }
    const folderS = parts.join('/').match(/(?:Season|Musim|\bS)\s*(\d{1,2})(?!\d)/i);
    if (folderS) {
        const lead = s.match(/^\s*(\d{1,3})\b/);
        if (ep === null && lead) {
            ep = +lead[1];
            season = +folderS[1];
            cut = 0;
        }
        else if (ep !== null && season === 1) {
            season = +folderS[1];
        }
    }
    let head = s.slice(0, cut);
    let year = null;
    const years = [...head.matchAll(/\b(19\d\d|20\d\d)\b/g)].filter((y) => (y.index ?? 0) > 0);
    if (years.length) {
        const y = years[years.length - 1];
        year = y[1];
        head = head.slice(0, y.index);
    }
    const words = head.replace(/[[({][^\])}]*[\])}]?/g, ' ').split(/\s+/).filter(Boolean);
    const j = words.findIndex((w, i) => i > 0 && (JUNK.test(w.split('-')[0]) || JUNK.test(w)));
    let title = (j > 0 ? words.slice(0, j) : words).join(' ').replace(/[\s\-–:]+$/, '').trim();
    if (!title || (/^\d{1,3}$/.test(title) && ep !== null)) {
        const folder = parts.reverse().find((p) => p && !SEASON_DIR.test(p) && !/^(movies?|videos?|download|downloads|film|films|series|tv|dcim|sdcard|storage|emulated|0)$/i.test(p));
        if (folder)
            title = parsePath(folder).title;
    }
    return { title: title || file.replace(VIDEO_EXT, ''), year, season, ep };
};
const normalize = (text) => text.toLowerCase().replace(/['’]/g, '').replace(/[^\p{L}\p{N}]+/gu, '');
const parseFile = (file) => {
    const p = parsePath(file.path);
    const isSeries = p.ep !== null;
    return {
        file: { ...file, season: isSeries ? (p.season ?? 1) : null, episode: p.ep, dir: dirOf(file.path) },
        title: p.title,
        year: p.year,
        kind: isSeries ? 'series' : 'movie',
    };
};
const groupFiles = (files) => {
    const map = new Map();
    for (const file of files) {
        const parsed = parseFile(file);
        const key = (parsed.kind === 'series' ? 'tv:' : 'mv:') + normalize(parsed.title) + (parsed.kind === 'movie' ? (parsed.year ?? '') : '');
        const existing = map.get(key);
        if (existing) {
            existing.files.push(parsed.file);
            if (!existing.year && parsed.year)
                existing.year = parsed.year;
        }
        else {
            map.set(key, { key, kind: parsed.kind, title: parsed.title, year: parsed.year, files: [parsed.file] });
        }
    }
    const entries = Array.from(map.values());
    for (const entry of entries) {
        entry.files.sort((a, b) => ((a.season ?? 0) - (b.season ?? 0)) || ((a.episode ?? 0) - (b.episode ?? 0)) || a.name.localeCompare(b.name));
    }
    return entries;
};
// Penyimpanan lokal pustaka: daftar file hasil scan, cover/metadata (sekali cari lalu disimpan), progres tonton, dan pengaturan kontrol.
const FILES_KEY = 'v3OfflineFiles';
const META_KEY = 'v3OfflineMeta2';
const SIG_KEY = 'v3OfflineMetaSig';
const PROG_KEY = 'v3OfflineProg';
const CFG_KEY = 'v3OfflineCfg';
const PROG_EVENT = 'v3offlineprog';
const read = (key, fallback) => {
    try {
        const raw = localStorage.getItem(key);
        return raw ? JSON.parse(raw) : fallback;
    }
    catch (_) {
        return fallback;
    }
};
const write = (key, value) => {
    try {
        localStorage.setItem(key, JSON.stringify(value));
    }
    catch (_) {
        return;
    }
};
const loadCachedFiles = () => read(FILES_KEY, []);
const saveCachedFiles = (files) => write(FILES_KEY, files);
const DEFAULT_CFG = { minMin: 20, minMb: 200 };
const readCfg = () => {
    const saved = read(CFG_KEY, {});
    return {
        minMin: Number.isFinite(saved.minMin) && saved.minMin >= 0 ? saved.minMin : DEFAULT_CFG.minMin,
        minMb: Number.isFinite(saved.minMb) && saved.minMb >= 0 ? saved.minMb : DEFAULT_CFG.minMb,
    };
};
const saveCfg = (cfg) => write(CFG_KEY, cfg);
// Durasi 0 / kosong = tidak diketahui; file seperti itu hanya dinilai dari ukurannya agar tidak salah sembunyi.
const passesCfg = (file, cfg) => {
    if (file.size < cfg.minMb * 1048576)
        return false;
    if (file.dur && file.dur > 0 && file.dur < cfg.minMin * 60000)
        return false;
    return true;
};
const RETRY_MS = 3 * 24 * 3600 * 1000;
let metas = read(META_KEY, {});
const cachedMeta = (key) => metas[key];
const clearMetas = () => {
    metas = {};
    write(META_KEY, metas);
};
// Kalau set add-on berubah, hasil "tidak ketemu" dicoba ulang (yang sudah ketemu tetap dipakai).
const syncAddonSignature = (addons) => {
    const sig = addons.map((a) => a.transportUrl).sort().join('|');
    let old = '';
    try {
        old = localStorage.getItem(SIG_KEY) || '';
    }
    catch (_) { /* abaikan */ }
    if (sig === old)
        return;
    try {
        localStorage.setItem(SIG_KEY, sig);
    }
    catch (_) { /* abaikan */ }
    const kept = {};
    for (const [key, value] of Object.entries(metas))
        if (value.id !== null)
            kept[key] = value;
    metas = kept;
    write(META_KEY, metas);
};
const json = async (url) => {
    const ctl = new AbortController();
    const timer = setTimeout(() => ctl.abort(), 12000);
    try {
        const res = await fetch(url, { signal: ctl.signal });
        if (!res.ok)
            throw new Error(String(res.status));
        return await res.json();
    }
    finally {
        clearTimeout(timer);
    }
};
const baseOf = (addon) => addon.transportUrl.replace(/\/manifest\.json.*$/, '');
const canSearch = (c) => (c.extra || []).some((e) => e.name === 'search') || (c.extraSupported || []).includes('search');
const needsExtra = (c) => (c.extra || []).some((e) => e.isRequired) || (c.extraRequired || []).length > 0;
const score = (a, b) => {
    const grams = (t) => {
        const n = normalize(t);
        return new Set(Array.from(n).slice(1).map((c, i) => n[i] + c));
    };
    const x = grams(a);
    const y = grams(b);
    let n = 0;
    x.forEach((v) => { if (y.has(v))
        n++; });
    return (2 * n) / (x.size + y.size || 1);
};
const rank = (entry, m) => score(entry.title, m.name || '') + (entry.year && String(m.releaseInfo || m.year || '').startsWith(entry.year) ? 0.25 : 0);
// Katalog tanpa pencarian (mis. katalog Netflix): unduh 3 halaman sekali per sesi lalu cocokkan di HP.
const catalogCache = new Map();
const catalogIndex = (addon, type) => {
    const cacheKey = addon.transportUrl + type;
    let hit = catalogCache.get(cacheKey);
    if (!hit) {
        const cats = (addon.manifest?.catalogs || []).filter((c) => c.type === type && !canSearch(c) && !needsExtra(c));
        hit = Promise.all(cats.map(async (c) => {
            let all = [];
            for (let page = 0; page < 3; page++) {
                const skip = all.length ? `/skip=${all.length}` : '';
                const res = await json(`${baseOf(addon)}/catalog/${type}/${encodeURIComponent(c.id)}${skip}.json`).catch(() => ({}));
                const list = res.metas || [];
                all = all.concat(list);
                if (list.length < 20)
                    break;
            }
            return all;
        })).then((x) => x.flat());
        catalogCache.set(cacheKey, hit);
    }
    return hit;
};
const FALLBACK = { transportUrl: 'https://v3-cinemeta.strem.io/manifest.json', manifest: { catalogs: [{ type: 'movie', id: 'top', extra: [{ name: 'search' }] }, { type: 'series', id: 'top', extra: [{ name: 'search' }] }] } };
const lookupMeta = async (entry, installed) => {
    const known = metas[entry.key];
    if (known && (known.id !== null || Date.now() - known.at < RETRY_MS))
        return known;
    const type = entry.kind === 'series' ? 'series' : 'movie';
    const addons = installed.length ? installed : [FALLBACK];
    let best = null;
    let bestScore = 0.6;
    let failed = false;
    for (const addon of addons) {
        const cats = (addon.manifest?.catalogs || []).filter((c) => c.type === type);
        if (!cats.length)
            continue;
        let list = [];
        try {
            list = await catalogIndex(addon, type);
        }
        catch (_) {
            failed = true;
        }
        for (const c of cats.filter(canSearch)) {
            try {
                const res = await json(`${baseOf(addon)}/catalog/${type}/${encodeURIComponent(c.id)}/search=${encodeURIComponent(entry.title)}.json`);
                list = list.concat(res.metas || []);
            }
            catch (_) {
                failed = true;
            }
        }
        for (const m of list) {
            const s = rank(entry, m);
            if (s > bestScore) {
                best = m;
                bestScore = s;
            }
        }
        if (best && bestScore >= 1)
            break;
    }
    // Semua add-on gagal dijangkau (offline): jangan simpan sebagai "tidak ketemu".
    if (!best && failed)
        return { id: null, at: 0 };
    const result = best
        ? { id: best.id, name: best.name, poster: best.poster || null, year: String(best.releaseInfo || best.year || '') || null, at: Date.now() }
        : { id: null, at: Date.now() };
    metas = { ...metas, [entry.key]: result };
    write(META_KEY, metas);
    return result;
};
const readProgress = () => read(PROG_KEY, {});
const setProgress = (path, patch) => {
    const all = readProgress();
    all[path] = { ...all[path], ...patch };
    write(PROG_KEY, all);
    window.dispatchEvent(new Event(PROG_EVENT));
};
const PROGRESS_EVENT = PROG_EVENT;
const progressRatio = (p) => (p && p.dur && p.dur > 0 && p.pos ? Math.min(1, Math.max(0, p.pos / p.dur)) : 0);
// Putar file lokal lewat player yang sudah ada (NativeBridge.play dengan URL loopback).
const playFile = (file, title, art) => {
    const native = window.StremioNative;
    if (!native)
        return false;
    const prog = readProgress()[file.path];
    const resume = prog && prog.dur && prog.pos && prog.pos > 15000 && prog.pos < prog.dur - 60000 ? prog.pos : 0;
    const previous = window.__stremioNative;
    const mine = {
        event: (e) => {
            try {
                if (e && (e.type === 'time' || e.type === 'closed'))
                    setProgress(file.path, { pos: e.time, dur: e.duration, at: Date.now() });
            }
            catch (_) { /* abaikan */ }
            if (e && (e.type === 'closed' || e.type === 'error') && window.__stremioNative === mine) {
                window.__stremioNative = previous;
            }
            try {
                previous?.event?.(e);
            }
            catch (_) { /* abaikan */ }
        },
    };
    window.__stremioNative = mine;
    setProgress(file.path, { at: Date.now() });
    native.play(JSON.stringify({
        url: `${window.location.origin}/localfile?p=${encodeURIComponent(file.path)}`,
        title,
        background: art?.background || '',
        logo: art?.logo || '',
        startMs: resume,
    }));
    return true;
};
const hasMetaResource = (addon, type, id) => {
    const m = addon.manifest || {};
    const res = (m.resources || []).find((r) => r === 'meta' || r?.name === 'meta');
    if (!res)
        return false;
    const types = (typeof res === 'object' && res.types) || m.types || [];
    if (types.length && !types.includes(type))
        return false;
    const prefixes = (typeof res === 'object' && res.idPrefixes) || m.idPrefixes || [];
    return !prefixes.length || prefixes.some((p) => id.startsWith(p));
};
const toFull = (m) => {
    const yt = m.trailerStreams?.[0]?.ytId || m.trailers?.find((t) => t?.source)?.source || null;
    const imdbId = m.imdb_id || (String(m.id || '').startsWith('tt') ? m.id : null);
    return {
        id: m.id,
        name: m.name || '',
        background: m.background || null,
        logo: m.logo || null,
        poster: m.poster || null,
        description: m.description || '',
        runtime: m.runtime || '',
        imdbRating: m.imdbRating || '',
        imdbId,
        releaseInfo: String(m.releaseInfo || m.year || ''),
        genres: m.genres || (m.links || []).filter((l) => l.category === 'Genres').map((l) => l.name) || [],
        cast: m.cast || (m.links || []).filter((l) => l.category === 'Cast').map((l) => l.name) || [],
        trailer: yt ? `https://www.youtube.com/watch?v=${yt}` : null,
        videos: m.videos || [],
    };
};
const fullCache = new Map();
const fetchFullMeta = (id, kind, installed) => {
    const cacheKey = kind + ':' + id;
    let hit = fullCache.get(cacheKey);
    if (!hit) {
        hit = (async () => {
            const sources = installed.filter((a) => hasMetaResource(a, kind, id)).map(baseOf);
            if (id.startsWith('tt'))
                sources.push('https://v3-cinemeta.strem.io');
            for (const base of Array.from(new Set(sources))) {
                try {
                    const res = await json(`${base}/meta/${kind}/${encodeURIComponent(id)}.json`);
                    if (res?.meta?.name)
                        return toFull(res.meta);
                }
                catch (_) { /* coba sumber berikutnya */ }
            }
            return null;
        })();
        fullCache.set(cacheKey, hit);
        hit.then((v) => { if (!v)
            fullCache.delete(cacheKey); });
    }
    return hit;
};
