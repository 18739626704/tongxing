'use strict';
const $ = (id) => document.getElementById(id);
const action = (name) => document.querySelector('[data-action="' + name + '"]');
const day = 86400000;
const dateString = (ms) => new Date(ms + 8 * 3600000).toISOString().slice(0, 10);
const clock = (ms) => new Date(ms + 8 * 3600000).toISOString().slice(11, 16);
const time = (ms) => dateString(ms).slice(5) + ' ' + clock(ms);
const distance = (m) => (m < 1000 ? Math.round(m) + ' 米' : (m / 1000).toFixed(1) + ' 公里');
const labels = {
    WIFI: 'Wi-Fi',
    MOBILE: '移动网络',
    OFFLINE: '离线',
    VPN: 'VPN',
    ETHERNET: '有线网络',
    OTHER: '其他网络',
    FAST: '快速移动',
    MOVING: '移动',
    STILL: '静止',
    STOPPED: '停留',
    TRAVELLING: '出行中',
    OFF: '熄屏',
    LOCKED: '锁屏',
    UNLOCKED: '已解锁',
};
const pages = { home: '双人地图', route: '足迹', activity: '动态', chat: '消息', me: '我的' };
let state,
    csrf,
    page = 'home',
    registering = false,
    generation = 0,
    syncId = 0,
    routeId = 0,
    refreshing = false;
let partnerRoute = false,
    feed = [],
    oldest,
    feedId = 0,
    newest,
    toastTimer;
let watch = null,
    pendingFix,
    shareKey,
    lastSent = 0,
    geoId = 0,
    sending = false;

function node(tag, text, style) {
    const el = document.createElement(tag);
    el.textContent = text;
    if (style) el.className = style;
    return el;
}
function btn(label, task, style) {
    const el = node('button', label, style);
    el.type = 'button';
    el.onclick = () => run(el, task);
    return el;
}
function tell(message) {
    clearTimeout(toastTimer);
    if ($('modal').open) {
        $('content').querySelector('.feedback')?.remove();
        $('content').append(node('p', message, 'feedback'));
    } else {
        $('toast').textContent = message;
        $('toast').hidden = false;
        toastTimer = setTimeout(() => ($('toast').hidden = true), 3500);
    }
}
function popup(title, ...children) {
    $('content').replaceChildren(node('h2', title), ...children);
    if (!$('modal').open) $('modal').showModal();
}
function closeModal() {
    $('modal').close();
}
$('close').onclick = closeModal;

