package com.dts.prn3nswprint;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity {

    private static final String APPLY_INVOICE_COPIES = "aplicarCopiasFactura";
    private static final String INVOICE_FILE = "print.txt";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable finishActivity = this::finish;
    private final ExecutorService printExecutor = Executors.newSingleThreadExecutor();
    private final ArrayDeque<Boolean> requestsAwaitingStorage = new ArrayDeque<>();
    private final ArrayDeque<PrintRequest> requests = new ArrayDeque<>();

    private boolean storageReady;
    private boolean processingRequest;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        receivePrintRequest(getIntent());
        grantPermissions();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        receivePrintRequest(intent);
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        printExecutor.shutdown();
        super.onDestroy();
    }

    private void receivePrintRequest(Intent intent) {
        boolean applyCopies = intent.getBooleanExtra(APPLY_INVOICE_COPIES, false);
        if (storageReady) {
            enqueuePrintRequest(applyCopies);
        } else {
            requestsAwaitingStorage.add(applyCopies);
        }
    }

    private void startApplication() {
        storageReady = true;
        while (!requestsAwaitingStorage.isEmpty()) {
            enqueuePrintRequest(requestsAwaitingStorage.remove());
        }
    }

    private void enqueuePrintRequest(boolean applyCopies) {
        handler.removeCallbacks(finishActivity);
        File directory = Environment.getExternalStorageDirectory();
        int copies = readInvoiceCopies(applyCopies, new File(directory, "imprfact.txt"));
        requests.add(new PrintRequest(directory, applyCopies, copies));
        startNextRequest();
    }

    private void startNextRequest() {
        if (processingRequest || requests.isEmpty() || isFinishing()) return;

        processingRequest = true;
        PrintRequest request = requests.remove();
        printExecutor.execute(() -> processPrint(request));
    }

    public void doExit(View view) {
        finish();
    }

    private void processPrint(PrintRequest request) {
        String failedDocument = null;
        String error = null;
        boolean printed = false;

        try {
            File[] files = request.directory.listFiles(file -> file.isFile()
                    && file.getName().startsWith("print") && file.getName().contains(".txt"));
            if (files == null) {
                error = "No se pudo leer la carpeta de impresión.";
            } else {
                for (File file : files) {
                    clsComanda document = new clsComanda(this);
                    if (!document.cargar(file.getName())) continue;

                    boolean invoiceCopies = request.applyCopies && INVOICE_FILE.equals(file.getName());
                    if (document.print(invoiceCopies ? request.copies : 1, invoiceCopies)) {
                        printed = true;
                    } else {
                        failedDocument = document.nombre;
                        error = document.error;
                    }
                }
            }
        } catch (RuntimeException e) {
            error = "No se pudo procesar la solicitud de impresión.";
        }

        String title = failedDocument;
        String message = error;
        boolean showSuccess = printed;
        handler.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (message != null) {
                showPrintError(title, message);
            } else {
                if (showSuccess) toast("Impresión completa");
                completeRequest();
            }
        });
    }

    private void completeRequest() {
        processingRequest = false;
        if (requests.isEmpty()) {
            handler.postDelayed(finishActivity, 300);
        } else {
            startNextRequest();
        }
    }

    static int readInvoiceCopies(boolean applyCopies, File file) {
        if (!applyCopies) return 1;

        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            int copies = 0;
            String line;
            while ((line = reader.readLine()) != null) {
                String value = line.trim();
                if (value.isEmpty()) continue;
                if (copies != 0) return 1;
                copies = Integer.parseInt(value);
                if (copies < 1 || copies > 5) return 1;
            }
            return copies == 0 ? 1 : copies;
        } catch (IOException | NumberFormatException | SecurityException e) {
            return 1;
        }
    }

    private static final class PrintRequest {
        final File directory;
        final boolean applyCopies;
        final int copies;

        PrintRequest(File directory, boolean applyCopies, int copies) {
            this.directory = directory;
            this.applyCopies = applyCopies;
            this.copies = copies;
        }
    }

    //region Aux

    private void toast(String msg) {
        Toast toast= Toast.makeText(this,msg, Toast.LENGTH_SHORT);
        toast.setGravity(Gravity.CENTER, 0, 0);
        toast.show();
    }

    private void toastlong(String msg) {
        Toast toast= Toast.makeText(this,msg, Toast.LENGTH_LONG);
        toast.setGravity(Gravity.CENTER, 0, 0);
        toast.show();
    }

    //endregion

    private void showPrintError(String title, String message) {
        new AlertDialog.Builder(this)
                .setTitle(title == null ? "Impresión 3nStar" : title)
                .setMessage(message)
                .setCancelable(false)
                .setNeutralButton("OK", (dialog, which) -> completeRequest())
                .show();
    }

    //region Permission

    private void grantPermissions() {
        try {
            if (Build.VERSION.SDK_INT >= 20) {
                if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED) {
                    startApplication();
                } else {
                    ActivityCompat.requestPermissions(this,new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 1);
                }
            }
        } catch (Exception e) {
            toastlong(new Object(){}.getClass().getEnclosingMethod().getName()+" . " +e.getMessage());
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String permissions[], int[] grantResults) {
        try {
            if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED) {
                startApplication();
            } else super.finish();
        } catch (Exception e) {
            toastlong(new Object(){}.getClass().getEnclosingMethod().getName()+" . "+e.getMessage());
        }
    }

    //endregion

    //region Activity Events


    //endregion

}