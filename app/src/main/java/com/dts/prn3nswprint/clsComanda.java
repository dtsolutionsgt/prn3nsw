package com.dts.prn3nswprint;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.os.Environment;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;

class clsComanda {

    public String tipo,nombre,IP,error;
    public ArrayList<String> lines= new ArrayList<String>();

    private final Context cont;
    private File printFile;
    private long loadedLength;
    private long loadedModifiedTime;

    private static final String PAPER_CUT = "\u001DV\u0001";
    private static final String LOGO_PATH = "mPosFotos/mposlogo.png";
    private static final String LOGO_DIRECTIVE = "@@pic " + LOGO_PATH;
    private static final int PRINT_WIDTH = 576;
    private static final int MAX_LOGO_WIDTH = 384;
    private static final int MAX_LOGO_HEIGHT = 192;
    private static final byte[] OPEN_DRAWER = {0x1b, 0x70, 0x00, 0x1e, (byte) 0xff, 0x00};

    public clsComanda(Context context) {
        cont = context;
    }

    public boolean cargar(String fname) {
        printFile = new File(Environment.getExternalStorageDirectory(), fname);
        loadedLength = printFile.length();
        loadedModifiedTime = printFile.lastModified();
        lines.clear();

        try (BufferedReader reader = new BufferedReader(new FileReader(printFile))) {
            tipo = reader.readLine();
            nombre = reader.readLine();
            IP = reader.readLine();
            if (IP == null) return false;

            String line;
            while ((line = reader.readLine()) != null) {
                lines.add(line);
            }
            return isCurrentPrintFile();
        } catch (IOException | SecurityException e) {
            return false;
        }
    }

    public boolean print(int copies, boolean openDrawer) {
        Socketmanager socket = new Socketmanager(cont);
        socket.mstrIp = IP;
        int sent = 0;
        try {
            byte[] document = buildPrintData();
            boolean connected = false;
            for (int attempt = 0; attempt < 3 && !connected; attempt++) {
                connected = socket.connect();
            }
            if (!connected) {
                error = "No se pudo conectar a la impresora " + IP + ".";
                return false;
            }

            while (sent < copies && socket.write(document)) {
                sent++;
            }
            if (sent < copies) {
                error = "No se pudo enviar el ejemplar " + (sent + 1) + " de " + copies + ".";
                return false;
            }

            boolean drawerSent = !openDrawer || socket.write(OPEN_DRAWER);
            if (isCurrentPrintFile() && !printFile.delete()) {
                error = "Se enviaron los ejemplares, pero no se pudo borrar el archivo de impresión.";
                if (!drawerSent) error += " Tampoco se pudo enviar la orden de apertura de gaveta.";
                return false;
            }
            if (!drawerSent) {
                error = "Se enviaron los ejemplares, pero no se pudo enviar la orden de apertura de gaveta.";
                return false;
            }
            return true;
        } catch (IOException | RuntimeException e) {
            error = e.getMessage() == null ? "Error de impresión por Ethernet." : e.getMessage();
            return false;
        } finally {
            socket.close();
        }
    }

    private boolean isCurrentPrintFile() {
        return printFile.isFile() && printFile.length() == loadedLength
                && printFile.lastModified() == loadedModifiedTime;
    }

    private byte[] buildPrintData() throws IOException {
        StringBuilder text = new StringBuilder(" ");
        boolean printLogo = false;
        for (String line : lines) {
            if (LOGO_DIRECTIVE.equals(line.trim())) {
                printLogo = true;
                continue;
            }
            text.append(line).append('\n');
        }
        text.append("\n\n\n\n").append(PAPER_CUT);
        byte[] textData = text.toString().getBytes("GBK");

        if (!printLogo) return textData;

        byte[] logo = loadLogo();
        if (logo == null) return textData;

        byte[] data = Arrays.copyOf(logo, logo.length + textData.length);
        System.arraycopy(textData, 0, data, logo.length, textData.length);
        return data;
    }

    private byte[] loadLogo() {
        File file = new File(printFile.getParentFile(), LOGO_PATH);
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

        // GS v 0 takes the width in bytes and the height in dots.
        // Mode and both dimension high bytes are zero for these limits.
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
