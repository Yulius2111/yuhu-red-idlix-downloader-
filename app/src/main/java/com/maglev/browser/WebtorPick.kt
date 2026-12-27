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
    // torrent berisi folder per season: buka folder season yang sesuai
    var dir = new RegExp('(season|s)[ ._-]*0*' + a.season + '([^0-9]|$)', 'i');
    var folder = [].slice.call(document.querySelectorAll('a[href*="pwd="][data-async-target="#content"]')).filter(function(l){
      var p = param(l, 'pwd');
      return !param(l, 'file') && !st.opened[p] && dir.test(base(p));
    })[0];
    if (folder) { st.opened[param(folder, 'pwd')] = 1; folder.click(); }
    return 'tunggu';
  }
  if (!st.file) {   // film: file bawaan webtor dipakai
    if (!links.length && !document.querySelector('form.stream button[type=submit]')) return 'tunggu';
    st.at = st.at || Date.now();
  } else {
    var now = new URL(location.href).searchParams.get('file');
    if (now !== st.file && Date.now() - st.at < 6000) return 'tunggu';
  }
  if (Date.now() - st.at < 2000) return 'tunggu';
  var button = document.querySelector('form.stream button[type=submit]');
  if (!button) return 'tunggu';
  button.click();
  return 'ok';
})($args)"""
}
