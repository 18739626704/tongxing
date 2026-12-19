package app.tongxing.mobile;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

public final class LocationSharing extends Service implements LocationListener {
    static final String CONNECT = "app.tongxing.mobile.CONNECT";
    static final String ACCOUNT = "account";
    static final String PAIR = "pair";
    private static volatile boolean connecting;
    private String enablePair;
    private boolean handshakePending;
    private boolean destroyed;
    static boolean active() { return running || connecting; }
    static final String KEY = "share_key";
    static final String RESTORE = "app.tongxing.mobile.RESTORE_LOCATION";
    static final String STOP = "app.tongxing.mobile.STOP";
    private static final String CHANNEL = "location_sharing";
    private static volatile long lastStored;
    private static volatile long lastConfirmed;
    private static volatile int rejected;
    private static volatile int recoveries;
    private static volatile String source = "";
    private static volatile long lastSample;
    private static volatile int accuracyMeters;
    private static volatile int backlog;
    private static volatile long requestMs;
    private long lastFreshAttempt;
    private long nextAttempt;
    private long recoveryUntil;
    private long nextRecovery;
    private long lastGoodSignal;
    private float previousAccuracy;
    private static String age(long now, long when) {
        if (when == 0) return "等待首次更新";
        long seconds = Math.max(0, now - when) / 1000;
        return seconds < 60 ? seconds + " 秒前" : seconds / 60 + " 分钟前";
    }

    static String diagnostics() {
        if (connecting) return "正在确认共享会话 · 断网时自动重试";
        if (!running) return "当前未运行定位服务";
        long now = SystemClock.elapsedRealtime();
        String signal = lastSample == 0 ? "等待信号" : source + " · 估计误差 " + accuracyMeters + " 米";
        return "系统定位  " + age(now, lastSample) + "\n" + signal
                + "\n当前请求间隔 " + requestMs / 1000 + " 秒"
                + "\n最近有效点  " + age(now, latestUsable)
                + "\n最近入队  " + age(now, lastStored)
                + "\n上次上传成功  " + age(now, lastConfirmed)
                + "\n待上传  " + backlog + " 个点  ·  服务端拒收 " + rejected + " 个点"
                + "\n本次信号重试  " + recoveries + " 次";
    }

    private long providerInterval(long now) {
        long automatic = cadence.providerInterval(now);
        return now < recoveryUntil ? Math.min(3_000, automatic) : automatic;
    }

    private final LocationCadence cadence = new LocationCadence();
    private final FixWindow fixes = new FixWindow();
    private boolean listeningForSteps;
    private static volatile boolean running;
    private static volatile long lastUploadAt;
    private final Runnable retryProviders = this::subscribe;

    private static volatile boolean uploadDelayed;
    private static volatile long latestUsable;
    private static volatile long startedAt;

    static boolean waitingForSignal() {
        return running && SystemClock.elapsedRealtime() - Math.max(startedAt, latestUsable) > 120_000;
    }
    static boolean uploadDelayed() { return uploadDelayed; }

    static long requestedIntervalMs() { return requestMs; }
    static boolean running() { return running; }
    static long lastUploadAt() { return lastUploadAt; }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private PendingPositions pending;
    private String sharingAccount;
    private String restoringAccount;
    private final Runnable retryRestore = this::restore;
    private final Runnable providerWatchdog = this::checkProviders;
    private long lastProviderFix;
    private long lastAccurateGps;
    private long requestedInterval;