function failure(error) {
    if (error.name === 'AbortError') return;
    if (state && (error.status === 401 || (error.status === 403 && !error.business))) {
        signedOut();
        tell('会话已变化，请重新登录');
    } else tell(error.message);
}
async function run(button, task) {
    if (button.disabled) return;
    button.disabled = true;
    try {
        await task();
    } catch (error) {
        failure(error);
    } finally {
        const input = $('date');
        button.disabled =
            (button.dataset.action === 'prev' && input.value <= input.min) ||
            (button.dataset.action === 'next' && input.value >= input.max);
    }
}
async function api(path, method = 'GET', body) {
    const headers = { Accept: 'application/json' };
    if (method !== 'GET') {
        if (!csrf) csrf = await api('/csrf');
        headers[csrf.header] = csrf.token;
        if (body && !(body instanceof URLSearchParams)) {
            headers['Content-Type'] = 'application/json';
            body = JSON.stringify(body);
        }
    }
    const version = generation;
    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), 15000);
    let response, text;
    try {
        response = await fetch('/api' + path, {
            headers,
            method,
            body,
            signal: controller.signal,
            cache: 'no-store',
        });
        text = await response.text();
    } catch {
        throw new Error('网络连接失败，请稍后重试');
    } finally {
        clearTimeout(timeout);
    }
    if (version !== generation) throw new DOMException('expired', 'AbortError');
    let data;
    try {
        data = text ? JSON.parse(text) : null;
    } catch {
        throw new Error('服务器返回异常，请检查服务地址');
    }
    if (!response.ok) {
        if (response.status === 403) csrf = null;
        throw Object.assign(
            new Error(data?.message || (response.status === 401 ? '账号或密码错误' : '操作失败，请刷新重试')),
            { status: response.status, business: !!data?.message },
        );
    }
    return data;
}
function resetPair() {
    closeModal();
    stopGeo();
    maps.clear();
    feed = [];
    oldest = newest = null;
    routeId++;
    feedId++;
    for (const id of ['messages', 'events', 'people', 'actions', 'settings', 'account', 'content'])
        $(id).replaceChildren();
    document.querySelectorAll('.unread').forEach((el) => el.classList.remove('unread'));
    $('send').reset();
}
function signedOut() {
    generation++;
    syncId++;
    refreshing = false;
    resetPair();
    state = csrf = null;
    $('hub').hidden = $('boot').hidden = true;
    $('auth').hidden = $('login').hidden = false;
    $('login').reset();
    $('profile').reset();
    $('password').reset();
    if (registering) $('toggle').click();
}
function form(id, handler) {
    $(id).onsubmit = (event) => {
        event.preventDefault();
        const data = Object.fromEntries(new FormData($(id)));
        run($(id).querySelector('button:not([type=button])'), () => handler(data));
    };
}
$('toggle').onclick = () => {
    registering = !registering;
    $('nickname').hidden = !registering;
    $('enter').textContent = registering ? '注册并登录' : '登录';
    $('toggle').textContent = registering ? '已有账号？直接登录' : '没有账号？注册同行';
    const password = $('login').elements.password;
    password.autocomplete = registering ? 'new-password' : 'current-password';
    password.placeholder = registering ? '10–64 个字符' : '请输入密码';
    password.minLength = registering ? 10 : 1;
};
form('login', async (data) => {
    data.username = data.username.trim();
    if (registering) await api('/register', 'POST', data);
    await api('/login', 'POST', new URLSearchParams({ username: data.username, password: data.password }));
    csrf = null;
    $('login').reset();
    await refresh();
});
function openPage(next) {
    page = next;
    maps.stop();
    $('title').textContent = pages[next];
    for (const name of Object.keys(pages)) $(name).hidden = name !== page;
    for (const button of document.querySelectorAll('[data-page]')) {
        if (button.dataset.page === page) {
            button.setAttribute('aria-current', 'page');
            button.classList.remove('unread');
        } else button.removeAttribute('aria-current');
    }
    $('pages').scrollTop = 0;
    if (page === 'home') renderHome(true);
    if (page === 'route') loadRoute().catch(failure);
    if (page === 'chat' || page === 'activity') renderFeed(true);
    if (page === 'me') renderMe();
}
async function refresh() {
    refreshing = true;
    const id = ++syncId;
    try {
        if (!csrf) csrf = await api('/csrf');
        const data = await api('/overview');
        if (id !== syncId) return;
        const changed = !state || state.pairId !== data.pairId;
        if (state && dateString(state.serverTime) !== dateString(data.serverTime)) {
            if ($('date').value === dateString(state.serverTime)) $('date').value = dateString(data.serverTime);
            if (!changed && page === 'route') queueMicrotask(() => loadRoute().catch(failure));
        }
        const withdrawn = state?.partner?.sharing && !data.partner?.sharing;
        if (changed) resetPair();
        state = data;
        $('hub').hidden = false;
        $('auth').hidden = $('offline').hidden = true;
        if (!data.self.sharing && shareKey && !sending) stopGeo();
        if (withdrawn) {
            feed = [];
            oldest = null;
            $('events').replaceChildren();
            $('messages').replaceChildren();
            closeModal();
            maps.clear();
            routeId++;
            if (page === 'route') loadRoute().catch(failure);
        }
        if (changed) {
            $('date').value = dateString(data.serverTime);
            partnerRoute = !!data.partner?.sharing;
            $('profile').elements.displayName.value = data.self.displayName;
            openPage('home');
        } else if (page === 'home') renderHome(false);
        else if (page === 'me') renderMe();
        if (data.pairId) await readFeed();
    } catch (error) {
        if (id !== syncId || error.name === 'AbortError') return;
        if (state && ![401, 403].includes(error.status)) {
            $('offline').hidden = false;
            return;
        }
        if (!state) {
            signedOut();
            if (![401, 403].includes(error.status)) tell(error.message);
        } else failure(error);
    } finally {
        if (id === syncId) refreshing = false;
    }
}
function freshness(s) {
    if (!s.sharing) return s.locationUnavailable ? '定位不可用' : '未共享';
    const p = s.lastLocation;
    if (!p) return '等待定位';
    const age = Math.floor((state.serverTime - p.recordedAt) / 60000);
    return age < 1 ? '刚刚更新' : age < 15 ? age + ' 分钟前' : '上次 ' + time(p.recordedAt);
}
function renderHome(force) {
    const { self, partner } = state;
    const list = $('people');
    const actions = $('actions');
    list.replaceChildren();
    actions.replaceChildren();
    if (!partner) {
        list.append(node('h2', '你好，' + self.displayName), node('p', '邀请对方绑定，一起查看位置与足迹。'));
        actions.append(btn('生成邀请码', invite, 'primary'), btn('输入邀请码', pair));
        return;
    }
    [self, partner].forEach((s, i) => {
        if (i) {
            const p = node('p', '');
            const a = self.lastLocation,
                b = partner.lastLocation;
            if (a && b && Math.max(a.accuracy, b.accuracy) <= 100) {
                p.append(
                    node(
                        'strong',
                        distance(L.latLng(a.latitude, a.longitude).distanceTo([b.latitude, b.longitude])),
                    ),
                    state.serverTime - Math.min(a.recordedAt, b.recordedAt) > 120000 ? '上次距离' : '相距',
                );
            } else p.append('♡');
            list.append(p);
        }
        const button = btn('', () => person(i), 'person');
        const col = node('span', '');
        col.append(node('strong', i ? s.displayName : '我'), node('small', freshness(s)));
        button.append(node('b', i ? Array.from(s.displayName)[0] : '我', 'avatar' + (i ? ' other' : '')), col);
        list.append(button);
    });
    actions.append(
        btn(
            watch != null ? '停止网页定位' : self.sharing ? '用此设备定位' : '共享我的位置',
            watch != null ? stopWeb : startWeb,
            'primary',
        ),
        btn('报平安', () => checkIn('ARRIVED')),
    );
    if (!self.lastLocation && !partner.lastLocation) actions.append(btn('求助', sos, 'danger'));
    maps.show(state, force);
}
function amap(p) {
    const link = node('a', '在高德地图查看', 'link');
    link.target = '_blank';
    link.rel = 'noopener noreferrer';
    link.href =
        'https://uri.amap.com/marker?position=' +
        p.longitude +
        ',' +
        p.latitude +
        '&coordinate=wgs84&name=同行位置&src=tongxing';
    return link;
}
function person(i) {
    const s = i ? state.partner : state.self;
    const p = s.lastLocation;
    const items = [node('p', freshness(s))];
    if (p) {
        maps.focus(p);
        items.push(
            node(
                'p',
                time(p.recordedAt) +
                    ' · 精度约 ' +
                    Math.round(p.accuracy) +
                    ' 米' +
                    (p.battery >= 0 ? ' · ' + p.battery + '%' + (p.charging ? ' 充电中' : '') : ''),
            ),
            amap(p),
        );
    }
    if (s.device)
        items.push(
            node(
                'p',
                [
                    s.device.model,
                    s.device.wifiName || labels[s.device.network],
                    labels[s.device.motion],
                    time(s.device.updatedAt),
                ]
                    .filter(Boolean)
                    .join(' · '),
            ),
        );
    if (s.liveScreen) items.push(node('p', labels[s.liveScreen.state] + ' · ' + time(s.liveScreen.updatedAt)));
    if (s.screenMinutes != null) items.push(node('p', s.screenDate + ' 亮屏 ' + s.screenMinutes + ' 分钟'));
    if (s.journey) items.push(node('p', labels[s.journey.state] + ' · ' + time(s.journey.since) + ' 起'));
    if (i && s.appUsageEnabled)
        items.push(
            btn('查看应用时长', async () => {
                const data = await api('/app-usage');
                popup(
                    '应用时长',
                    node('p', data?.date || '暂无数据'),
                    ...(data?.apps || []).map((a) =>
                        node('p', a.name + ' · ' + Math.ceil(a.seconds / 60) + ' 分钟'),
                    ),
                );
            }),
        );
    items.push(
        btn('查看足迹', () => {
            closeModal();
            partnerRoute = !!i;
            openPage('route');
        }),
    );
    popup(s.displayName, ...items);
}
async function invite() {
    const data = await api('/invite', 'POST');
    popup(
        '邀请对方',
        node('h2', data.code),
        node('p', '请把邀请码私下发给对方，有效至 ' + clock(data.expiresAt)),
        btn(
            '复制邀请码',
            async () => {
                await navigator.clipboard.writeText(data.code);
                tell('已复制');
            },
            'primary',
        ),
    );
}
function pair() {
    const input = node('input', '');
    input.placeholder = '16 位邀请码';
    input.maxLength = 16;
    popup(
        '绑定同行',
        input,
        btn(
            '确认绑定',
            async () => {
                await api('/pair', 'POST', { code: input.value.trim() });
                closeModal();
                await refresh();
            },
            'primary',
        ),
    );
}
function stopGeo() {
    geoId++;
    if (watch != null) navigator.geolocation.clearWatch(watch);
    watch = pendingFix = shareKey = null;
    lastSent = 0;
    $('gps').textContent = '';
}
function stopWeb() {
    stopGeo();
    renderHome(false);
    tell('此网页已停止定位。账号级共享可在“我的”暂停。');
}
async function startWeb() {
    if (watch != null) return;
    if (!navigator.geolocation || !window.isSecureContext) return tell('请通过 HTTPS 在支持定位的浏览器打开');
    if (
        state.self.sharing &&
        !confirm('账号已开启位置共享。如果安卓端正在记录，请勿同时使用。确定用此网页上报位置？')
    )
        return;
    const pairId = state.pairId;
    const id = ++geoId;
    $('gps').textContent = '正在获取位置…';
    const onError = (error) => {
        if (id !== geoId) return;
        if (error.code === 1) {
            stopGeo();
            renderHome(false);
        }
        $('gps').textContent =
            error.code === 1 ? '没有定位权限，请在浏览器中允许定位' : '信号较弱，正在等待新位置';
    };
    watch = navigator.geolocation.watchPosition(
        (fix) => {
            if (id !== geoId || document.hidden) return;
            const { accuracy } = fix.coords;
            if (accuracy > 100 || Date.now() - fix.timestamp > 60000) {
                $('gps').textContent = '等待更准确的位置 · 当前误差约 ' + Math.round(accuracy) + ' 米';
                return;
            }
            pendingFix = { fix, id, pairId, key: crypto.randomUUID() };
            uploadFix();
        },
        onError,
        { enableHighAccuracy: true, timeout: 25000, maximumAge: 0 },
    );
    renderHome(false);
}
async function uploadFix() {
    if (!pendingFix) return;
    const { fix, id, pairId, key } = pendingFix;
    if (id !== geoId || sending || document.hidden || Date.now() - lastSent < 7000) return;
    const { latitude, longitude, accuracy } = fix.coords;
    if (Date.now() - fix.timestamp > 60000) {
        pendingFix = null;
        return;
    }
    sending = true;
    try {
        if (!shareKey) {
            const result = await api('/sharing', 'PUT', { enabled: true, pairId });
            if (id !== geoId) return;
            shareKey = result.shareKey;
        }
        await api('/positions', 'POST', {
            id: key,
            shareKey,
            latitude,
            longitude,
            accuracy,
            battery: -1,
            charging: false,
            recordedAt: Math.trunc(fix.timestamp),
            useSavedNames: true,
        });
        if (id !== geoId) return;
        if (pendingFix?.key === key) pendingFix = null;
        lastSent = Date.now();
        $('gps').textContent = '网页定位中 · ' + clock(lastSent) + ' 更新 · 锁屏后暂停';
        await refresh();
    } catch (error) {
        if (id !== geoId) return;
        if (error.status === 409 || error.status === 400) {
            stopGeo();
            await refresh();
        } else $('gps').textContent = '本次定位未上传，请检查网络';
        failure(error);
    } finally {
        sending = false;
    }
}

