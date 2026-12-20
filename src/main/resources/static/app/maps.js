'use strict';
const maps = (() => {
    const coords = (p) => [p.latitude, p.longitude];
    let live,
        pins,
        track,
        paths,
        cursor,
        timer,
        fixes = [],
        bounds,
        fitted;
    function create(id) {
        const map = L.map(id, { zoomControl: false, attributionControl: false });
        L.control.attribution({ prefix: false }).addTo(map);
        L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
            maxZoom: 19,
            attribution:
                '© <a href="https://www.openstreetmap.org/copyright" target="_blank" rel="noopener">OpenStreetMap</a>',
        })
            .addTo(map)
            .on('tileerror', () => {
                if (id === 'map') $('tiles').hidden = false;
                else if (!$('quality').textContent.includes('底图')) $('quality').append(' · 底图不完整');
            });
        return map;
    }
    function fit() {
        if (!live || !bounds?.isValid()) return;
        live.invalidateSize().fitBounds(bounds, {
            maxZoom: 16,
            paddingTopLeft: [38, 100],
            paddingBottomRight: [38, 70],
            animate: false,
        });
    }
    function show(data, force) {
        const entries = [data.self, data.partner].map((s) => s?.lastLocation);
        const points = entries.filter(Boolean).map(coords);
        $('map').hidden = !points.length;
        if (!points.length) {
            pins?.clearLayers();
            fitted = null;
            bounds = null;
            return;
        }
        if (!live) {
            live = create('map');
            pins = L.layerGroup().addTo(live);
        }
        live.invalidateSize();
        pins.clearLayers();
        bounds = L.latLngBounds(points);
        entries.forEach((p, i) => {
            if (!p) return;
            const label = i ? '对方' : '我';
            const pin = node('span', '', i ? 'pin other' : 'pin');
            pin.append(node('b', i ? 'TA' : '我'));
            const icon = L.divIcon({
                html: pin,
                className: '',
                iconSize: [40, 40],
                iconAnchor: [20, i ? -6 : 46],
            });
            L.circle(coords(p), {
                radius: Math.min(500, p.accuracy),
                color: i ? '#db4971' : '#6549d9',
                weight: 1,
                fillOpacity: 0.09,
            }).addTo(pins);
            L.marker(coords(p), { icon, title: label })
                .addTo(pins)
                .on('click', () => person(i));
        });
        const key = entries.map(Boolean).join();
        if (force || key !== fitted) fit();
        fitted = key;
    }
    function focus(p) {
        if (live && p) live.setView(coords(p), 16);
    }
    function stop() {
        clearInterval(timer);
        timer = null;
        action('play').textContent = '回放';
    }
    function reset() {
        stop();
        paths?.clearLayers();
        fixes = [];
        $('timeline').replaceChildren();
        $('track').hidden = $('playbar').hidden = true;
        $('quality').textContent = '';
    }
    function seek(index) {
        if (!fixes[index]) return;
        $('seek').value = index;
        $('stamp').textContent = clock(fixes[index].recordedAt);
        cursor.setLatLng(coords(fixes[index]));
        track.panInside(coords(fixes[index]), { padding: [25, 25], animate: false });
    }
    function play() {
        if (timer) return stop();
        if (+$('seek').value === fixes.length - 1) seek(0);
        action('play').textContent = '暂停';
        timer = setInterval(() => {
            const next = Math.min(fixes.length - 1, +$('seek').value + Math.ceil(fixes.length / 500));
            seek(next);
            if (next === fixes.length - 1) stop();
        }, 120);
    }
    function draw(raw) {
        const result = adminRouteTimeline.process(raw);
        fixes = result.fixes;
        if (!fixes.length) {
            $('quality').textContent = raw.length ? '当日定位精度不足，无法绘制轨迹' : '当天还没有位置记录';
            return;
        }
        const meters = result.parts.reduce((sum, x) => sum + x.meters, 0);
        $('quality').textContent =
            '约 ' +
            distance(meters) +
            ' · ' +
            fixes.length +
            ' 个有效点 · ' +
            result.parts.filter((x) => x.kind === 'gap').length +
            ' 段中断';
        $('track').hidden = false;
        $('playbar').hidden = fixes.length < 2;
        if (!track) {
            track = create('track');
            paths = L.layerGroup().addTo(track);
        }
        track.invalidateSize().fitBounds(fixes.map(coords), { padding: [32, 36], maxZoom: 16, animate: false });
        const names = { moving: '移动', stopped: '停留', gap: '定位中断', uncertain: '记录不足' };
        for (const part of result.parts) {
            const path = fixes.slice(part.first, part.last + 1).map(coords);
            if (part.kind === 'moving') L.polyline(path, { color: '#6648dc', weight: 5 }).addTo(paths);
            if (part.kind === 'stopped') L.circleMarker(path[0], { radius: 7, color: '#e44575' }).addTo(paths);
            const button = btn(
                names[part.kind] +
                    ' · ' +
                    (part.to - part.from < 60000
                        ? '不足 1 分钟'
                        : Math.floor((part.to - part.from) / 60000) + ' 分钟'),
                () => {
                    stop();
                    track.fitBounds(path, { padding: [30, 30], maxZoom: 17, animate: false });
                    seek(part.first);
                    $('track').scrollIntoView({ block: 'nearest' });
                },
                'segment ' + part.kind,
            );
            button.append(node('small', clock(part.from) + ' – ' + clock(part.to)));
            $('timeline').append(button);
        }
        const marker = (p, color, label) =>
            L.circleMarker(coords(p), { radius: 8, color: 'white', fillColor: color, fillOpacity: 1 })
                .bindTooltip(label, { permanent: true, direction: label === '起点' ? 'top' : 'bottom' })
                .addTo(paths);
        if (fixes.length > 1) marker(fixes.at(-1), '#e44575', '终点');
        marker(fixes[0], '#6744d9', fixes.length === 1 ? '位置' : '起点');
        cursor = L.circleMarker(coords(fixes[0]), { radius: 11, color: '#382879', fillOpacity: 0.2 }).addTo(
            paths,
        );
        $('seek').max = fixes.length - 1;
        seek(0);
    }
    function clear() {
        $('map').hidden = true;
        reset();
        live?.remove();
        track?.remove();
        live = track = paths = pins = cursor = bounds = fitted = null;
        $('tiles').hidden = true;
    }
    function retry() {
        if (!$('tiles').hidden && !$('home').hidden) {
            $('tiles').hidden = true;
            live?.eachLayer((layer) => {
                if (layer instanceof L.TileLayer) layer.redraw();
            });
        }
        if (!$('route').hidden && $('quality').textContent.includes('底图')) {
            track?.eachLayer((layer) => {
                if (layer instanceof L.TileLayer) layer.redraw();
            });
        }
    }
    return { show, fit, focus, play, stop, seek, draw, reset, clear, retry };
})();