    private void adjustSampling() {
        if (requestedInterval != providerInterval(SystemClock.elapsedRealtime())) subscribe();
    }
    private LocationManager locations;
    private volatile String shareKey;
    private boolean uploading;
    private long lastUsageReport;
    private long lastAppUsageReport;
    private final ExecutorService notifications = Executors.newSingleThreadExecutor();
    private final Runnable pollFeed = new Runnable() {
        @Override public void run() {
            notifications.execute(() -> {
                reportScreen();
                try { CompanionNotifications.poll(LocationSharing.this); }
                catch (Exception ignored) { /* Retry independently. */ }
                main.post(() -> {
                    if (shareKey == null) return;
                    syncStepSensor();
                    main.postDelayed(this, 20_000);
                });
            });
        }
    };
    private final android.hardware.SensorEventListener stepListener = new android.hardware.SensorEventListener() {
        @Override public void onSensorChanged(android.hardware.SensorEvent event) {
            if (shareKey == null) return;
            long now = SystemClock.elapsedRealtime();
            long at = event.timestamp / 1_000_000L;
            if (at < startedAt || at > now || now - at > 30_000) return;
            cadence.step(at);
            adjustSampling();
        }

        @Override public void onAccuracyChanged(android.hardware.Sensor sensor, int accuracy) {}
    };

    @SuppressLint("MissingPermission")
    private void syncStepSensor() {
        boolean allowed = android.os.Build.VERSION.SDK_INT < 29
                || checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED;
        if (allowed == listeningForSteps) return;
        var manager = getSystemService(android.hardware.SensorManager.class);
        if (!allowed) {
            manager.unregisterListener(stepListener);
            listeningForSteps = false;
            return;
        }
        var sensor = manager.getDefaultSensor(android.hardware.Sensor.TYPE_STEP_DETECTOR);
        if (sensor != null) {
            try {
                listeningForSteps = manager.registerListener(stepListener, sensor,
                        android.hardware.SensorManager.SENSOR_DELAY_NORMAL, 2_000_000, main);
            } catch (SecurityException denied) {
                listeningForSteps = false;
            }
        }
    }

    private boolean screenReceiverRegistered;
    private final android.content.BroadcastReceiver screenChanges = new android.content.BroadcastReceiver() {
        @Override public void onReceive(android.content.Context context, Intent intent) {
            if (LocationManager.PROVIDERS_CHANGED_ACTION.equals(intent.getAction())) {
                if (shareKey != null) {
                    main.removeCallbacks(retryProviders);
                    main.postDelayed(retryProviders, 500);
                }
                return;
            }
            notifications.execute(LocationSharing.this::reportScreen);
        }
    };

    private void reportScreen() {
        try { syncScreen(); }
        catch (Exception ignored) { /* Retry at the next screen change or heartbeat. */ }
    }

    private String lastScreenKey;
    private String lastScreenState;
    private long lastScreenAt;

    private void syncScreen() throws Exception {
        Api api = Api.get(this);
        String key = shareKey;
        if (key == null || !api.liveScreenEnabled() || api.pausePending() || !hasLocationPermission()) {
            lastScreenState = null;
            return;
        }
        var power = getSystemService(android.os.PowerManager.class);
        var lock = getSystemService(android.app.KeyguardManager.class);
        String state = !power.isInteractive() ? "OFF" : lock.isKeyguardLocked() ? "LOCKED" : "UNLOCKED";
        long now = SystemClock.elapsedRealtime();
        if (key.equals(lastScreenKey) && state.equals(lastScreenState) && now - lastScreenAt < 55_000) return;
        if (!key.equals(shareKey) || !api.liveScreenEnabled() || api.pausePending()) return;
        api.mutate("PUT", "/live-screen", Api.json("shareKey", key, "state", state));
        lastScreenKey = key;
        lastScreenState = state;
        lastScreenAt = now;
    }

