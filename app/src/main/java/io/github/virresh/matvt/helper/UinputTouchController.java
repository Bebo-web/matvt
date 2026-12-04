package io.github.virresh.matvt.helper;

import android.content.Context;
import android.os.Build;
import android.util.DisplayMetrics;
import android.util.Log;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;

/** Root-backed virtual touchscreen used for genuine DOWN/UP injection. */
public final class UinputTouchController {
    private static final String TAG = "MATVT-UINPUT";
    private final Process process;
    private final BufferedWriter input;
    private final Object lock = new Object();

    public UinputTouchController(Context context) throws IOException {
        DisplayMetrics metrics = context.getResources().getDisplayMetrics();
        int width = metrics.widthPixels;
        int height = metrics.heightPixels;
        String abi = selectAbi();
        File executable = new File(context.getFilesDir(), "uinput_helper");
        try (InputStream in = context.getAssets().open("uinput_helper_" + abi);
             FileOutputStream out = new FileOutputStream(executable)) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
        }
        if (!executable.setExecutable(true, true)) throw new IOException("Cannot make UINPUT helper executable");
        process = new ProcessBuilder("su", "-c", executable.getAbsolutePath() + " " + width + " " + height).start();
        input = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));

        Thread stderr = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getErrorStream()))) {
                String line;
                while ((line = reader.readLine()) != null) Log.e(TAG, line);
            } catch (IOException ignored) { }
        }, "MATVT-UINPUT-stderr");
        stderr.setDaemon(true);
        stderr.start();

        try (BufferedReader output = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
            long deadline = System.currentTimeMillis() + 10000;
            String line = null;
            while (System.currentTimeMillis() < deadline && process.isAlive()) {
                if (output.ready()) { line = output.readLine(); break; }
                try { Thread.sleep(40); }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    close();
                    throw new IOException("Interrupted starting UINPUT helper", e);
                }
            }
            if (!"READY".equals(line)) {
                close();
                throw new IOException("UINPUT helper failed to initialize: " + line);
            }
        }
    }

    private static String selectAbi() throws IOException {
        for (String abi : Build.SUPPORTED_ABIS) {
            if ("arm64-v8a".equals(abi) || "armeabi-v7a".equals(abi)) return abi;
        }
        throw new IOException("No supported UINPUT helper ABI on this device");
    }

    public void tap(int x, int y) throws IOException { send("tap " + x + " " + y); }
    public void down(int x, int y) throws IOException { send("down " + x + " " + y); }
    public void move(int x, int y) throws IOException { send("move " + x + " " + y); }
    public void up() throws IOException { send("up"); }

    private void send(String command) throws IOException {
        synchronized (lock) {
            if (!process.isAlive()) throw new IOException("UINPUT helper is not running");
            input.write(command);
            input.newLine();
            input.flush();
        }
    }

    public void close() {
        synchronized (lock) {
            try {
                if (process.isAlive()) { input.write("quit"); input.newLine(); input.flush(); }
            } catch (IOException ignored) { }
            process.destroy();
            try { input.close(); } catch (IOException ignored) { }
        }
    }
}
