package tw.mediaorganizer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

public class ScanService extends Service {
    public interface ScanListener {
        void onProgress(String status);
        void onPartialResult(Scanner.Result partial, long generation);
        void onComplete(Scanner.Result result, long generation);
        void onError(String message, long generation);
    }

    public static final String CHANNEL_ID = "scan_service_channel";
    public static final int NOTIFICATION_ID = 1001;
    public static final String ACTION_START = "ACTION_START";
    public static final String EXTRA_TEXT = "EXTRA_TEXT";

    private static final ExecutorService scanExecutor = Executors.newSingleThreadExecutor();
    private static final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private static final Object CACHE_LOCK = new Object();
    private static final AtomicLong currentGeneration = new AtomicLong(0);
    private static volatile long currentScanGeneration = 0;

    private static ScanListener activeListener;
    private static volatile boolean scanning = false;
    private static volatile boolean cancelled = false;
    private static volatile Scanner.Result currentSnapshot;
    private static volatile String currentStatus = "掃描中，可即時查看結果與進行處理…";
    private static Context currentAppContext;

    private PowerManager.WakeLock wakeLock;

    /** 目前在前景執行的服務；沒有時為 null。通知只在它存在時更新，才不會留下清不掉的通知。 */
    private static ScanService running;
    private static final Object SERVICE_LOCK = new Object();
    /** 這次停止是因為系統的背景執行時限，不是使用者按停止。 */
    private static volatile boolean timedOut = false;

    public static synchronized void setListener(ScanListener listener) {
        activeListener = listener;
        if (listener != null && scanning) {
            if (currentStatus != null) {
                listener.onProgress(currentStatus);
            }
            if (currentSnapshot != null && currentScanGeneration >= currentGeneration.get()) {
                listener.onPartialResult(currentSnapshot, currentScanGeneration);
            }
        }
    }

    public static synchronized void removeListener(ScanListener listener) {
        if (activeListener == listener) {
            activeListener = null;
        }
    }

    public static boolean isScanning() {
        return scanning;
    }

    public static void cancelScan() {
        cancelled = true;
    }

    public static long startScanJob(Context context, boolean isBgScan, boolean faces, int setting, int mediaType, Set<String> filters) {
        if (scanning) return currentScanGeneration;
        scanning = true;
        cancelled = false;
        timedOut = false;
        currentSnapshot = null;
        currentStatus = "掃描中，可即時查看結果與進行處理…";

        Context appContext = context.getApplicationContext();
        currentAppContext = appContext;

        long jobGen = currentGeneration.incrementAndGet();
        currentScanGeneration = jobGen;

        if (isBgScan) {
            start(appContext, currentStatus);
        }

        scanExecutor.execute(() -> {
            try {
                removeLegacyThumbs(appContext);
                Scanner scanner = new Scanner(appContext, new Scanner.Progress() {
                    @Override
                    public boolean cancelled() {
                        return cancelled;
                    }

                    private long lastReport;

                    @Override
                    public void report(String s) {
                        currentStatus = s;
                        // 沿用快取時每秒會跑過上千個檔案，畫面和通知不需要每個都更新
                        long now = System.currentTimeMillis();
                        if (now - lastReport < (isBgScan && activeListener == null ? 1000 : 250)) return;
                        phase(s);
                    }

                    @Override
                    public void phase(String s) {
                        lastReport = System.currentTimeMillis();
                        currentStatus = s;
                        if (isBgScan) {
                            notifyProgress(appContext, s, lastReport);
                        }
                        ScanListener l = activeListener;
                        if (l != null) l.onProgress(s);
                    }

                    @Override
                    public void onPartialResult(Scanner.Result partial) {
                        currentSnapshot = partial;
                        ScanListener l = activeListener;
                        if (l != null) l.onPartialResult(partial, jobGen);
                    }
                }, faces, new int[]{5, 8, 12}[setting], new double[]{.72, .65, .58}[setting], filters, mediaType, jobGen);

                Scanner.Result scanned = scanner.run();
                currentSnapshot = scanned;
                saveScanCache(appContext, scanned, jobGen);

                ScanListener l = activeListener;
                if (l != null) l.onComplete(scanned, jobGen);
            } catch (InterruptedException e) {
                DiagLog.log(timedOut ? "掃描已停止（系統背景時限）" : "掃描已停止（使用者取消）");
                if (currentSnapshot != null) {
                    saveScanCache(appContext, currentSnapshot, jobGen);
                }
                ScanListener l = activeListener;
                if (l != null) l.onError(timedOut
                        ? "已達系統允許的背景執行時間，掃描先停止。分析過的都已保存，再按「開始掃描」會接著做。"
                        : "掃描已停止，已呈現部分結果與記錄。", jobGen);
            } catch (Throwable e) {
                DiagLog.error("掃描失敗", e);
                if (currentSnapshot != null) {
                    saveScanCache(appContext, currentSnapshot, jobGen);
                }
                ScanListener l = activeListener;
                if (l != null) l.onError("掃描失敗：" + e.getClass().getSimpleName() + " · " + e.getMessage(), jobGen);
            } finally {
                // 先停服務再開放下一次掃描，才不會停到下一次的
                if (isBgScan) {
                    stop(appContext);
                }
                scanning = false;
            }
        });
        return jobGen;
    }