    private android.net.ConnectivityManager.NetworkCallback networkMonitor;
    private boolean networkReady;
    private void monitorNetwork() {
        if (networkMonitor != null) return;
        networkMonitor = new android.net.ConnectivityManager.NetworkCallback() {
            @Override public void onLost(android.net.Network network) { networkReady = false; }
            @Override public void onAvailable(android.net.Network network) { networkReady = false; }
            @Override public void onCapabilitiesChanged(android.net.Network network, android.net.NetworkCapabilities caps) {
                if (destroyed) return;
                boolean ready = caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED);
                boolean restored = ready && !networkReady;
                networkReady = ready;
                if (!restored) return;
                if (shareKey == null) {
                    if (restoringAccount != null && !handshakePending) {
                        main.removeCallbacks(retryRestore);
                        restore();
                    }
                    return;
                }
                nextAttempt = lastFreshAttempt = 0;
                main.removeCallbacks(retry);
                upload();
                long now = SystemClock.elapsedRealtime();
                if (now - lastGoodSignal > 15_000) {
                    nextRecovery = 0;
                    checkProviders();
                }
            }
        };
        try {
            getSystemService(android.net.ConnectivityManager.class).registerDefaultNetworkCallback(networkMonitor, main);
        } catch (RuntimeException unavailable) { networkMonitor = null; }
    }

    private long unlockCheckedAt;
    private long unlockAt;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction())) {
            pauseAndStop();
            return START_NOT_STICKY;
        }
        Api api = Api.get(this);
        if (!api.hasSession() || api.pausePending() || api.sharingNeedsReview()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        boolean foreground = intent != null && CONNECT.equals(intent.getAction());
        if (foreground && !api.accountKey().equals(intent.getStringExtra(ACCOUNT))) {
            if (!active()) stopSelf();
            return START_NOT_STICKY;
        }
        if (intent == null || foreground || RESTORE.equals(intent.getAction())) {
            if (!hasLocationPermission() || (!foreground && (!api.restoreLocationOnBoot()
                    || (android.os.Build.VERSION.SDK_INT >= 29 && checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                    != PackageManager.PERMISSION_GRANTED)))) {
                stopSelf();
                return START_NOT_STICKY;
            }
            try {
                startForeground(41, notification());
            } catch (RuntimeException denied) {
                stopSelf();
                return START_NOT_STICKY;
            }
            if (shareKey == null && !connecting) {
                connecting = true;
                enablePair = foreground ? intent.getStringExtra(PAIR) : null;
                restoringAccount = api.accountKey();
                monitorNetwork();
                restore();
            }
            return START_STICKY;
        }
        String key = intent.getStringExtra(KEY);
        if (key == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!key.equals(shareKey)) startLocation(key);
        return START_STICKY;
    }

    private void restore() {
        if (handshakePending || destroyed || shareKey != null) return;
        String account = restoringAccount;
        Api api = Api.get(this);
        if (account == null || !account.equals(api.accountKey()) || !api.hasSession()
                || api.pausePending() || api.sharingNeedsReview()) {
            stopSelf();
            return;
        }
        handshakePending = true;
        String pair = enablePair;
        worker.execute(() -> {
            try {
                String key;
                synchronized (api) {
                    if (!account.equals(api.accountKey()) || api.pausePending() || api.sharingNeedsReview()
                            || !hasLocationPermission()) {
                        main.post(() -> { if (!destroyed) stopSelf(); });
                        return;
                    }
                    JSONObject state = pair == null ? api.getObject("/sharing")
                            : api.mutate("PUT", "/sharing", Api.json("enabled", true, "pairId", pair));
                    key = state.getString("shareKey");
                }
                main.post(() -> {
                    handshakePending = false;
                    if (destroyed || shareKey != null) return;
                    if (account.equals(api.accountKey()) && !api.sharingNeedsReview()
                            && !api.pausePending() && hasLocationPermission()) startLocation(key);
                    else stopSelf();
                });
            } catch (Exception error) {
                main.post(() -> {
                    handshakePending = false;
                    if (destroyed || shareKey != null || !account.equals(restoringAccount)) return;
                    if (!account.equals(api.accountKey())) { stopSelf(); return; }
                    if (error instanceof Api.Failure failure && (failure.status == 401 || failure.status == 409)) {
                        api.forgetRunning();
                        discardPositions();
                        stopSelf();
                    } else {
                        main.removeCallbacks(retryRestore);
                        main.postDelayed(retryRestore, 20_000);
                    }
                });
            }
        });
    }

    private void checkProviders() {
        if (shareKey == null) return;
        long now = SystemClock.elapsedRealtime();
        Api api = Api.get(this);
        if (!api.hasSession() || !sharingAccount.equals(api.accountKey()) || api.sharingNeedsReview()
                || api.pausePending() || !hasLocationPermission()) {
            stopSelf();
            return;
        }
        // Low-quality network callbacks must not conceal a stalled GPS stream.
        if (now >= nextRecovery && (now - lastProviderFix >= 20_000 || now - lastGoodSignal >= 35_000)) {
            recoveries++;
            recoveryUntil = now + 30_000;
            nextRecovery = now + (now - lastGoodSignal > 180_000 ? 90_000 : 35_000);
            subscribe();
            requestFreshFix();
        } else adjustSampling();
        syncStepSensor();
        upload();
        main.removeCallbacks(providerWatchdog);
        main.postDelayed(providerWatchdog, 10_000);
    }

    private void discardPositions() {
        if (pending == null) pending = new PendingPositions(this);
        pending.clear();
    }

    private void startLocation(String key) {
        connecting = false;
        boolean wasRunning = shareKey != null;
        shareKey = key;
        restoringAccount = null;
        main.removeCallbacks(retryRestore);
        sharingAccount = Api.get(this).accountKey();
        if (pending == null) pending = new PendingPositions(this);
        pending.prepare(sharingAccount, key);
        startedAt = SystemClock.elapsedRealtime();
        latestUsable = 0;
        fixes.reset(startedAt);
        lastStored = lastConfirmed = lastSample = lastFreshAttempt = nextAttempt = 0;
        rejected = recoveries = 0;
        previousAccuracy = Float.POSITIVE_INFINITY;
        backlog = pending.size(sharingAccount, key);
        lastGoodSignal = startedAt;
        recoveryUntil = startedAt + 30_000;
        nextRecovery = startedAt + 20_000;
        lastAccurateGps = 0;
        lastProviderFix = SystemClock.elapsedRealtime();
        uploadDelayed = false;
        cadence.reset();
        lastUploadAt = 0;
        try {
            startForeground(41, notification());
            running = true;
            Api.get(this).rememberLocationRunning();
            if (!wasRunning) {
                monitorNetwork();
                registerScreenChanges();
                getSystemService(NotificationManager.class).cancel(74);
                main.post(pollFeed);
            }
            subscribe();
            requestFreshFix();
            checkProviders();
            upload();
        } catch (RuntimeException error) {
            stopSelf();
        }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private void registerScreenChanges() {
        var filter = new android.content.IntentFilter(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(LocationManager.PROVIDERS_CHANGED_ACTION);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(screenChanges, filter, RECEIVER_NOT_EXPORTED);
        else registerReceiver(screenChanges, filter);
        screenReceiverRegistered = true;
    }

    private android.os.CancellationSignal currentFix;
    @SuppressLint("MissingPermission")
    private void requestFreshFix() {
        if (android.os.Build.VERSION.SDK_INT < 30 || locations == null || shareKey == null) return;
        if (currentFix != null) currentFix.cancel();
        android.os.CancellationSignal token = new android.os.CancellationSignal();
        currentFix = token;
        String generation = shareKey;
        for (String provider : providers()) {
            try {
                if (!locations.isProviderEnabled(provider)) continue;
                locations.getCurrentLocation(provider, token, getMainExecutor(), point -> {
                    if (!destroyed && generation.equals(shareKey) && !token.isCanceled() && point != null)
                        onLocationChanged(point);
                });
                main.postDelayed(token::cancel, 12_000);
                return;
            } catch (RuntimeException unavailable) { /* try the next enabled source */ }
        }
    }

    private java.util.List<String> providers() {
        var result = new java.util.ArrayList<String>();
        boolean fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        if (hasLocationPermission()) {
            if (android.os.Build.VERSION.SDK_INT >= 31) result.add(LocationManager.FUSED_PROVIDER);
            if (fine) result.add(LocationManager.GPS_PROVIDER);
            result.add(LocationManager.NETWORK_PROVIDER);
        }
        return result;
    }

    @SuppressLint("MissingPermission")
    private void subscribe() {
        if (shareKey == null) return;
        locations = getSystemService(LocationManager.class);
        main.removeCallbacks(retryProviders);
        requestedInterval = providerInterval(SystemClock.elapsedRealtime());
        requestMs = requestedInterval;
        boolean registered = false;
        Location best = null;
        for (String provider : providers()) {
            try {
                if (!locations.isProviderEnabled(provider)) continue;
                long interval = requestedInterval;
                locations.requestLocationUpdates(provider, interval, 0, this);
                registered = true;
                Location fix = locations.getLastKnownLocation(provider);
                if (fix == null || !fix.hasAccuracy()
                        || SystemClock.elapsedRealtime() - fix.getElapsedRealtimeNanos() / 1_000_000 > 30_000) continue;
                if (best == null || fix.getAccuracy() < best.getAccuracy()) best = fix;
            } catch (IllegalArgumentException | SecurityException error) {
                android.util.Log.i("TongxingLocation", "Location provider unavailable: " + provider);
            }
        }
        if (!registered) main.postDelayed(retryProviders, 20_000);
        if (best != null && !fixes.delayed(best.getElapsedRealtimeNanos() / 1_000_000)) {
            Location recent = best;
            main.post(() -> onLocationChanged(recent));
        }
    }

    private boolean hasLocationPermission() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    @Override public void onProviderEnabled(String provider) {
        if (shareKey == null) return;
        recoveryUntil = SystemClock.elapsedRealtime() + 30_000;
        requestFreshFix();
        main.removeCallbacks(retryProviders);
        main.post(retryProviders);
    }

    @Override public void onProviderDisabled(String provider) {
        if (shareKey == null) return;
        if (LocationManager.GPS_PROVIDER.equals(provider)) lastAccurateGps = 0;
        main.removeCallbacks(retryProviders);
        main.postDelayed(retryProviders, 1_000);
    }

    @SuppressWarnings("deprecation")
    @Override public void onStatusChanged(String provider, int status, android.os.Bundle extras) {}

    @Override
    public void onLocationChanged(Location location) {
        acceptFix(location);
        upload();
    }

    @Override
    public void onLocationChanged(java.util.List<Location> batch) {
        // Commit a screen-off burst before choosing a sample to send. Otherwise
        // the first (oldest) fix can block the live position on a slow connection.
        if (shareKey == null || batch.isEmpty()) return;
        var db = pending.getWritableDatabase();
        db.beginTransaction();
        try {
            for (Location fix : batch) acceptFix(fix);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        upload();
    }

    private void acceptFix(Location location) {
        if (shareKey == null || !hasLocationPermission()) return;
        Api session = Api.get(this);
        if (session.pausePending() || session.sharingNeedsReview() || !sharingAccount.equals(session.accountKey())) {
            stopSelf();
            return;
        }
        long now = SystemClock.elapsedRealtime();
        long fixAt = location.getElapsedRealtimeNanos() / 1_000_000;
        float accuracy = location.getAccuracy();
        if (!fixes.valid(fixAt, now) || !location.hasAccuracy() || !Float.isFinite(accuracy)
                || accuracy < 0 || accuracy > 10_000) return;
        boolean gps = LocationManager.GPS_PROVIDER.equals(location.getProvider());
        if (fixAt >= lastSample) {
            source = gps ? "GPS" : "fused".equals(location.getProvider()) ? "融合定位" : "网络定位";
            lastSample = fixAt;
            accuracyMeters = Math.round(accuracy);
        }
        boolean reacquired = accuracy <= 35 && fixAt - lastGoodSignal >= 20_000;
        if (reacquired) recoveryUntil = Math.max(recoveryUntil, fixAt + 30_000);
        if (accuracy <= 35) lastGoodSignal = Math.max(lastGoodSignal, fixAt);
        if (accuracy <= 100) latestUsable = Math.max(latestUsable, fixAt);
        else if (latestUsable > 0 && fixAt - latestUsable < 45_000) return;
        if (!fixes.delayed(fixAt)) {
            lastProviderFix = fixAt;
            if (gps && accuracy <= 25) {
                lastAccurateGps = fixAt;
            } else if (lastAccurateGps > 0 && fixAt - lastAccurateGps < 20_000
                    && accuracy > Math.max(25, previousAccuracy * 2)) {
                return;
            }
            cadence.fix(location, fixAt);
            adjustSampling();
        }
        boolean live = !fixes.delayed(fixAt);
        long interval = cadence.interval(fixAt);
        if (!live && accuracy <= 25) interval = 1_750;
        if (live && fixAt < recoveryUntil && accuracy <= 60) interval = Math.min(interval, 2_500);
        if (live && reacquired) interval = 1;
        if (live && accuracy <= 25 && accuracy * 2 < previousAccuracy) interval = 1;
        if (!fixes.accept(fixAt, now, accuracy <= 100, interval)) return;
        if (live) previousAccuracy = accuracy;
        BatteryManager battery = getSystemService(BatteryManager.class);
        int level = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        JSONObject sample = Api.json("id", UUID.randomUUID().toString(), "shareKey", shareKey,
                "latitude", location.getLatitude(), "longitude", location.getLongitude(),
                "accuracy", location.getAccuracy(), "battery", Math.max(-1, Math.min(100, level)),
                "charging", battery.isCharging(), "recordedAt", location.getTime());
        if (!pending.add(sharingAccount, shareKey, sample)) return;
        lastStored = Math.max(lastStored, fixAt);
        backlog++;
    }

    private void upload() {
        if (uploading || shareKey == null) return;
        long elapsed = SystemClock.elapsedRealtime();
        if (elapsed < nextAttempt || backlog == 0) return;
        // After an outage keep live position current while draining older points in order.
        boolean recent = backlog > 1 && (lastFreshAttempt == 0 || elapsed - lastFreshAttempt >= 15_000);
        JSONObject sample = pending.next(sharingAccount, shareKey, recent);
        if (sample == null) {
            backlog = pending.size(sharingAccount, shareKey);
            if (backlog == 0) uploadDelayed = false;
            else main.post(retry);
            return;
        }
        if (recent) lastFreshAttempt = elapsed;
        String generation = shareKey;
        uploading = true;
        worker.execute(() -> {
            int result;
            try {
                result = 0;
                if (generation.equals(shareKey)) {
                    Api api = Api.get(this);
                    long now = SystemClock.elapsedRealtime();
                    if (api.usageEnabled() && (now - lastUsageReport >= 60_000 || lastUsageReport == 0)) {
                        try {
                            ScreenTime.append(this, sample);
                        } catch (Exception ignored) {
                            // Location delivery remains independent of optional daily statistics.
                        }
                        lastUsageReport = now;
                    }
                    if (generation.equals(shareKey) && sharingAccount.equals(api.accountKey()) && !api.sharingNeedsReview()
                            && !api.pausePending() && hasLocationPermission()) {
                        appendDeviceStatus(api, sample, now);
                        api.mutate("POST", "/positions", sample);
                        result = 204;
                        reportAppUsage(api, generation, now);
                    }

                }
            } catch (Api.Failure error) {
                result = error.status;
            } catch (Exception error) {
                result = 0;
            }
            int status = result;
            main.post(() -> {
                uploading = false;
                if (!generation.equals(shareKey)) {
                    upload();
                    return;
                }
                if (status == 401 || status == 409) {
                    if (sharingAccount.equals(Api.get(this).accountKey())) Api.get(this).forgetRunning();
                    discardPositions();
                    stopSelf();
                    return;
                }
                uploadDelayed = status != 204 && status != 400;
                if (status == 204) {
                    lastUploadAt = System.currentTimeMillis();
                    lastConfirmed = SystemClock.elapsedRealtime();
                } else if (status == 400) rejected++;
                if (status == 204 || status == 400) {
                    nextAttempt = 0;
                    pending.remove(sample);
                    backlog = Math.max(0, backlog - 1);
                    upload();
                } else {
                    nextAttempt = SystemClock.elapsedRealtime() + 15_000;
                    main.removeCallbacks(retry);
                    main.postDelayed(retry, 15_000);
                }
            });
        });
    }

    private void appendDeviceStatus(Api api, JSONObject sample, long now) throws org.json.JSONException {
        sample.remove("shareWifiName");
        sample.remove("wifiName");
        sample.remove("amapPlaceNames");
        if (api.amapMapAllowed()) sample.put("amapPlaceNames", true);
        if (api.enhancedEvents()) sample.put("useSavedNames", true);
        sample.remove("unlockedAt");
        sample.remove("deviceModel");
        sample.remove("networkType");
        if (!api.deviceStatusEnabled()) {
            unlockCheckedAt = 0;
            unlockAt = 0;
            return;
        }
        try {
            if (System.currentTimeMillis() - sample.optLong("recordedAt") > 30_000) return;
            DeviceStatus.append(this, sample);
            if (api.enhancedEvents() && "WIFI".equals(sample.optString("networkType"))) {
                String name = DeviceStatus.currentWifi(this);
                if (name != null) {
                    sample.put("shareWifiName", true);
                    sample.put("wifiName", name);
                }
            }
            if (unlockCheckedAt == 0 || now - unlockCheckedAt >= 60_000) {
                unlockAt = ScreenTime.latestUnlock(this, System.currentTimeMillis());
                unlockCheckedAt = now;
            }
            if (unlockAt > 0 && ScreenTime.allowed(this)) sample.put("unlockedAt", unlockAt);
        } catch (Exception ignored) {
            // Optional device statistics must not interrupt location sharing.
        }
    }

    private void reportAppUsage(Api api, String generation, long now) {
        if (!api.appUsageEnabled() || !ScreenTime.allowed(this)
                || (lastAppUsageReport != 0 && now - lastAppUsageReport < 60_000)) return;
        lastAppUsageReport = now;
        try {
            ScreenTime.AppUsage usage = ScreenTime.appUsage(this, java.time.LocalDate.now());
            if (usage != null && generation.equals(shareKey) && !api.pausePending()) {
                api.mutate("PUT", "/app-usage", Api.json("shareKey", generation,
                        "date", usage.day().toString(), "recordedAt", usage.recordedAt(), "apps", usage.toJson(200)));
            }
        } catch (Exception ignored) {
            // Application totals have their own retry interval and cannot block location delivery.
        }
    }

    private final Runnable retry = this::upload;

    private Notification notification() {
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, "位置共享", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(app.tongxing.mobile.R.drawable.ic_position)
                .setContentTitle(shareKey == null ? "同行正在确认共享状态" : "同行正在共享位置")
                .setContentText("轻触查看同步状态和共享授权")
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .addAction(new Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_position),
                        "暂停共享", PendingIntent.getService(this, 41, new Intent(this, LocationSharing.class).setAction(STOP),
                        PendingIntent.FLAG_IMMUTABLE)).build())
                .setOngoing(true).setContentIntent(open).build();
    }

    private void pauseAndStop() {
        Api api = Api.get(this);
        api.withdrawSharing();
        shareKey = null;
        discardPositions();
        new Thread(() -> {
            try {
                api.stopSharing();
            } catch (Exception ignored) {
                // A later foreground refresh retries the persisted pause.
            }
        }, "tongxing-pause").start();
        stopSelf();
    }

    @Override
    public void onDestroy() {
        running = false;
        backlog = 0;
        uploadDelayed = false;
        lastUploadAt = 0;
        shareKey = null;
        if (pending != null) pending.close();
        main.removeCallbacksAndMessages(null);
        if (locations != null) locations.removeUpdates(this);
        worker.shutdownNow();
        if (listeningForSteps) getSystemService(android.hardware.SensorManager.class).unregisterListener(stepListener);
        if (screenReceiverRegistered) unregisterReceiver(screenChanges);
        notifications.shutdownNow();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
