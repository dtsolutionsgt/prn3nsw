package com.dts.prn3nsusb;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.RelativeLayout;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity {

    private static final String LOGO_PATH = "mPosFotos/mposlogo.png";
    private static final String LOGO_DIRECTIVE = "@@pic " + LOGO_PATH;
    private static final int PRINT_WIDTH = 576;
    private static final int MAX_LOGO_WIDTH = 384;
    private static final int MAX_LOGO_HEIGHT = 192;

    private static final String APPLY_INVOICE_COPIES = "aplicarCopiasFactura";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable finishActivity = this::finish;
    private final ExecutorService printExecutor = Executors.newSingleThreadExecutor();
    private final ArrayDeque<Boolean> requestsAwaitingStorage = new ArrayDeque<>();
    private final ArrayDeque<PrintJob> jobs = new ArrayDeque<>();
    private final ArrayList<String> lines = new ArrayList<>();

    private RelativeLayout rel1;
    private UsbAdmin mUsbAdmin;
    private boolean processingJob;

    private byte SendCut[]={0x0a,0x0a,0x1d,0x56,0x01};
    private byte SendCash[]={0x1b,0x70,0x00,0x1e,(byte)0xff,0x00};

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
        if (mUsbAdmin != null) {
            mUsbAdmin.unregisterReceiver(this);
            printExecutor.execute(mUsbAdmin::Closeusb);
        }
        printExecutor.shutdown();
        super.onDestroy();
    }

    private void receivePrintRequest(Intent intent) {
        boolean applyCopies = intent.getBooleanExtra(APPLY_INVOICE_COPIES, false);
        if (mUsbAdmin == null) {
            requestsAwaitingStorage.add(applyCopies);
        } else {
            enqueuePrintJob(applyCopies);
        }
    }

    private void startApplication() {
        if (mUsbAdmin != null) return;

        rel1 = findViewById(R.id.relProgress);
        mUsbAdmin = new UsbAdmin(this);
        while (!requestsAwaitingStorage.isEmpty()) {
            enqueuePrintJob(requestsAwaitingStorage.remove());
        }
    }

    private void enqueuePrintJob(boolean applyCopies) {
        handler.removeCallbacks(finishActivity);
        jobs.add(createPrintJob(applyCopies));
        startNextPrintJob();
    }

    private PrintJob createPrintJob(boolean applyCopies) {
        // Capture the files for this request before mPOS can replace them.
        int copies = readInvoiceCopies(applyCopies, new File(
                Environment.getExternalStorageDirectory(), "imprfact.txt"));
        try {
            return new PrintJob(cargaArchivo() ? buildPrintData() : null, copies);
        } catch (IOException e) {
            return new PrintJob(null, copies);
        }
    }

    private void startNextPrintJob() {
        if (processingJob || jobs.isEmpty() || isFinishing()) return;

        processingJob = true;
        rel1.setVisibility(View.VISIBLE);
        PrintJob job = jobs.remove();
        if (job.document == null) {
            msgclose("Archivo de impresión no existe.");
            return;
        }
        connectaUSB(job, 0);
    }

    private void connectaUSB(PrintJob job, int attempt) {
        handler.postDelayed(() -> {
            if (isFinishing()) return;

            try {
                if (mUsbAdmin.GetUsbStatus() || conTest()) {
                    imprimeDocumento(job);
                } else if (attempt < 9) {
                    connectaUSB(job, attempt + 1);
                } else {
                    rel1.setVisibility(View.INVISIBLE);
                    msgclose("Sin conexión a la impresora");
                }
            } catch (Exception e) {
                msgclose("No se pudo conectar a la impresora USB.");
            }
        }, 500);
    }

    private void imprimeDocumento(PrintJob job) {
        printExecutor.execute(() -> {
            String error = null;
            try {
                for (int copy = 0; copy < job.copies; copy++) {
                    if (!PrintfData(job.document)) {
                        error = "No se pudo enviar el ejemplar " + (copy + 1) + " a la impresora.";
                        break;
                    }
                }
                if (error == null && !PrintfData(SendCash)) {
                    error = "Se enviaron los ejemplares, pero no se pudo abrir la gaveta.";
                }
            } catch (RuntimeException e) {
                error = "Se interrumpió la comunicación con la impresora USB.";
            }

            String message = error;
            handler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (message == null) {
                    closeSession();
                } else {
                    msgclose(message);
                }
            });
        });
    }

    private void closeSession() {
        mUsbAdmin.Closeusb();
        processingJob = false;
        if (jobs.isEmpty()) {
            handler.postDelayed(finishActivity, 300);
        } else {
            startNextPrintJob();
        }
    }

    public void doExit(View view) {
        finish();
    }

    public void doUSB(View view) {
        if (mUsbAdmin != null && !processingJob) openUSB();
    }

    public void doTest(View view) {
        if (mUsbAdmin != null && !processingJob) receivePrintRequest(getIntent());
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

    private static final class PrintJob {
        final byte[] document;
        final int copies;

        PrintJob(byte[] document, int copies) {
            this.document = document;
            this.copies = copies;
        }
    }

    //region USB

    public boolean conTest() {
        mUsbAdmin.Openusb();
        if (!mUsbAdmin.GetUsbStatus()) {
            return false;
        } else {
            return true;
        }
    }

    public boolean PrintfData(byte[]data) {
        if (!mUsbAdmin.sendCommand(data)) return false; else return true;
    }

    //endregion

    //region Aux

    private void toast(String msg) {
        Toast toast= Toast.makeText(getApplicationContext(),msg, Toast.LENGTH_SHORT);
        toast.setGravity(Gravity.CENTER, 0, 0);
        toast.show();
    }

    private void toastlong(String msg) {
        Toast toast= Toast.makeText(getApplicationContext(),msg, Toast.LENGTH_LONG);
        toast.setGravity(Gravity.CENTER, 0, 0);
        toast.show();
    }

    //endregion

    //region Dialogs

    private void msgbox(String msg) {
        try {

            AlertDialog.Builder dialog = new AlertDialog.Builder(this);

            dialog.setTitle("Impresion 3nStar");
            dialog.setMessage(msg);
            dialog.setCancelable(false);
            dialog.setNeutralButton("OK", (dialog1, which) -> {});
            dialog.show();

        } catch (Exception ex) {
            toast(ex.getMessage());
        }
    }

    private void msgclose(String msg) {
        try {

            AlertDialog.Builder dialog = new AlertDialog.Builder(this);
            dialog.setTitle("Impresion 3nStar USB");
            dialog.setMessage(msg);
            dialog.setCancelable(false);
            dialog.setNeutralButton("OK", (dialog1, which) -> closeSession());
            dialog.show();

        } catch (Exception ex) {
            toast(ex.getMessage());
        }
    }

    //endregion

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

    private void openUSB() {
        String ss;

        try {
                if (conTest()) {
                    toast("USB Opened");
                ss="123";
                PrintfData(ss.getBytes("GBK"));

                processingJob = true;
                handler.postDelayed(() -> {
                    PrintfData(SendCut);
                    processingJob = false;
                    startNextPrintJob();
                }, 200);

            } else {
                toast("Not open");
            }
        } catch (Exception e) {
            msgbox(new Object(){}.getClass().getEnclosingMethod().getName()+" . "+e.getMessage());
        }
    }

    boolean cargaArchivo() {
        lines.clear();
        File file = new File(Environment.getExternalStorageDirectory(), "print.txt");
        try (BufferedReader reader = new BufferedReader(new FileReader(file))) {
            String line;
            while ((line = reader.readLine()) != null) {
                lines.add(line);
            }
            return true;
        } catch (IOException | SecurityException e) {
            return false;
        }
    }

    private byte[] buildPrintData() throws IOException {
        StringBuilder text = new StringBuilder();
        boolean printLogo = false;
        for (String line : lines) {
            if (LOGO_DIRECTIVE.equals(line.trim())) {
                printLogo = true;
                continue;
            }
            text.append(line).append('\n');
        }
        byte[] textData = text.append("\n\n\n\n").toString().getBytes("GBK");
        byte[] logo = printLogo ? loadLogo() : null;
        int logoLength = logo == null ? 0 : logo.length;
        byte[] data = new byte[logoLength + textData.length + SendCut.length];
        if (logo != null) {
            System.arraycopy(logo, 0, data, 0, logoLength);
        }
        System.arraycopy(textData, 0, data, logoLength, textData.length);
        System.arraycopy(SendCut, 0, data, logoLength + textData.length, SendCut.length);
        return data;
    }

    private byte[] loadLogo() {
        File file = new File(Environment.getExternalStorageDirectory(), LOGO_PATH);
        BitmapFactory.Options options = new BitmapFactory.Options();
        try {
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getPath(), options);
            if (options.outWidth <= 0 || options.outHeight <= 0) return null;

            options.inSampleSize = 1;
            while (options.outWidth / options.inSampleSize >= MAX_LOGO_WIDTH * 2
                    || options.outHeight / options.inSampleSize >= MAX_LOGO_HEIGHT * 2) {
                options.inSampleSize *= 2;
            }
            options.inJustDecodeBounds = false;
            options.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap logo = BitmapFactory.decodeFile(file.getPath(), options);
            if (logo == null) return null;

            float scale = Math.min(1f, Math.min(
                    (float) MAX_LOGO_WIDTH / logo.getWidth(),
                    (float) MAX_LOGO_HEIGHT / logo.getHeight()));
            int width = Math.max(1, Math.round(logo.getWidth() * scale));
            int height = Math.max(1, Math.round(logo.getHeight() * scale));
            return encodeLogo(Bitmap.createScaledBitmap(logo, width, height, true));
        } catch (SecurityException e) {
            return null;
        }
    }

    private byte[] encodeLogo(Bitmap logo) {
        int width = logo.getWidth();
        int height = logo.getHeight();
        int bytesPerRow = PRINT_WIDTH / 8;
        int leftPadding = (PRINT_WIDTH - width) / 2;

        // GS v 0 takes width in bytes and height in dots. Mode and high bytes are zero.
        byte[] raster = new byte[8 + bytesPerRow * height];
        raster[0] = 0x1d;
        raster[1] = 0x76;
        raster[2] = 0x30;
        raster[4] = (byte) bytesPerRow;
        raster[6] = (byte) height;

        int[] pixels = new int[width];
        for (int y = 0; y < height; y++) {
            logo.getPixels(pixels, 0, width, 0, y, width, 1);
            int rowOffset = 8 + y * bytesPerRow;
            for (int x = 0; x < width; x++) {
                int pixel = pixels[x];
                int luminance = (299 * Color.red(pixel) + 587 * Color.green(pixel)
                        + 114 * Color.blue(pixel)) / 1000;
                // Treat transparent pixels as white paper.
                int darkness = (255 - luminance) * Color.alpha(pixel) / 255;
                if (darkness >= 128) {
                    int dot = leftPadding + x;
                    raster[rowOffset + dot / 8] |= (byte) (0x80 >> (dot % 8));
                }
            }
        }
        return raster;
    }
}