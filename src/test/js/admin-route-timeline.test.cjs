const assert = require('node:assert/strict');
const fs = require('node:fs');
const test = require('node:test');
const vm = require('node:vm');

const source = fs.readFileSync(require.resolve('../../main/resources/static/admin/route-timeline.js'), 'utf8');
const {process} = vm.runInNewContext(source + '\nadminRouteTimeline;');
const fix = (minutes, latitude = 34.75, accuracy = 8) => ({
    latitude, longitude: 113.64, accuracy, recordedAt: 1_700_000_000_000 + minutes * 60_000
});

test('small drift and an isolated jump remain at the same stop', () => {
    const route = process([fix(0), fix(1, 34.7502), fix(2, 34.76), fix(3), fix(4), fix(5)]);
    assert.equal(route.parts.length, 1);
    assert.equal(route.parts[0].kind, 'stopped');
    assert.equal(route.fixes.every(point => point.latitude === 34.75), true);
});

test('confirmed movement remains visible and a missing interval is separate', () => {
    const route = process([fix(0), fix(1, 34.752), fix(2, 34.754), fix(7, 34.76)]);
    assert.equal(route.parts[0].kind, 'moving');
    assert.ok(route.parts[0].meters > 200);
    assert.equal(route.parts[1].kind, 'uncertain');
    assert.equal(route.parts[2].kind, 'gap');
});

test('low accuracy and duplicate timestamps never become movement', () => {
    const route = process([fix(0), fix(1, 34.76, 200), fix(0, 34.76), fix(2)]);
    assert.equal(route.fixes.length, 2);
    assert.equal(route.parts[0].kind, 'uncertain');
});

test('a five-second walking trace preserves a corner and one trip', () => {
    const raw = Array.from({length: 121}, (_, i) => ({
        ...fix(i / 12, 34.75 + Math.min(i, 60) * 0.00006),
        longitude: 113.64 + Math.max(0, i - 60) * 0.000075
    }));
    const trips = process(raw).parts.filter(part => part.kind === 'moving');
    assert.equal(trips.length, 1);
    assert.ok(trips[0].meters > 750 && trips[0].meters < 850);
    assert.ok(trips[0].to - trips[0].from >= 570_000);
});

test('a cycling trace stays separate across a real outage', () => {
    const raw = Array.from({length: 160}, (_, i) => fix(i / 12 + (i >= 80 ? 6 : 0), 34.75 + i * 0.000225));
    const parts = process(raw).parts;
    assert.equal(parts.filter(p => p.kind === 'moving').length, 2);
    assert.equal(parts.filter(p => p.kind === 'gap').length, 1);
    assert.ok(parts.reduce((sum, part) => sum + part.meters, 0) > 3800);
});

test('a confirmed fix after a bad initial position starts a new leg without charging for a jump', () => {
    const raw = [fix(0, 34.70, 80), ...Array.from({length: 11}, (_, i) => fix((i + 1) / 30, 34.75 + i * .00016))];
    const result = process(raw);
    assert.equal(result.parts[0].kind, 'gap');
    assert.equal(result.parts[1].kind, 'moving');
    assert.ok(result.parts[1].meters > 170 && result.parts[1].meters < 190);
    assert.equal(result.fixes.at(-1).latitude, raw.at(-1).latitude);
});

test('a lone jump at the end cannot invent a trip', () => {
    const result = process([fix(0), fix(.05), fix(.10, 34.751)]);
    assert.equal(result.fixes.at(-1).latitude, 34.75);
    assert.ok(result.parts.every(p => p.meters === 0));
});
