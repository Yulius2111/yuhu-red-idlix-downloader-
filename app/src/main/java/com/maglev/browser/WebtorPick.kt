package com.maglev.browser

/** Skrip halaman webtor: cari file episode, pilih, lalu tekan Stream. Dipanggil berulang sampai 'ok'. */
object WebtorPick {
    fun script(args: String) = """(function(a){
  if (location.hostname !== 'webtor.io' || location.pathname.toLowerCase().indexOf(a.hash) < 0) return 'tunggu';
  var st = window.__yrPick && window.__yrPick.hash === a.hash ? window.__yrPick : (window.__yrPick = {hash: a.hash, opened: {}});
  var video = /[.](mkv|mp4|m4v|avi|mov|webm|ts)$/i;
  function param(el, key) { return new URL(el.href).searchParams.get(key) || ''; }
  function base(p) { return p.split('/').pop(); }
  var links = [].slice.call(document.querySelectorAll('a[href*="file="][data-async-target="#content"]'))
    .filter(function(l){ return video.test(param(l, 'file')); });
  var wanted = a.name.toLowerCase();
  var hit = links.filter(function(l){ return base(param(l, 'file')).toLowerCase() === wanted; })[0];
  if (!hit && a.season >= 0 && a.episode >= 0) {
    var re = new RegExp('(s0*' + a.season + '[ ._-]*e0*' + a.episode + '|(^|[^0-9])0*' + a.season + 'x0*' + a.episode + ')([^0-9]|$)', 'i');
    hit = links.filter(function(l){ return re.test(base(param(l, 'file'))); })[0];
  }
  if (hit && !st.file) { st.file = param(hit, 'file'); st.at = Date.now(); hit.click(); return 'tunggu'; }
  if (!st.file && a.season >= 0) {
    // Cari episode di semua halaman dan folder. Folder memakai target "main", halaman memakai "#list".
    var list = document.querySelector('#list');
    if (!list) return 'tunggu';
    var sig = [].slice.call(list.querySelectorAll('a[href]')).map(function(l){ return l.getAttribute('href'); }).join('|');
    if (st.sig === sig && Date.now() - st.clicked < 6000) return 'tunggu';   // isi baru belum datang
    function go(el) { st.sig = sig; st.clicked = Date.now(); el.click(); return 'tunggu'; }
    function all(q) { return [].slice.call(document.querySelectorAll(q)); }
    st.turned = st.turned || {};
    var rows = all('#list a.flex-1[href*="pwd="][data-async-target="main"]').filter(function(l){ return !param(l, 'file'); });
    var dir = new RegExp('(season|musim|s)[ ._-]*0*' + a.season + '([^0-9]|$)', 'i');
    var todo = rows.filter(function(l){ return !st.opened[param(l, 'pwd')]; });
    var folder = todo.filter(function(l){ return dir.test(base(param(l, 'pwd'))); })[0];
    if (folder) { st.opened[param(folder, 'pwd')] = 1; st.turned = {}; return go(folder); }
    var next = all('#list a[href*="page="][data-async-target="#list"]').filter(function(l){ return l.textContent.trim() === '\u2192'; })[0];
    if (next && !st.turned[next.getAttribute('href')]) { st.turned[next.getAttribute('href')] = 1; return go(next); }
    if (todo[0]) { st.opened[param(todo[0], 'pwd')] = 1; st.turned = {}; return go(todo[0]); }
    // folder ini sudah habis: naik satu tingkat lewat breadcrumb
    var any = all('#list a[href*="file="][data-async-target="#content"]')[0];
    var here = any ? param(any, 'pwd') : (rows[0] ? param(rows[0], 'pwd').replace(/[/][^/]*$/, '') : '');
    if (here) st.opened[here] = 1;
    var up = all('#list a[href*="pwd="][data-async-target="main"]:not(.flex-1)').pop();
    if (up && param(up, 'pwd') !== here) { st.turned = {}; return go(up); }
    return 'tunggu';
  }
  if (!st.file) {   // film: file bawaan webtor dipakai
    if (!links.length && !document.querySelector('form.stream button[type=submit]')) return 'tunggu';
    st.at = st.at || Date.now();
  } else {
    var now = new URL(location.href).searchParams.get('file');
    if (now !== st.file && Date.now() - st.at < 6000) return 'tunggu';
  }
  if (Date.now() - st.at < 800) return 'tunggu';
  var button = document.querySelector('form.stream button[type=submit]');
  if (!button) return 'tunggu';
  button.click();
  return 'ok';
})($args)"""
}