    private static File cacheFile(Context context) {
        return new File(context.getFilesDir(), "scan-cache.json");
    }

    public static long getGeneration() {
        return currentGeneration.get();
    }

    public static void setGeneration(long generation) {
        currentGeneration.set(generation);
    }

    public static long getCurrentScanGeneration() {
        return currentScanGeneration;
    }

    /** 舊版把縮圖放在系統可能自動清掉的快取資料夾；新版不再使用，掃描時順便移除。 */
    private static void removeLegacyThumbs(Context context) {
        File[] dirs = context.getCacheDir().listFiles();
        if (dirs == null) return;
        for (File d : dirs) {
            if (d.isDirectory() && d.getName().startsWith("thumbs_")) deleteFolder(d);
        }
    }

    private static void deleteFolder(File dir) {
        File[] files = dir.listFiles();
        if (files != null) for (File f : files) f.delete();
        dir.delete();
    }

    /** 捨棄目前的分組結果，但保留分析快取（檔案位置改變後需要重新分組時使用）。 */
    public static long discardResult(Context context) {
        return discard(context, false);
    }

    /** 捨棄分組結果，並刪除縮圖與所有分析快取；下次掃描從頭分析。 */
    public static long clearCacheAsync(Context context) {
        return discard(context, true);
    }

    private static long discard(Context context, boolean analysisToo) {
        cancelScan();
        long gen = currentGeneration.incrementAndGet();
        Context appContext = context.getApplicationContext();
        synchronized (CACHE_LOCK) {
            cacheFile(appContext).delete();
            new File(appContext.getFilesDir(), "scan-cache.tmp").delete();
        }
        if (analysisToo) {
            // 排在掃描執行緒：等正在停止的掃描結束後才刪，不會刪到一半又被寫回
            scanExecutor.execute(() -> {
                removeLegacyThumbs(appContext);
                deleteFolder(Scanner.thumbDir(appContext));
                Scanner.cacheFile(appContext).delete();
            });
        }
        return gen;
    }

    public static void saveScanCache(Context context, Scanner.Result res) {
        saveScanCache(context, res, currentGeneration.get());
    }

    public static void saveScanCache(Context context, Scanner.Result res, long generation) {
        if (res == null || context == null) return;
        Context appContext = context.getApplicationContext();
        ioExecutor.execute(() -> {
            synchronized (CACHE_LOCK) {
                if (generation != currentGeneration.get()) {
                    return;
                }
                try {
                    JSONObject root = new JSONObject();
                    JSONArray all = new JSONArray();
                    Map<Scanner.Item, Integer> itemMap = new HashMap<>();
                    synchronized (res) {
                        for (int i = 0; i < res.all.size(); i++) {
                            Scanner.Item item = res.all.get(i);
                            itemMap.put(item, i);
                            JSONObject o = new JSONObject();
                            o.put("uri", item.uri.toString());
                            o.put("name", item.name);
                            o.put("mime", item.mime);
                            o.put("path", item.path);
                            o.put("size", item.size);
                            o.put("duration", item.duration);
                            o.put("width", item.width);
                            o.put("height", item.height);
                            o.put("modified", item.modified);
                            o.put("video", item.video);
                            o.put("removed", item.removed);
                            if (item.thumb != null) o.put("thumb", item.thumb.getAbsolutePath());
                            all.put(o);
                        }
                        root.put("all", all);
                        root.put("exact", groupsToJson(res.exact, itemMap));
                        root.put("similar", groupsToJson(res.similar, itemMap));
                        root.put("people", groupsToJson(res.people, itemMap));
                        root.put("partial", groupsToJson(res.partial, itemMap));
                        root.put("unreadable", res.unreadable);
                        root.put("faceFailures", res.faceFailures);
                        root.put("faceError", res.faceError);
                        root.put("generation", generation);
                    }
                    File tmp = new File(context.getFilesDir(), "scan-cache.tmp");
                    try (FileOutputStream out = new FileOutputStream(tmp)) {
                        out.write(root.toString().getBytes("UTF-8"));
                        out.getFD().sync();
                    }
                    File target = cacheFile(context);
                    if (!tmp.renameTo(target)) {
                        if (target.exists()) target.delete();
                        tmp.renameTo(target);
                    }
                } catch (Exception e) {}
            }
        });
    }

