package com.lyl.nojump.core;

import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/* JADX INFO: loaded from: classes.dex */
public final class LogSink {
    private static final long MAX_BYTES = 524288;
    private static final int QUEUE_CAP = 1024;
    private static final LinkedBlockingQueue<String> QUEUE = new LinkedBlockingQueue<>(QUEUE_CAP);
    private static volatile boolean started = false;

    private LogSink() {
    }

    private static synchronized void ensureStarted() {
        if (started) {
            return;
        }
        started = true;
        Thread thread = new Thread(new Runnable() { // from class: com.lyl.nojump.core.LogSink$$ExternalSyntheticLambda0
            @Override // java.lang.Runnable
            public final void run() {
                LogSink.loop();
            }
        }, "AppJumpLog");
        thread.setDaemon(true);
        thread.start();
    }

    public static void error(String str, Throwable th) {
        try {
            Log.e(K.TAG, str, th);
        } catch (Throwable unused) {
        }
    }

    private static String esc(String str) {
        if (str == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(str.length() + 8);
        for (int i = 0; i < str.length(); i++) {
            char cCharAt = str.charAt(i);
            if (cCharAt == '\n') {
                sb.append(' ');
            } else if (cCharAt != '\r') {
                if (cCharAt == '\"') {
                    sb.append("\\\"");
                } else if (cCharAt == '\\') {
                    sb.append("\\\\");
                } else if (cCharAt < ' ') {
                    sb.append(' ');
                } else {
                    sb.append(cCharAt);
                }
            }
        }
        return sb.toString();
    }

    private static void flush(List<String> list) {
        try {
            File file = new File(K.DIR);
            if (file.exists() || file.mkdirs()) {
                File file2 = new File(K.HISTORY);
                rotateIfNeeded(file2);
                StringBuilder sb = new StringBuilder(list.size() * 200);
                Iterator<String> it = list.iterator();
                while (it.hasNext()) {
                    sb.append(it.next()).append('\n');
                }
                OutputStreamWriter outputStreamWriter = new OutputStreamWriter(new FileOutputStream(file2, true), StandardCharsets.UTF_8);
                try {
                    outputStreamWriter.write(sb.toString());
                    outputStreamWriter.close();
                } catch (Throwable th) {
                    try {
                        outputStreamWriter.close();
                    } catch (Throwable th2) {
                        th.addSuppressed(th2);
                    }
                    throw th;
                }
            }
        } catch (Throwable unused) {
        }
    }

    private static String fmt(long j) {
        try {
            return new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date(j));
        } catch (Throwable unused) {
            return String.valueOf(j);
        }
    }

    public static void info(String str) {
        try {
            Log.i(K.TAG, str);
        } catch (Throwable unused) {
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static void loop() {
        ArrayList arrayList = new ArrayList(64);
        while (true) {
            try {
                LinkedBlockingQueue<String> linkedBlockingQueue = QUEUE;
                String strPoll = linkedBlockingQueue.poll(2L, TimeUnit.SECONDS);
                if (strPoll != null) {
                    arrayList.clear();
                    arrayList.add(strPoll);
                    linkedBlockingQueue.drainTo(arrayList, 63);
                    flush(arrayList);
                }
            } catch (InterruptedException unused) {
                return;
            } catch (Throwable th) {
                error("LogSink", th);
            }
        }
    }

    public static void record(long j, String str, int i, String str2, String str3, String str4, String str5, int i2, String str6, String str7) {
        ensureStarted();
        try {
            StringBuilder sb = new StringBuilder(320);
            sb.append("{\"t\":\"").append(fmt(j)).append("\",\"caller\":\"");
            sb.append(esc(str)).append("\",\"uid\":");
            sb.append(i);
            sb.append(",\"target\":\"").append(esc(str2)).append("\",\"comp\":\"");
            sb.append(esc(str3)).append("\",\"data\":\"");
            sb.append(esc(str4)).append("\",\"extras\":\"");
            sb.append(esc(str5)).append("\",\"flags\":");
            sb.append(i2);
            sb.append(",\"decision\":\"").append(esc(str6)).append("\",\"reason\":\"");
            sb.append(esc(str7)).append("\"}");
            QUEUE.offer(sb.toString());
        } catch (Throwable unused) {
        }
    }

    private static void rotateIfNeeded(File file) {
        try {
            if (!file.exists() || file.length() <= MAX_BYTES) {
                return;
            }
            File file2 = new File("/data/system/appjump/history.jsonl.1");
            if (file2.exists()) {
                file2.delete();
            }
            file.renameTo(file2);
        } catch (Throwable unused) {
        }
    }
}
