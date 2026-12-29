(() => {
const N = window.StremioNative, $ = (s) => document.querySelector(s);
const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => `&#${c.charCodeAt(0)};`);
const ls = (k, d) => { try { return JSON.parse(localStorage.getItem(k)) ?? d; } catch (_) { return d; } };
const pad = (n) => String(n ?? 0).padStart(2, '0');
const gb = (b) => b >= 1e9 ? `${(b / 1e9).toFixed(2)} GB` : `${Math.round(b / 1e6)} MB`;
const hm = (ms) => { if (!ms || ms <= 0) return ''; const m = Math.round(ms / 60000); return m >= 60 ? `${Math.floor(m / 60)}j ${m % 60}m` : `${m} mnt`; };
let files = loadCachedFiles(), cfg = readCfg(), view = 'movie', panel = '', scanning = false, error = '';
let metas = {}, entries = [], open = null, season = 0, full = null, more = false, showFolders = false, round = 0;

// add-on: daftar manifest tersimpan (ditambah manual atau disalin dari web.strem.io)
let addons = ls('yuhuAddons', []);
const saveAddons = () => { localStorage.setItem('yuhuAddons', JSON.stringify(addons)); syncAddonSignature(addons); };
async function addAddon(url) {
    url = url.trim().replace(/^stremio:/, 'https:');
    try {
        const manifest = await (await fetch(url)).json();
        if (!manifest.id) throw 0;
        addons = addons.filter((a) => a.transportUrl !== url).concat({ transportUrl: url, manifest });
        saveAddons(); refreshCovers();
    } catch (_) { error = 'Alamat manifest add-on tidak valid'; render(); }
}
function importProfile(p) {
    if (!p || !p.addons) return;
    for (const a of p.addons) if (!addons.some((x) => x.transportUrl === a.transportUrl)) addons.push({ transportUrl: a.transportUrl, manifest: a.manifest });
    saveAddons(); build();
}

const ICON = {
    gear: '<svg viewBox="0 0 24 24"><circle cx="12" cy="12" r="3.5"/><circle cx="12" cy="12" r="8"/><path d="M12 2v2M12 20v2M2 12h2M20 12h2M5 5l1.5 1.5M17.5 17.5 19 19M19 5l-1.5 1.5M6.500 17.5 5 19"/></svg>',
    back: '<svg viewBox="0 0 24 24"><path d="m15 5-7 7 7 7"/></svg>',
    play: '<svg viewBox="0 0 24 24"><path d="m7 4 13 8-13 8z"/></svg>',
};
const latest = (e) => { const p = readProgress(); return e.files.filter((f) => p[f.path]?.at).sort((a, b) => p[b.path].at - p[a.path].at)[0]; };
const nameOf = (e) => metas[e.key]?.id ? metas[e.key].name : e.title;
const bar = (r) => r > 0 ? `<div class="bar"><b style="width:${Math.round(r * 100)}%"></b></div>` : '';

function build() {
    const p = readProgress(), last = (e) => Math.max(0, ...e.files.map((f) => p[f.path]?.at ?? 0));
    entries = groupFiles(files.filter((f) => passesCfg(f, cfg))).sort((a, b) => last(b) - last(a) || a.title.localeCompare(b.title));
    render(); lookups();
}
// 3 pencarian cover sekaligus; hasil disimpan, render digabung per 250 ms
let timer = 0;
async function lookups() {
    const mine = ++round, queue = entries.filter((e) => !metas[e.key]);
    const next = async () => {
        for (let e; mine === round && (e = queue.shift());) {
            const k = cachedMeta(e.key);
            metas[e.key] = k && (k.id !== null || Date.now() - k.at < 259200000) ? k : await lookupMeta(e, addons);
            timer = timer || setTimeout(() => { timer = 0; render(); }, 250);
        }
    };
    next(); next(); next();
}
function refreshCovers() { clearMetas(); metas = {}; build(); }

function card(e) {
    const m = metas[e.key], f = latest(e), poster = m?.id && m.poster;
    return `<div class="item" data-a="open" data-v="${esc(e.key)}"><div class="poster">${poster ? `<img loading="lazy" src="${esc(poster)}">` : ''}${f ? bar(progressRatio(readProgress()[f.path])) : ''}</div><div class="name"><span>${esc(nameOf(e))}</span></div></div>`;
}
function panelHtml() {
    const acc = N.offlineAccess(), folders = JSON.parse(N.offlineFolders() || '[]'), vis = files.filter((f) => passesCfg(f, cfg)).length;
    if (panel === 'addons') return `<div class="panel"><h3>Add-on</h3><div class="hint">Sumber cover dan info. Kosong = Cinemeta. Add-on dari web.strem.io ikut tersalin saat tombol Offline ditekan di halaman itu.</div>${addons.map((a, i) => `<div class="row"><span>${esc(a.manifest?.name || a.transportUrl)}</span><button class="btn" data-a="deladdon" data-v="${i}">Hapus</button></div>`).join('')}<input class="url" id="url" placeholder="https://.../manifest.json"><div class="acts"><button class="btn pri" data-a="addaddon">Pasang add-on</button></div></div>`;
    return `<div class="panel"><h3>Kontrol pustaka</h3><div class="hint">Video di bawah batas ini tidak ditampilkan di tab Movie maupun Series.</div>
    <div class="row"><span>Durasi minimum (menit)</span><input type="number" min="0" id="minMin" value="${cfg.minMin}"></div>
    <div class="row"><span>Ukuran minimum (MB)</span><input type="number" min="0" id="minMb" value="${cfg.minMb}"></div>
    <div class="hint">${vis} video tampil, ${files.length - vis} disembunyikan dari ${files.length} file. File di bawah 20 MB tidak dipindai.</div>
    <div class="row" data-a="folders"><h3>Folder yang dipindai (${folders.length})</h3><span class="hint">${showFolders ? 'Sembunyikan ▴' : 'Tampilkan ▾'}</span></div>
    ${showFolders ? folders.map((f) => `<div class="row"><span class="hint">${esc(f.path.replace(/^\/storage\/emulated\/0/, ''))}${f.exists ? '' : ' (tidak ada)'}</span><button class="btn" data-a="delfolder" data-v="${esc(f.path)}">Hapus</button></div>`).join('') : ''}
    <div class="acts"><button class="btn" data-a="add">+ Add folder</button><button class="btn" data-a="resetfolders">Kembalikan bawaan</button><button class="btn pri" data-a="${acc ? 'scan' : 'access'}">${acc ? (scanning ? 'Memindai…' : 'Pindai ulang') : 'Beri akses semua file'}</button><button class="btn" data-a="covers">Muat ulang cover</button><button class="btn" data-a="resetcfg">Reset batas</button></div></div>`;
}
function render() {
    if (document.activeElement?.closest?.('.panel')) return;
    const q = normalize($('#q').value), count = (k) => entries.filter((e) => e.kind === k).length;
    const list = entries.filter((e) => e.kind === view && (!q || normalize(nameOf(e)).includes(q)));
    const tab = (k, t) => `<button class="${view === k ? 'on' : ''}" data-a="view" data-v="${k}">${t}<i>${count(k)}</i></button>`;
    const body = panel ? panelHtml()
        : !N.offlineAccess() ? '<div class="note">Untuk menampilkan video yang ada di HP, app perlu akses ke semua file.<br><br><button class="btn pri" data-a="access">Beri akses semua file</button></div>'
        : !list.length && !scanning ? `<div class="note">${view === 'movie' ? 'Tidak ada film ditemukan.' : 'Tidak ada serial ditemukan.'}</div>`
        : `<div class="grid">${list.map(card).join('')}</div>`;
    $('#app').innerHTML = `<div class="top"><div class="seg">${tab('movie', 'Movie')}${tab('series', 'Series')}</div><button class="add" data-a="add">+ Add</button><button class="gear ${panel === 'cfg' ? 'on' : ''}" data-a="gear" aria-label="Kontrol pustaka">${ICON.gear}</button></div>${scanning || error ? `<div class="hint" style="padding:0 1.5rem .75rem">${scanning ? 'Memindai penyimpanan… ' : ''}${esc(error)}</div>` : ''}${body}`;
}
function detail() {
    const e = open && entries.find((x) => x.key === open);
    document.body.style.overflow = e ? 'hidden' : '';
    if (!e) { $('#det').innerHTML = ''; return; }
    const prog = readProgress(), m = metas[e.key], f = full, name = f?.name || nameOf(e), poster = f?.poster || (m?.id ? m.poster : '');
    const seasons = [...new Set(e.files.map((x) => x.season ?? 0))].sort((a, b) => a - b);
    const shown = e.kind === 'series' ? e.files.filter((x) => (x.season ?? 0) === season) : e.files;
    const target = latest(e) || shown[0] || e.files[0], bg = f?.background || poster;
    const video = (x) => f?.videos.find((v) => v.season === x.season && (v.episode ?? v.number) === x.episode);
    const top = $('.detail')?.scrollTop || 0;
    $('#det').innerHTML = `<div class="detail"><div class="hero" style="${bg ? `background-image:url('${esc(bg)}')` : ''}"><button class="back" data-a="close">${ICON.back}</button></div><div class="info">
    ${f?.logo ? `<img class="logo" src="${esc(f.logo)}">` : `<div class="big">${esc(name)}</div>`}
    <div class="facts">${[e.year || f?.releaseInfo?.slice(0, 4), f?.runtime, e.kind === 'series' ? `${e.files.length} episode` : ''].filter(Boolean).map((x) => `<span>${esc(x)}</span>`).join('')}${f?.imdbRating ? `<a href="https://www.imdb.com/title/${esc(f.imdbId)}/">${esc(f.imdbRating)}<b class="imdb">IMDb</b></a>` : ''}</div>
    ${f?.description ? `<div class="desc ${more ? 'open' : ''}" data-a="more">${esc(f.description)}</div>` : ''}
    <div class="btns">${f?.trailer ? `<a class="pill" href="${esc(f.trailer)}">Trailer</a>` : ''}<button class="pill pri" data-a="play" data-v="${esc(target.path)}">${ICON.play}${e.kind === 'series' ? `Play S${pad(target.season)} E${pad(target.episode)}` : 'Play'}</button></div>
    <div class="chips">${(f?.genres || []).slice(0, 5).map((g) => `<span class="tag">${esc(g)}</span>`).join('')}</div><div class="hint">${esc((f?.cast || []).slice(0, 5).join(' • '))}</div></div>
    ${e.kind === 'series' ? `<div class="seasons">${seasons.map((n) => `<button class="chip ${n === season ? 'on' : ''}" data-a="season" data-v="${n}">${n ? `Season ${n}` : 'Lainnya'}</button>`).join('')}</div>` : ''}
    ${shown.map((x) => { const v = e.kind === 'series' && video(x); return `<button class="file" data-a="play" data-v="${esc(x.path)}">${v?.thumbnail ? `<img class="thumb" src="${esc(v.thumbnail)}">` : `<span class="play">${ICON.play}</span>`}<div>${esc(e.kind === 'series' ? `E${pad(x.episode)} · ${v?.name || v?.title || x.name}` : x.name)}<small>${esc(x.dir)}</small><small>${[gb(x.size), hm(x.dur), prog[x.path]?.at ? 'pernah diputar' : ''].filter(Boolean).join(' • ')}</small></div>${bar(progressRatio(prog[x.path]))}</button>`; }).join('')}</div>`;
    $('.detail').scrollTop = top;
}
function show(key) {
    const e = entries.find((x) => x.key === key);
    open = key; full = null; more = false; season = latest(e)?.season ?? e.files[0].season ?? 0; detail();
    const m = metas[key];
    if (m?.id) fetchFullMeta(m.id, e.kind, addons).then((f) => { if (open === key) { full = f; detail(); } });
}
const scan = () => { scanning = true; error = ''; render(); N.offlineScan(); };

document.addEventListener('click', (ev) => {
    const el = ev.target.closest('[data-a]'); if (!el) return;
    const v = el.dataset.v, e = entries.find((x) => x.key === open);
    ({
        view: () => { view = v; panel = ''; render(); },
        gear: () => { panel = panel === 'cfg' ? '' : 'cfg'; render(); },
        addons: () => { panel = panel === 'addons' ? '' : 'addons'; render(); },
        add: () => N.offlineAccess() ? N.offlineAddFolder() : N.offlineRequest(),
        access: () => N.offlineRequest(),
        scan,
        folders: () => { showFolders = !showFolders; render(); },
        delfolder: () => { N.offlineRemoveFolder(v); scan(); },
        resetfolders: () => { N.offlineResetFolders(); scan(); },
        covers: refreshCovers,
        resetcfg: () => { cfg = { ...DEFAULT_CFG }; saveCfg(cfg); build(); },
        addaddon: () => addAddon($('#url').value),
        deladdon: () => { addons.splice(+v, 1); saveAddons(); refreshCovers(); },
        open: () => show(v),
        close: () => { open = null; detail(); },
        more: () => { more = !more; detail(); },
        season: () => { season = +v; detail(); },
        play: () => { const x = e.files.find((y) => y.path === v); playFile(x, e.kind === 'series' ? `${full?.name || nameOf(e)} S${pad(x.season)}E${pad(x.episode)}` : full?.name || nameOf(e)); },
    })[el.dataset.a]?.();
});
document.addEventListener('change', (ev) => {
    if (ev.target.id !== 'minMin' && ev.target.id !== 'minMb') return;
    cfg = { ...cfg, [ev.target.id]: Math.max(0, Math.floor(+ev.target.value || 0)) }; saveCfg(cfg); ev.target.blur(); build();
});
$('#q').addEventListener('input', render);
window.addEventListener('offlinescan', ({ detail: d }) => {
    scanning = false; error = d?.error || '';
    if (Array.isArray(d?.files)) { files = d.files; saveCachedFiles(files); }
    build();
});
window.addEventListener('offlinefolders', ({ detail: d }) => { error = d?.error || ''; if (d?.added) scan(); else render(); });
window.addEventListener(PROGRESS_EVENT, () => { build(); detail(); });
window.__resume = () => { render(); if (N.offlineAccess() && !scanning) scan(); };
window.__back = () => { if (open) { open = null; detail(); return true; } if (panel) { panel = ''; render(); return true; } return false; };
build();
if (N.offlineAccess()) scan(); else N.offlineRequest();
window.importProfile = importProfile;
})();
