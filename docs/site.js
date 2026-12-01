(() => {
  const API_BASE = 'https://api.travel.qxwkstudio.top';

  // 当前页高亮
  const path = window.location.pathname.replace(/\/+$/, '') || '/';
  document.querySelectorAll('.site-header nav a').forEach((a) => {
    // 纯 hash 链接（如 #download）不是独立页面，不能标成当前页
    if ((a.getAttribute('href') || '').includes('#')) return;
    const href = new URL(a.href, window.location.origin).pathname.replace(/\/+$/, '') || '/';
    if (href === path) a.setAttribute('aria-current', 'page');
  });

  const versionEl = document.getElementById('releaseVersion');
  const githubLink = document.getElementById('githubDownload');
  if (versionEl) {
    const manifestController = typeof AbortController === 'function' ? new AbortController() : null;
    const manifestTimer = manifestController
      ? window.setTimeout(() => manifestController.abort(), 8000)
      : 0;
    const manifestOptions = { headers: { Accept: 'application/json' } };
    if (manifestController) manifestOptions.signal = manifestController.signal;
    fetch(API_BASE + '/api/manifest', manifestOptions)
      .then((res) => res.ok ? res.json() : null)
      .then((data) => {
        const android = data?.android;
        if (!android?.version_code || !android.version_name) return;
        versionEl.textContent = 'v' + android.version_name;
        if (githubLink && android.download_url) githubLink.href = android.download_url;
      })
      .catch(() => {})
      .finally(() => window.clearTimeout(manifestTimer));
  }

  const form = document.querySelector('[data-lookup]');
  if (!form) return;

  const kind = form.dataset.lookup; // user | trip
  const input = form.querySelector('input');
  const button = form.querySelector('button');
  const result = document.getElementById('lookupResult');
  if (!input || !button || !result) return;
  const params = new URLSearchParams(window.location.search);
  const idParam = params.get('id') || '';
  let recordType = kind === 'user' ? 'user' : (params.get('type') === 'checkin' ? 'checkin' : 'trip');

  function text(value, fallback = '—') {
    return value === null || value === undefined || value === '' ? fallback : String(value);
  }

  function fmtTime(value) {
    if (value == null || value === '') return '—';
    let n = Number(value);
    if (!Number.isFinite(n) && typeof value === 'string') {
      // SQLite datetime('now') 返回 "YYYY-MM-DD HH:MM:SS"（UTC），Number() 会得到 NaN
      n = Date.parse(value.includes('T') ? value : value.replace(' ', 'T') + 'Z');
    }
    if (!Number.isFinite(n)) return text(value);
    return new Date(n).toLocaleString('zh-CN', { hour12: false });
  }

  function fmtCheckinDate(value, precision) {
    if (value == null || value === '' || precision == null || Number(precision) === 3) {
      return '时间不详';
    }
    const d = new Date(Number(value));
    if (!Number.isFinite(d.getTime())) return '时间不详';
    // 与 App 一致：记录是 UTC 毫秒，展示按设备本地时区取年月日
    const y = d.getFullYear();
    const m = String(d.getMonth() + 1).padStart(2, '0');
    const day = String(d.getDate()).padStart(2, '0');
    if (Number(precision) === 0) return String(y);
    if (Number(precision) === 1) return y + '-' + m;
    return y + '-' + m + '-' + day;
  }

  function escapeHtml(value) {
    return String(value)
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;')
      .replace(/'/g, '&#039;');
  }

  function rowsToHtml(rows) {
    return rows
      .map(([k, v]) => '<div class="row"><span>' + escapeHtml(k) + '</span><strong>' + escapeHtml(v) + '</strong></div>')
      .join('');
  }

  function renderUser(data) {
    const user = data?.user || data;
    return rowsToHtml([
      ['用户 UUID', text(user?.uuid || user?.passport_uuid)],
      ['昵称', text(user?.nickname)],
      ['颜色', text(user?.color)],
      ['行程数', text(user?.trip_count, '0')],
      ['城市数', text(user?.city_count, '0')],
      ['创建时间', fmtTime(user?.created_at)],
    ]);
  }

  function renderTrip(data) {
    const trip = data?.trip || data;
    let cities = [];
    let items = [];
    try {
      const timeline = typeof trip?.timeline === 'string' ? JSON.parse(trip.timeline) : trip?.timeline;
      items = Array.isArray(timeline?.items) ? timeline.items : [];
      cities = items.filter((x) => x.type === 'visit').map((x) => x.text).filter(Boolean)
        .filter((v, i, list) => list.indexOf(v) === i);
    } catch { /* 忽略时间线解析失败 */ }
    return rowsToHtml([
      ['行程 UUID', text(trip?.uuid)],
      ['标题', text(trip?.title)],
      ['归属用户', text(data?.user?.nickname)],
      ['城市', cities.length ? cities.join(' · ') : '—'],
      ['时间线', items.length + ' 项'],
      ['开始', fmtTime(trip?.start_time)],
      ['结束', fmtTime(trip?.end_time)],
    ]);
  }

  function renderCheckin(data) {
    const checkin = data?.checkin || data;
    // Number(null) === 0：必须区分「没填」与合法的 0
    const amount = checkin?.amount_cents == null ? null : Number(checkin.amount_cents);
    const days = checkin?.stay_days == null ? null : Number(checkin.stay_days);
    return rowsToHtml([
      ['打卡 UUID', text(checkin?.uuid)],
      ['城市', text(checkin?.city_name)],
      ['省份', text(checkin?.province)],
      ['归属用户', text(data?.user?.nickname)],
      ['打卡时间', fmtCheckinDate(checkin?.checkin_at, checkin?.date_precision)],
      ['备注', text(checkin?.note)],
      ['同行人', text(checkin?.companions)],
      ['评分', checkin?.rating ? checkin.rating + ' 分' : '—'],
      ['金额', amount != null && Number.isFinite(amount) ? '¥' + (amount / 100).toFixed(2) : '—'],
      ['停留天数', days != null && Number.isFinite(days) ? days + ' 天' : '—'],
    ]);
  }

  function show(state, html) {
    result.hidden = false;
    result.className = 'result-state ' + state;
    result.innerHTML = html;
  }

  let lookupSeq = 0;
  let lookupAbort = null;

  async function lookup(id) {
    const seq = ++lookupSeq;
    const requestType = recordType;
    if (lookupAbort) lookupAbort.abort();
    const controller = typeof AbortController === 'function' ? new AbortController() : null;
    lookupAbort = controller;
    const timer = controller ? window.setTimeout(() => controller.abort(), 10000) : 0;
    const pathName = requestType === 'user'
      ? 'users'
      : (requestType === 'checkin' ? 'checkins' : 'trips');
    const url = API_BASE + '/api/' + pathName + '/' + encodeURIComponent(id);
    button.disabled = true;
    input.disabled = true;
    show('empty', '查询中…');
    try {
      const options = { headers: { Accept: 'application/json' } };
      if (controller) options.signal = controller.signal;
      const res = await fetch(url, options);
      if (seq !== lookupSeq) return;
      if (!res.ok) {
        if (res.status === 404) return show('empty', '未找到对应记录。');
        if (res.status === 401 || res.status === 403) return show('error', '查询接口需要登录，当前页面暂未接入。');
        return show('error', '查询失败（HTTP ' + res.status + '）');
      }
      const data = await res.json();
      if (seq !== lookupSeq) return;
      const html = requestType === 'user'
        ? renderUser(data)
        : (requestType === 'checkin' ? renderCheckin(data) : renderTrip(data));
      show('result', '<div class="result-card">' + html + '</div>');
    } catch (error) {
      if (seq !== lookupSeq) return;
      show('error', error?.name === 'AbortError'
        ? '查询超时，请检查网络后重试。'
        : '查询服务暂不可用，请稍后重试。');
    } finally {
      window.clearTimeout(timer);
      if (seq === lookupSeq) {
        button.disabled = false;
        input.disabled = false;
        lookupAbort = null;
      }
    }
  }

  const tabs = document.querySelectorAll('[data-record-type]');
  const label = document.getElementById('lookupLabel');
  const help = document.getElementById('lookupHelp');

  function setType(type, updateUrl = true) {
    recordType = type === 'user' ? 'user' : (type === 'checkin' ? 'checkin' : 'trip');
    tabs.forEach((tab) => {
      const active = tab.dataset.recordType === recordType;
      tab.classList.toggle('active', active);
      tab.setAttribute('aria-selected', active ? 'true' : 'false');
    });
    if (label) label.textContent = recordType === 'checkin' ? '打卡 UUID' : '行程 UUID';
    if (help) {
      help.textContent = recordType === 'checkin'
        ? '打卡 UUID 可在导出数据中查看。'
        : '行程 UUID 可在导出数据或行程详情中查看。';
    }
    input.placeholder = recordType === 'checkin' ? '例如 550e8400-e29b-...' : '例如 7f3c2a1e-...';
    if (updateUrl) {
      const url = new URL(window.location.href);
      if (recordType === 'checkin') url.searchParams.set('type', 'checkin');
      else url.searchParams.delete('type');
      window.history.replaceState(null, '', url);
    }
  }

  tabs.forEach((tab) => tab.addEventListener('click', () => {
    setType(tab.dataset.recordType);
    const id = input.value.trim();
    if (id) lookup(id);
  }));

  // 方向键/Home/End 在 tab 间移动并激活
  tabs.forEach((tab, index) => tab.addEventListener('keydown', (event) => {
    if (!['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(event.key)) return;
    event.preventDefault();
    const last = tabs.length - 1;
    let next = index;
    if (event.key === 'ArrowLeft') next = index === 0 ? last : index - 1;
    else if (event.key === 'ArrowRight') next = index === last ? 0 : index + 1;
    else if (event.key === 'Home') next = 0;
    else next = last;
    const target = tabs[next];
    setType(target.dataset.recordType);
    target.focus();
    const id = input.value.trim();
    if (id) lookup(id);
  }));

  form.addEventListener('submit', (event) => {
    event.preventDefault();
    const id = input.value.trim();
    if (!id) {
      show('error', recordType === 'user'
        ? '请输入用户 UUID。'
        : (recordType === 'checkin' ? '请输入打卡 UUID。' : '请输入行程 UUID。'));
      return;
    }
    const url = new URL(window.location.href);
    url.searchParams.set('id', id);
    if (recordType === 'checkin') url.searchParams.set('type', 'checkin');
    else url.searchParams.delete('type');
    window.history.replaceState(null, '', url);
    lookup(id);
  });

  if (tabs.length) setType(recordType, false);
  if (idParam) {
    input.value = idParam;
    lookup(idParam);
  }
})();