async function loadRoute() {
    const id = ++routeId;
    maps.reset();
    const input = $('date');
    input.min = dateString(state.serverTime - 30 * day);
    input.max = dateString(state.serverTime);
    action('prev').disabled = input.value <= input.min;
    action('next').disabled = input.value >= input.max;
    action('self').setAttribute('aria-pressed', !partnerRoute);
    action('partner').setAttribute('aria-pressed', partnerRoute);
    if (!input.value || !input.validity.valid) return ($('quality').textContent = '请选择近 30 天的日期');
    if (!state.partner) return ($('quality').textContent = '绑定后可查看足迹');
    if (partnerRoute && !state.partner.sharing) return ($('quality').textContent = '对方已暂停位置共享');
    const start = Date.parse(input.value + 'T00:00:00+08:00');
    const end = Math.min(start + day, state.serverTime + 1);
    $('quality').textContent = '正在读取足迹…';
    const raw = [];
    async function collect(from, to) {
        const batch = await api('/positions?' + new URLSearchParams({ partner: partnerRoute, from, to }));
        if (routeId !== id) return;
        if (batch.length === 7500 && to - from > 1000) {
            const half = Math.floor((from + to) / 2);
            await collect(from, half);
            if (routeId === id) await collect(half, to);
        } else raw.push(...batch);
    }
    try {
        await collect(start, end);
        if (routeId === id) maps.draw(raw);
    } catch (error) {
        if (routeId === id) {
            $('quality').textContent = '读取失败，请刷新重试';
            throw error;
        }
    }
}
function shift(n) {
    $('date').value = dateString(Date.parse($('date').value + 'T00:00:00+08:00') + n * day);
    return loadRoute();
}
$('date').onchange = () => loadRoute().catch(failure);
$('seek').oninput = () => {
    maps.stop();
    maps.seek(+$('seek').value);
};
async function readFeed(earlier = false) {
    const id = ++feedId;
    const data = await api('/feed' + (earlier ? '?before=' + oldest : ''));
    if (feedId !== id || data.pairId !== state?.pairId) return;
    const list = data.events;
    if (earlier) {
        feed.push(...list);
    } else {
        const first = list[0]?.id;
        for (const event of list) {
            if (event.id <= newest || !event.incoming || !newest) continue;
            const dest = event.kind === 'MESSAGE' ? 'chat' : 'activity';
            if (page !== dest) document.querySelector('[data-page="' + dest + '"]').classList.add('unread');
            if (event.kind === 'SOS') tell('收到求助，请查看动态');
        }
        newest = first || -1;
        const tail =
            list.length === 80 && feed.some((e) => e.id === list.at(-1).id)
                ? feed.filter((e) => e.id < list.at(-1).id)
                : [];
        if (tail.length && JSON.stringify(list) === JSON.stringify(feed.slice(0, 80))) return;
        if (!tail.length && JSON.stringify(list) === JSON.stringify(feed)) return;
        feed = list.concat(tail);
    }
    if (earlier || feed.length === list.length) oldest = list.length === 80 ? list.at(-1).id : null;
    renderFeed(false, earlier);
}
function renderFeed(force, earlier = false) {
    const chat = page === 'chat';
    if (!chat && page !== 'activity') return;
    const items = feed.filter((e) =>
        chat ? ['MESSAGE', 'CHECK_IN', 'SOS'].includes(e.kind) : e.kind !== 'MESSAGE',
    );
    const list = $(chat ? 'messages' : 'events');
    const scroll = $('pages');
    const previous = scroll.scrollHeight;
    const bottom = previous - scroll.scrollTop - scroll.clientHeight < 70;
    list.replaceChildren();
    const more = btn('加载更早记录', () => readFeed(true));
    if (oldest && chat) list.append(more);
    for (const e of chat ? items.reverse() : items) {
        const text = ['NETWORK', 'MOTION'].includes(e.kind) ? labels[e.text] || e.text : e.text;
        const row = node('div', '', chat ? 'bubble' + (e.incoming ? '' : ' mine') : 'entry');
        const meta = (e.incoming ? e.sender : '我') + ' · ' + time(e.createdAt);
        if (!chat) row.append(node('small', meta));
        row.append(node('span', text));
        if (chat) row.append(node('small', meta));
        if (e.kind === 'SOS') {
            row.classList.add('sos');
            if (e.hasLocation)
                row.append(
                    btn('查看求助位置', async () => {
                        const p = await api('/sos/' + e.id);
                        popup(
                            '求助位置',
                            node('p', time(p.recordedAt) + ' · 精度约 ' + Math.round(p.accuracy) + ' 米'),
                            amap(p),
                        );
                    }),
                );
            if (e.incoming && !e.viewedAt && state.serverTime - e.createdAt < day) {
                row.append(
                    btn('告诉对方我已看到', async () => {
                        await api('/sos/' + e.id + '/receipt', 'PUT', { viewed: true });
                        await readFeed();
                    }),
                );
            } else row.append(node('p', e.viewedAt ? '已查看' : e.receivedAt ? '已送达' : '暂无回执'));
        }
        list.append(row);
    }
    if (!items.length) list.append(node('p', state.partner ? '暂无' + pages[page] : '请先在地图页绑定对方'));
    if (!chat && oldest) list.append(more);
    if (chat && earlier) scroll.scrollTop += scroll.scrollHeight - previous;
    else if (chat && (force || bottom)) scroll.scrollTop = scroll.scrollHeight;
}
form('send', async ({ text }) => {
    if (!text.trim()) return;
    await api('/messages', 'POST', { text: text.trim() });
    $('send').reset();
    await readFeed();
    $('pages').scrollTop = $('pages').scrollHeight;
});
async function checkIn(kind) {
    await api('/check-ins', 'POST', { kind });
    tell('报平安已发送');
    await readFeed();
}
function sos() {
    if (!state.partner) return tell('请先绑定对方');
    const requestId = crypto.randomUUID();
    popup(
        '向对方求助？',
        node('p', '会附带可用的近 5 分钟共享位置。对方可能未及时看到，紧急情况请直接拨打当地紧急电话。'),
        btn(
            '确认发送求助',
            async () => {
                await api('/sos/requests', 'POST', { requestId, includeLocation: true });
                closeModal();
                tell('已提交求助，请留意回执');
                openPage('activity');
                await readFeed();
            },
            'danger',
        ),
    );
}
async function places() {
    if (!state.partner) return tell('请先绑定对方');
    const list = await api('/saved-places');
    const rows = [node('p', '选择地点后可接收对方的到达动态，依赖对方持续共享位置。')];
    for (const item of list) {
        const row = node('div', '', 'entry');
        row.append(
            node('strong', item.name),
            amap(item),
            node('p', !item.watching ? '未设提醒' : item.armed ? '等待到达' : '等待对方离开范围'),
            btn(item.watching ? '取消提醒' : '到达时提醒我', async () => {
                await api('/saved-places/' + item.id + '/watch', 'PUT', { enabled: !item.watching });
                await places();
            }),
            btn(
                '删除地点',
                async () => {
                    if (!confirm('确定删除这个常用地点？')) return;
                    await api('/saved-places/' + item.id, 'DELETE');
                    await places();
                },
                'danger',
            ),
        );
        rows.push(row);
    }
    const input = node('input', '');
    input.placeholder = '地点名称，如家、公司';
    input.maxLength = 40;
    const point = state.self.lastLocation;
    if (point)
        rows.push(
            node('p', '保存我的上次位置 · ' + time(point.recordedAt)),
            input,
            btn(
                '保存地点',
                async () => {
                    const name = input.value.trim();
                    if (!name) return tell('请输入地点名称');
                    await api('/saved-places', 'POST', {
                        name,
                        point: { latitude: point.latitude, longitude: point.longitude },
                    });
                    await places();
                },
                'primary',
            ),
        );
    else rows.push(node('p', '共享位置后可以保存自己的位置'));
    popup('常用地点', ...rows);
}
function renderMe() {
    $('account').replaceChildren(
        node('h2', state.self.displayName),
        node('p', state.partner ? '同行伙伴 · ' + state.partner.displayName : '暂未绑定'),
    );
    const settings = $('settings');
    settings.replaceChildren(btn('常用地点与提醒', places));
    if (state.self.sharing)
        settings.append(
            btn('暂停账号位置共享', async () => {
                if (!confirm('所有设备将停止共享，部分设备状态与到达提醒也会重置。确定暂停？')) return;
                stopGeo();
                await api('/sharing', 'PUT', { pairId: state.pairId, enabled: false });
                await refresh();
            }),
        );
    if (state.partner)
        settings.append(
            btn(
                '解除绑定',
                async () => {
                    if (!confirm('解除绑定将永久删除双方本次绑定下的足迹、对话和常用地点，确定继续？')) return;
                    await api('/pair', 'DELETE');
                    resetPair();
                    await refresh();
                },
                'danger',
            ),
        );
    else settings.append(btn('去绑定', () => openPage('home')));
}
form('profile', async (data) => {
    await api('/account/profile', 'PUT', data);
    await refresh();
    tell('昵称已更新');
});
form('password', async (data) => {
    await api('/account/password', 'PUT', data);
    signedOut();
    tell('密码已修改，请重新登录');
});
const actions = {
    refresh: async () => {
        maps.retry();
        await refresh();
        if (page === 'route' && state) await loadRoute();
    },
    fit: maps.fit,
    play: maps.play,
    prev: () => shift(-1),
    next: () => shift(1),
    self: () => {
        partnerRoute = false;
        return loadRoute();
    },
    partner: () => {
        partnerRoute = true;
        return loadRoute();
    },
    arrive: () => checkIn('ARRIVED'),
    leave: () => checkIn('HEADING_OUT'),
    sos,
    places,
    remind: async () => {
        await api('/reminders', 'POST');
        tell('休息提醒已发送');
        await readFeed();
    },
    logout: async () => {
        await api('/logout', 'POST');
        signedOut();
    },
    terms: () =>
        popup(
            '用户协议与隐私说明',
            node('p', '请仅与双方自愿绑定的亲友使用。邀请码仅交给指定对象，绑定后可互发消息。'),
            node(
                'p',
                '主动共享并授权后，网页在前台向此服务器发送位置、精度和时间。绑定对象可查看共享的足迹。可停止网页定位，或在“我的”暂停账号共享。',
            ),
            node(
                'p',
                '服务器按 30 天保留规则清理轨迹和动态。自托管管理员可查看留存的轨迹、设备状态和对话，访问会记入操作日志。解除绑定会删除本次绑定的足迹、消息和地点。',
            ),
            node(
                'p',
                '地图向 OpenStreetMap 请求所见区域的底图。选择高德查看时会向高德传递该坐标。消息仅在打开网页时刷新，求助不能替代报警。',
            ),
        ),
};
for (const el of document.querySelectorAll('[data-action]'))
    el.onclick = () => run(el, actions[el.dataset.action]);
for (const el of document.querySelectorAll('[data-page]')) el.onclick = () => openPage(el.dataset.page);
document.addEventListener('visibilitychange', () => {
    if (document.hidden) {
        maps.stop();
        pendingFix = null;
    } else if (state) refresh();
});
window.addEventListener('online', () => {
    if (state) {
        maps.retry();
        refresh();
        uploadFix();
    }
});
setInterval(() => {
    if (pendingFix && navigator.onLine) uploadFix();
}, 8000);
window.addEventListener('pagehide', () => {
    stopGeo();
    maps.stop();
});
window.addEventListener('pageshow', (event) => {
    if (event.persisted) location.reload();
});
setInterval(() => {
    if (!document.hidden && state && !refreshing) refresh();
}, 12000);
if ('serviceWorker' in navigator) navigator.serviceWorker.register('/app/sw.js').catch(() => {});
refresh();