    private static JSONArray groupsToJson(List<Scanner.Group> groups, Map<Scanner.Item, Integer> itemMap) throws Exception {
        JSONArray arr = new JSONArray();
        for (Scanner.Group g : groups) {
            JSONObject o = new JSONObject();
            o.put("title", g.title);
            if (g.face != null) o.put("face", g.face.getAbsolutePath());
            JSONArray items = new JSONArray();
            synchronized (g) {
                for (Scanner.Item item : g.items) {
                    Integer idx = itemMap.get(item);
                    if (idx != null) items.put(idx);
                }
            }
            o.put("items", items);
            if (!g.inside.isEmpty()) {
                JSONArray inside = new JSONArray();
                for (Scanner.Item[] pair : g.inside) {
                    Integer inner = itemMap.get(pair[0]), outer = itemMap.get(pair[1]);
                    if (inner != null && outer != null) inside.put(new JSONArray().put(inner).put(outer));
                }
                o.put("within", inside);
            }
            arr.put(o);
        }
        return arr;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_START.equals(intent.getAction())) {
            String text = intent.getStringExtra(EXTRA_TEXT);
            if (text == null) text = "相簿整理員正在背景掃描中…";
            try {
                startForeground(NOTIFICATION_ID, createNotification(text));
                synchronized (SERVICE_LOCK) {
                    running = this;
                }
                acquireWakeLock();
            } catch (RuntimeException e) {
                // 系統不允許（例如背景時限用完）：掃描照常進行，只是離開畫面後可能被暫停
                DiagLog.error("無法在背景持續掃描", e);
                stopSelf();
            }
        }
        return START_NOT_STICKY;
    }

    /** Android 15 起，背景掃描每天累計約 6 小時會收到這個通知，幾秒內沒停止就會被系統強制關閉。 */
    @Override
    public void onTimeout(int startId, int fgsType) {
        DiagLog.log("背景掃描已達系統時限，停止服務");
        timedOut = true;
        cancelScan();
        if (currentSnapshot != null && currentAppContext != null) {
            saveScanCache(currentAppContext, currentSnapshot, currentScanGeneration);
        }
        leaveForeground();
        stopSelf();
    }

    @Override
    public void onTimeout(int startId) {
        onTimeout(startId, 0);
    }

    private void leaveForeground() {
        synchronized (SERVICE_LOCK) {
            if (running == this) running = null;
            stopForeground(STOP_FOREGROUND_REMOVE);
        }
        releaseWakeLock();
    }

    private void acquireWakeLock() {
        if (wakeLock == null) {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MediaOrganizer:ScanWakeLock");
                wakeLock.setReferenceCounted(false);
            }
        }
        if (wakeLock != null && !wakeLock.isHeld()) {
            // 上限只是保險，正常會在掃描結束時釋放
            wakeLock.acquire(12 * 3600 * 1000L);
        }
    }

    private void releaseWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "相簿掃描背景服務",
                    NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription("背景掃描相簿進度通知");
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) {
                nm.createNotificationChannel(channel);
            }
        }
    }

    private Notification createNotification(String contentText) {
        Intent notificationIntent = new Intent(this, MainActivity.class);
        notificationIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pendingIntent = PendingIntent.getActivity(
                this,
                0,
                notificationIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder = new Notification.Builder(this, CHANNEL_ID);
        } else {
            builder = new Notification.Builder(this);
        }

        int iconId = getResources().getIdentifier("app_icon", "drawable", getPackageName());
        if (iconId == 0) iconId = android.R.drawable.ic_dialog_info;

        return builder
                .setContentTitle("相簿整理員背景掃描")
                .setContentText(contentText)
                .setSmallIcon(iconId)
                .setContentIntent(pendingIntent)
                .setOngoing(true)
                .build();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        leaveForeground();
        super.onDestroy();
    }

    /** 只在使用者按下掃描、畫面還在前景時呼叫，所以一般啟動即可，不受「限時進入前景」的規定影響。 */
    private static void start(Context context, String initialText) {
        Intent intent = new Intent(context, ScanService.class);
        intent.setAction(ACTION_START);
        intent.putExtra(EXTRA_TEXT, initialText);
        try {
            context.startService(intent);
        } catch (RuntimeException e) {
            DiagLog.error("無法啟動背景掃描服務", e);
        }
    }

    private static long lastNotify;

    /** 直接更新通知，不經過啟動服務（在背景時系統會拒絕）。最多每秒一次；太頻繁會被系統丟掉。 */
    private static void notifyProgress(Context context, String text, long now) {
        if (now - lastNotify < 1000) return;
        lastNotify = now;
        synchronized (SERVICE_LOCK) {
            if (running == null) return;
            NotificationManager nm = context.getSystemService(NotificationManager.class);
            if (nm != null) nm.notify(NOTIFICATION_ID, running.createNotification(text));
        }
    }

    private static void stop(Context context) {
        try {
            context.stopService(new Intent(context, ScanService.class));
        } catch (RuntimeException e) {
            DiagLog.error("停止背景掃描服務", e);
        }
    }
}
