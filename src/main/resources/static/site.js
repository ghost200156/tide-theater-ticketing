const app = document.querySelector('#app');
const dialog = document.querySelector('#login');
const account = document.querySelector('#account');
const loginForm = document.querySelector('#login-form');
const loginError = document.querySelector('#login-error');
const cnDate = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai', month: 'long', day: 'numeric', weekday: 'short', hour: '2-digit', minute: '2-digit'
});
const currency = new Intl.NumberFormat('zh-CN', { maximumFractionDigits: 2 });
const categories = ['', '戏剧', '音乐', '舞蹈', '工作坊'];
const artworks = new Set(['letter', 'jazz', 'dance', 'paper']);
const orderLabels = { PENDING: '排队确认中', CONFIRMED: '预约成功', FAILED: '预约失败' };
let auth = readAuth();
let screen = 0;
let cleanup = () => {};
let afterLogin;
let filters = { category: '', q: '' };

function readAuth() {
  try { return JSON.parse(sessionStorage.getItem('tide-login')); } catch { return null; }
}
function updateAuth(value) {
  auth = value;
  if (auth) sessionStorage.setItem('tide-login', JSON.stringify(auth));
  else sessionStorage.removeItem('tide-login');
  account.textContent = auth ? '退出 ' + auth.username : '登录';
  account.title = auth ? '退出当前账号' : '登录';
}
function text(value) {
  return String(value ?? '').replace(/[&<>"']/g, character =>
    ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[character]);
}
function icon(name) {
  return `<svg aria-hidden="true"><use href="#i-${name}"></use></svg>`;
}
function date(value) {
  return value ? cnDate.format(new Date(value)) : '';
}
function yuan(value) {
  return '¥' + currency.format(value);
}
async function api(path, options = {}) {
  const headers = {};
  if (auth) headers.Authorization = 'Bearer ' + auth.token;
  if (options.body) headers['Content-Type'] = 'application/json';
  let response;
  try {
    response = await fetch('/api' + path, { ...options, headers });
  } catch {
    throw new Error('暂时连不上票务服务，请稍后再试。');
  }
  const data = await response.json().catch(() => ({}));
  if (response.status === 401) updateAuth(null);
  if (!response.ok && !(response.status === 409 && data.status)) {
    const retry = response.headers.get('Retry-After');
    const error = new Error(retry && response.status === 429
      ? `操作太快，请在 ${retry} 秒后重试。`
      : data.message || '票务服务暂时不可用，请稍后再试。');
    error.status = response.status;
    throw error;
  }
  return data;
}
function openLogin(next, organizer = false) {
  afterLogin = next;
  loginError.hidden = true;
  loginForm.querySelector('details').open = organizer;
  if (!dialog.open) dialog.showModal();
}
account.addEventListener('click', () => {
  if (auth) { updateAuth(null); route(); } else { openLogin(route); }
});
document.querySelector('#close-login').addEventListener('click', () => dialog.close());
loginForm.addEventListener('submit', async event => {
  event.preventDefault();
  const button = loginForm.querySelector('[type=submit]');
  const input = Object.fromEntries(new FormData(loginForm));
  button.disabled = true;
  loginError.hidden = true;
  try {
    updateAuth(await api('/auth/login', { method: 'POST', body: JSON.stringify(input) }));
    dialog.close();
    loginForm.reset();
    afterLogin?.();
  } catch (error) {
    loginError.textContent = error.message;
    loginError.hidden = false;
  } finally {
    button.disabled = false;
  }
});
function navigate(path) {
  if (location.hash === '#' + path) route();
  else location.hash = path;
}
function back(path, label) {
  return `<a class="back" href="#${path}">${icon('arrow')} ${label}</a>`;
}
function eyebrow(label) {
  return `<p class="eyebrow"><span></span> ${label}</p>`;
}
function empty(message, action = '') {
  return `<div class="state-empty"><p>${text(message)}</p>${action}</div>`;
}
function button(label, href, kind = 'primary') {
  return `<a class="button ${kind}" href="#${href}">${label} ${icon('arrow')}</a>`;
}
function poster(session, label = '') {
  const art = artworks.has(session.artwork) ? session.artwork : 'letter';
  return `<div class="poster" style="background-image:url('/art/${art}.svg')">${label ?
    `<span class="poster-label">${text(label)}</span>` : ''}</div>`;
}
function sale(detail, now = Date.parse(detail.serverTime)) {
  if (now < Date.parse(detail.session.saleStartsAt)) return '即将开票';
  if (now >= Date.parse(detail.session.saleEndsAt)) return '售票结束';
  if (!detail.tiers.some(tier => tier.stock > 0)) return '已售罄';
  return '售票中';
}
function card(detail) {
  const { session, tiers } = detail;
  const price = tiers.length ? Math.min(...tiers.map(tier => tier.price)) : null;
  return `<a class="card" href="#/shows/${session.id}">
    ${poster(session, sale(detail))}
    <div class="card-body"><p class="card-meta">${text(session.category)} <i></i> ${text(date(session.startsAt))}</p>
      <h3>${text(session.title)}</h3><p class="muted">${icon('pin')} ${text(session.venue)}</p></div>
    <div class="card-footer"><div class="card-price">${price === null ? '暂未定价' : `<strong>${yuan(price)}</strong> 起`}</div>
      <span class="card-action">查看场次 ${icon('arrow')}</span></div></a>`;
}
function shows() {
  app.innerHTML = `<div class="wrap">
    <section class="hero" aria-labelledby="hero-heading">
      <div class="hero-copy">${eyebrow('潮汐剧场 · 演出与票务')}
        <h1 id="hero-heading">好戏，<br><em>随潮而来。</em></h1>
        <p>小剧场的演出日历。选一场好戏，为自己留一个靠近舞台的座位。</p>
        <button type="button" class="button primary" id="see-programme">浏览演出 ${icon('arrow')}</button>
      </div>
      <figure class="hero-art" aria-label="月色下的海平面与潮线">
        <span class="index">TIDE THEATRE<br>PROGRAMME</span><figcaption>海岸演出季<br>COASTAL SEASON</figcaption>
      </figure>
    </section>
    <section class="programme" id="programme" aria-labelledby="programme-heading">
      <div class="section-heading"><div>${eyebrow('ON STAGE')}<h2 id="programme-heading" tabindex="-1">演出排期</h2></div>
        <p class="subtitle" id="show-count" aria-live="polite"></p></div>
      <div class="filters"><div class="tabs" aria-label="演出类型">
        ${categories.map(category => `<button type="button" data-category="${category}" aria-pressed="${category === filters.category}">${category || '全部演出'}</button>`).join('')}
        </div><label class="search">${icon('search')}<input type="search" aria-label="搜索演出" placeholder="搜索演出或场地" value="${text(filters.q)}"></label></div>
      <div id="shows-grid" aria-live="polite">${empty('正在读取演出排期…')}</div>
    </section>
  </div>`;
  let request = 0;
  let debounce;
  const grid = app.querySelector('#shows-grid');
  const count = app.querySelector('#show-count');
  async function load() {
    const next = ++request;
    const params = new URLSearchParams(filters);
    try {
      const data = await api('/shows?' + params);
      if (request !== next || !grid.isConnected) return;
      count.textContent = `共 ${data.length} 场演出`;
      grid.innerHTML = data.length ? `<div class="grid">${data.map(card).join('')}</div>`
        : empty('没有找到符合条件的演出。');
    } catch (error) {
      if (request !== next || !grid.isConnected) return;
      grid.innerHTML = empty(error.message, '<button type="button" class="button outline">重新加载</button>');
      grid.querySelector('button').addEventListener('click', load);
    }
  }
  app.querySelector('#see-programme').addEventListener('click', () => {
    app.querySelector('#programme-heading').focus({ preventScroll: true });
    app.querySelector('#programme').scrollIntoView({ behavior: matchMedia('(prefers-reduced-motion: reduce)').matches ? 'instant' : 'smooth' });
  });
  app.querySelector('.tabs').addEventListener('click', event => {
    const target = event.target.closest('[data-category]');
    if (!target) return;
    filters.category = target.dataset.category;
    app.querySelectorAll('[data-category]').forEach(tab => tab.setAttribute('aria-pressed', tab === target));
    clearTimeout(debounce);
    load();
  });
  app.querySelector('.search input').addEventListener('input', event => {
    filters.q = event.target.value;
    request++;
    clearTimeout(debounce);
    debounce = setTimeout(load, 220);
  });
  cleanup = () => clearTimeout(debounce);
  load();
}
function clock(ms) {
  let remaining = Math.max(0, Math.ceil(ms / 1000));
  const days = Math.floor(remaining / 86400);
  remaining %= 86400;
  const numbers = [Math.floor(remaining / 3600), Math.floor(remaining / 60) % 60, remaining % 60];
  return (days ? days + ' 天 ' : '') + numbers.map(n => String(n).padStart(2, '0')).join(':');
}
async function detail(id, current) {
  const value = await api('/shows/' + id);
  if (screen !== current) return;
  const { session, tiers } = value;
  const delta = Date.parse(value.serverTime) - Date.now();
  const starts = Date.parse(session.saleStartsAt);
  const ends = Date.parse(session.saleEndsAt);
  const available = tiers.find(tier => tier.stock > 0);
  app.innerHTML = `<div class="wrap page">${back('/', '返回演出排期')}
    <div class="detail-grid"><section>
      ${poster(session, session.category)}
      <div class="detail-copy">${eyebrow('PERFORMANCE')}<h1>${text(session.title)}</h1>
        <ul class="fact-list"><li>${icon('pin')} ${text(session.venue)}</li><li>${icon('clock')} ${text(date(session.startsAt))}（北京时间）</li></ul>
        <p class="description">${text(session.summary)}</p>
      </div>
    </section><form class="ticket" aria-labelledby="ticket-heading">
      <h2 id="ticket-heading">选票预约</h2><div class="sale-window"><strong id="countdown" class="countdown"></strong>
        <small>购票时间以北京时间为准</small></div>
      <div class="tier-list" role="group" aria-label="票档">${tiers.map(tier => `<label class="tier">
        <input type="radio" name="tierId" value="${tier.id}" ${tier.id === available?.id ? 'checked' : ''} ${tier.stock < 1 ? 'disabled' : ''}>
        <span><strong>${text(tier.name)}</strong><br><small>${tier.stock ? `余 ${tier.stock} 张` : '已售罄'}</small></span><strong>${yuan(tier.price)}</strong>
      </label>`).join('')}</div>
      <small>每人每场限预约一张。演示预约无需付款。</small>
      <p class="notice" role="alert" hidden></p>
      <button type="submit" class="button primary">${icon('ticket')} <span>立即抢票</span></button>
    </form></div></div>`;
  const form = app.querySelector('.ticket');
  const submit = form.querySelector('button');
  const label = submit.querySelector('span');
  const countdown = form.querySelector('#countdown');
  const notice = form.querySelector('.notice');
  let submitting = false;
  function tick() {
    const now = Date.now() + delta;
    const status = sale(value, now);
    countdown.textContent = now < starts ? '距开票 ' + clock(starts - now)
      : now < ends ? '距售票结束 ' + clock(ends - now) : '售票已结束';
    submit.disabled = submitting || status !== '售票中';
    label.textContent = submitting ? '正在提交…' : status === '售票中' ? '立即抢票' : status;
  }
  const interval = setInterval(tick, 1000);
  cleanup = () => clearInterval(interval);
  tick();
  form.addEventListener('submit', event => {
    event.preventDefault();
    if (submitting) return;
    const tierId = Number(new FormData(form).get('tierId'));
    if (!auth) { openLogin(() => form.isConnected && form.requestSubmit()); return; }
    submitOrder(tierId);
  });
  async function submitOrder(tierId) {
    submitting = true;
    tick();
    notice.hidden = true;
    try {
      const result = await api('/shows/' + id + '/grab', { method: 'POST', body: JSON.stringify({ tierId }) });
      if (screen !== current) return;
      if (result.orderId) {
        navigate('/orders/' + result.orderId);
      } else {
        notice.textContent = ({ SOLD_OUT: '这个票档已售罄，请选择其他票档。', NOT_OPEN: '票务尚未开放，请等待开票。',
          CLOSED: '该场次的售票已经结束。' })[result.status] || '未能预约，请稍后重试。';
        notice.hidden = false;
      }
    } catch (error) {
      if (screen !== current) return;
      notice.textContent = error.message;
      notice.hidden = false;
      if (error.status === 401) openLogin(() => form.isConnected && form.requestSubmit());
    } finally {
      submitting = false;
      tick();
    }
  }
}
function loginPanel(organizer = false) {
  app.querySelector('.login-trigger').addEventListener('click', () => openLogin(route, organizer));
}
const loginButton = '<button class="button primary login-trigger" type="button">登录</button>';
function statusBadge(status) {
  return `<span class="status" data-status="${text(status)}">${text(orderLabels[status])}</span>`;
}
async function orders(current) {
  const data = auth ? await api('/orders') : null;
  if (screen !== current) return;
  app.innerHTML = `<div class="wrap page">${eyebrow('BOX OFFICE')}<h1 class="page-title">我的订单</h1>
    <p class="page-intro">查看预约凭证与抢票结果。</p>
    ${!data ? empty('登录后可查看当前昵称的订单。', loginButton)
    : !data.length ? empty('还没有预约记录。', button('浏览演出', '/'))
    : `<div class="row-list">${data.map(order => `<a class="order-row" href="#/orders/${encodeURIComponent(order.id)}">
      <div><h3>${text(order.title)}</h3><small>${text(order.tier || '等待确认')} ${order.price == null ? '' : yuan(order.price)}</small></div>
      ${statusBadge(order.status)} ${icon('arrow')}</a>`).join('')}</div>`}</div>`;
  if (!auth) loginPanel();
}
async function result(id, current) {
  if (!auth) return orders(current);
  function render(order) {
    const confirmed = order.status === 'CONFIRMED';
    const pending = order.status === 'PENDING';
    app.innerHTML = `<div class="wrap page">${back('/orders', '返回我的订单')}
      <section class="result-sheet" aria-live="polite"><div class="result-top">
        <div class="result-icon">${icon(confirmed ? 'check' : pending ? 'clock' : 'ticket')}</div>
        <h1 class="page-title">${text(orderLabels[order.status])}</h1></div>
        <p class="page-intro">${confirmed ? '已为你保留一个席位。请保存订单编号，入场时出示。'
          : pending ? '抢票请求已受理，正在异步确认席位。离开页面后仍可在我的订单查看结果。'
          : '本次预约未能确认。你可以返回演出页查看余票。'}</p>
        <dl class="result-data"><dt>演出</dt><dd>${text(order.title)}</dd>
          ${order.tier ? `<dt>票档</dt><dd>${text(order.tier)} · ${yuan(order.price)}</dd>` : ''}
          <dt>订单编号</dt><dd>${text(order.id)}</dd></dl>
        ${button(pending || confirmed ? '我的订单' : '返回场次', pending || confirmed ? '/orders' : '/shows/' + order.sessionId, 'outline')}
      </section></div>`;
  }
  let timer;
  let lastStatus;
  cleanup = () => clearTimeout(timer);
  async function poll() {
    try {
      const order = await api('/orders/' + encodeURIComponent(id));
      if (screen !== current) return;
      if (lastStatus !== order.status) render(order);
      lastStatus = order.status;
      if (order.status === 'PENDING') timer = setTimeout(poll, 1200);
    } catch (error) {
      if (screen !== current) return;
      if (error.status === 401) return orders(current);
      showError(error, poll);
    }
  }
  return poll();
}
async function organizer(current) {
  const authorized = auth?.organizer;
  const data = authorized ? await api('/organizer/stats') : null;
  if (screen !== current) return;
  const sum = property => data.tiers.reduce((total, row) => total + row[property], 0);
  app.innerHTML = `<div class="wrap page">${eyebrow('VENUE DESK')}<h1 class="page-title">主办方工作台</h1>
    <p class="page-intro">查看预约确认、票档余量和异步投递积压。</p>
    ${!data ? empty('使用主办方口令登录后即可查看实时票务数据。', loginButton) :
    `<div class="metrics"><article class="metric"><strong>${sum('confirmed')}</strong><span>已确认预约</span></article>
      <article class="metric"><strong>${sum('available')}</strong><span>当前可抢余票</span></article>
      <article class="metric"><strong>${data.dispatchBacklog}</strong><span>待投递请求</span></article></div>
    <div class="table-wrap"><table><thead><tr><th>演出</th><th>票档</th><th>初始配额</th><th>Redis 余票</th><th>数据库余票</th><th>已确认</th></tr></thead>
    <tbody>${data.tiers.map(row => `<tr><td>${text(row.title)}</td><td>${text(row.tier)}</td>
      <td>${row.capacity}</td><td>${row.available}</td><td>${row.databaseStock}</td><td>${row.confirmed}</td></tr>`).join('')}</tbody></table></div>
    <div class="page-intro">更新于 ${text(date(data.serverTime))} <button id="refresh-stats" class="button outline" type="button">刷新数据</button></div>`}</div>`;
  if (!data) loginPanel(true);
  else app.querySelector('#refresh-stats').addEventListener('click', route);
}
function showError(error, retry = route) {
  app.innerHTML = `<div class="wrap page">${empty(error.message, '<button type="button" class="button outline">重试</button>')}</div>`;
  app.querySelector('button').addEventListener('click', retry);
}
async function route() {
  cleanup();
  cleanup = () => {};
  const current = ++screen;
  const path = location.hash.slice(1).split('/').filter(Boolean);
  const nav = path[0] === 'orders' || path[0] === 'organizer' ? path[0] : 'shows';
  document.querySelectorAll('[data-nav]').forEach(link => {
    if (link.dataset.nav === nav) link.setAttribute('aria-current', 'page');
    else link.removeAttribute('aria-current');
  });
  window.scrollTo(0, 0);
  app.focus({ preventScroll: true });
  if (!path.length) return shows();
  app.innerHTML = `<div class="wrap page">${empty('正在载入…')}</div>`;
  try {
    if (path[0] === 'shows' && /^\d+$/.test(path[1])) await detail(path[1], current);
    else if (path[0] === 'orders' && path[1]) await result(path[1], current);
    else if (path[0] === 'orders') await orders(current);
    else if (path[0] === 'organizer') await organizer(current);
    else navigate('/');
  } catch (error) {
    if (screen !== current) return;
    if (error.status === 401 && path[0] === 'orders') await orders(current);
    else if (error.status === 401 && path[0] === 'organizer') await organizer(current);
    else showError(error);
  }
}
updateAuth(auth);
window.addEventListener('hashchange', route);
route();
