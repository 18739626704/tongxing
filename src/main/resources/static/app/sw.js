// Never persist authenticated responses, tiles, credentials or coordinates.
self.addEventListener('fetch', (event) => {
    if (event.request.mode !== 'navigate' || !new URL(event.request.url).pathname.startsWith('/app/')) return;
    event.respondWith(
        fetch(event.request).catch(
            () =>
                new Response(
                    '<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>同行</title><h2>暂时没有网络</h2><p>联网后请重新打开同行，查看最新位置。</p><a href="/app/">重新连接</a>',
                    { headers: { 'Content-Type': 'text/html;charset=utf-8', 'Cache-Control': 'no-store' } },
                ),
        ),
    );
});
