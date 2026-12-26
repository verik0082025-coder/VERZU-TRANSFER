package com.verzu.transfer;

import android.Manifest;
import android.app.Activity;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.res.AssetFileDescriptor;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.SoftApConfiguration;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiManager;
import android.net.wifi.WifiNetworkSpecifier;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.documentfile.provider.DocumentFile;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.integration.android.IntentIntegrator;
import com.google.zxing.integration.android.IntentResult;

import org.json.JSONObject;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLConnection;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int REQUEST_SOURCE = 101;
    private static final int REQUEST_DESTINATION = 102;
    private static final int MAGIC = 0x56525A55;
    private static final int PROTOCOL_VERSION = 1;
    private static final int PORT = 38472;
    private static final int BUFFER_SIZE = 256 * 1024;

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final List<DocumentFile> sourceFolders = new ArrayList<>();
    private WifiManager wifiManager;
    private ConnectivityManager connectivityManager;
    private WifiManager.LocalOnlyHotspotReservation hotspotReservation;
    private ConnectivityManager.NetworkCallback networkCallback;
    private ServerSocket serverSocket;
    private Socket activeSocket;
    private DocumentFile destinationFolder;
    private TextView statusView;
    private TextView foldersView;
    private ImageView qrView;
    private String sessionToken;
    private boolean stopped;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        wifiManager = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
        connectivityManager = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        buildUi();
        setStatus("Готово. Выберите отправку или получение.");
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(24), dp(20), dp(24));
        root.setBackgroundColor(Color.rgb(13, 17, 28));

        TextView title = new TextView(this);
        title.setText("VERZU TRANSFER");
        title.setTextColor(Color.WHITE);
        title.setTextSize(27);
        title.setGravity(Gravity.CENTER);
        title.setTypeface(null, 1);
        root.addView(title, matchWrap());

        TextView subtitle = new TextView(this);
        subtitle.setText("Прямая передача файлов между Android-телефонами");
        subtitle.setTextColor(Color.LTGRAY);
        subtitle.setTextSize(14);
        subtitle.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams subParams = matchWrap();
        subParams.bottomMargin = dp(20);
        root.addView(subtitle, subParams);

        addButton(root, "ВЫБРАТЬ ПАПКИ ДЛЯ ОТПРАВКИ", v -> chooseFolder(REQUEST_SOURCE));
        addButton(root, "СОЗДАТЬ СОЕДИНЕНИЕ И ОТПРАВИТЬ", v ->
                ensureWifiPermission(this::startSender));
        addButton(root, "ВЫБРАТЬ ПАПКУ ДЛЯ ПРИЁМА", v -> chooseFolder(REQUEST_DESTINATION));
        addButton(root, "ПОЛУЧИТЬ ПО QR-КОДУ", v -> ensureWifiPermission(() ->
                new IntentIntegrator(this)
                        .setDesiredBarcodeFormats(IntentIntegrator.QR_CODE)
                        .setPrompt("Наведите камеру на QR-код отправителя")
                        .setBeepEnabled(false)
                        .setOrientationLocked(true)
                        .initiateScan()));
        addButton(root, "ОСТАНОВИТЬ / ОТКЛЮЧИТЬ", v -> stopTransfer());

        foldersView = new TextView(this);
        foldersView.setTextColor(Color.LTGRAY);
        foldersView.setTextSize(13);
        foldersView.setPadding(0, dp(12), 0, dp(8));
        root.addView(foldersView, matchWrap());
        refreshFolders();

        qrView = new ImageView(this);
        qrView.setAdjustViewBounds(true);
        qrView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        qrView.setBackgroundColor(Color.WHITE);
        LinearLayout.LayoutParams qrParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(280));
        qrParams.topMargin = dp(10);
        qrParams.bottomMargin = dp(10);
        root.addView(qrView, qrParams);
        qrView.setVisibility(View.GONE);

        statusView = new TextView(this);
        statusView.setTextColor(Color.WHITE);
        statusView.setTextSize(15);
        statusView.setGravity(Gravity.CENTER);
        statusView.setPadding(dp(8), dp(18), dp(8), dp(12));
        root.addView(statusView, matchWrap());

        scroll.addView(root);
        setContentView(scroll);
    }

    private void addButton(LinearLayout parent, String label, View.OnClickListener listener) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(14);
        button.setOnClickListener(listener);
        LinearLayout.LayoutParams params = matchWrap();
        params.bottomMargin = dp(8);
        parent.addView(button, params);
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void setStatus(String message) {
        runOnUiThread(() -> {
            if (statusView != null) statusView.setText(message);
        });
    }

    private void refreshFolders() {
        if (foldersView == null) return;
        StringBuilder text = new StringBuilder("Папки отправки: ");
        text.append(sourceFolders.size());
        for (DocumentFile folder : sourceFolders) {
            text.append("\n• ").append(folder.getName());
        }
        text.append("\nПапка приёма: ")
                .append(destinationFolder == null ? "не выбрана" : destinationFolder.getName());
        foldersView.setText(text.toString());
    }

    private void chooseFolder(int requestCode) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION);
        startActivityForResult(intent, requestCode);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        IntentResult scan = IntentIntegrator.parseActivityResult(requestCode, resultCode, data);
        if (scan != null) {
            if (scan.getContents() != null) handleQr(scan.getContents());
            return;
        }
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        android.net.Uri uri = data.getData();
        try {
            int flags = data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            getContentResolver().takePersistableUriPermission(uri, flags);
        } catch (Exception ignored) { }

        DocumentFile folder = DocumentFile.fromTreeUri(this, uri);
        if (folder == null || !folder.isDirectory()) {
            setStatus("Не удалось открыть выбранную папку.");
            return;
        }
        if (requestCode == REQUEST_SOURCE) {
            sourceFolders.add(folder);
        } else if (requestCode == REQUEST_DESTINATION) {
            destinationFolder = folder;
        }
        refreshFolders();
        setStatus("Папка добавлена.");
    }

    private void ensureWifiPermission(Runnable action) {
        String permission = Build.VERSION.SDK_INT >= 33
                ? "android.permission.NEARBY_WIFI_DEVICES"
                : Manifest.permission.ACCESS_FINE_LOCATION;
        if (Build.VERSION.SDK_INT >= 33 || checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) {
            if (Build.VERSION.SDK_INT < 33 || checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) {
                action.run();
                return;
            }
        }
        requestPermissions(new String[]{permission}, 77);
        pendingPermissionAction = action;
    }

    private Runnable pendingPermissionAction;

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 77 && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            Runnable action = pendingPermissionAction;
            pendingPermissionAction = null;
            if (action != null) action.run();
        } else if (requestCode == 77) {
            setStatus("Нужно разрешение «Устройства поблизости» для прямого Wi-Fi-соединения.");
        }
    }

    private void startSender() {
        if (sourceFolders.isEmpty()) {
            setStatus("Сначала выберите одну или несколько папок для отправки.");
            return;
        }
        stopTransfer();
        stopped = false;
        sessionToken = UUID.randomUUID().toString();
        try {
            serverSocket = new ServerSocket(PORT);
        } catch (Exception e) {
            setStatus("Не удалось открыть порт передачи: " + e.getMessage());
            return;
        }
        setStatus("Создаём временную Wi-Fi-сеть…");
        wifiManager.startLocalOnlyHotspot(new WifiManager.LocalOnlyHotspotCallback() {
            @Override
            public void onStarted(WifiManager.LocalOnlyHotspotReservation reservation) {
                hotspotReservation = reservation;
                try {
                    String ssid;
                    String password;
                    if (Build.VERSION.SDK_INT >= 30) {
                        SoftApConfiguration config = reservation.getSoftApConfiguration();
                        ssid = config.getSsid();
                        password = config.getPassphrase();
                    } else {
                        WifiConfiguration config = reservation.getWifiConfiguration();
                        ssid = unquote(config.SSID);
                        password = unquote(config.preSharedKey);
                    }
                    String ip = findHotspotAddress();
                    if (ip == null) ip = "192.168.43.1";
                    JSONObject payload = new JSONObject();
                    payload.put("app", "VERZU-TRANSFER");
                    payload.put("ssid", ssid);
                    payload.put("password", password);
                    payload.put("ip", ip);
                    payload.put("port", PORT);
                    payload.put("token", sessionToken);
                    showQr(payload.toString());
                    setStatus("Сеть создана. На новом телефоне нажмите «Получить по QR-коду» и отсканируйте код.\nWi-Fi: " + ssid + "\nIP: " + ip);
                    io.execute(MainActivity.this::acceptAndSend);
                } catch (Exception e) {
                    setStatus("Ошибка настройки точки доступа: " + e.getMessage());
                    stopTransfer();
                }
            }

            @Override
            public void onStopped() {
                setStatus("Временная Wi-Fi-сеть остановлена.");
            }

            @Override
            public void onFailed(int reason) {
                setStatus("Не удалось создать Wi-Fi-сеть. Код ошибки: " + reason);
                stopTransfer();
            }
        }, new Handler(Looper.getMainLooper()));
    }

    private String unquote(String value) {
        if (value == null) return "";
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }

    private String findHotspotAddress() {
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                NetworkInterface network = interfaces.nextElement();
                String name = network.getName().toLowerCase(Locale.ROOT);
                if (!name.contains("wlan") && !name.contains("ap") && !name.contains("wifi")) continue;
                Enumeration<InetAddress> addresses = network.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress address = addresses.nextElement();
                    if (address instanceof Inet4Address && address.isSiteLocalAddress()
                            && !address.isLoopbackAddress()) return address.getHostAddress();
                }
            }
        } catch (Exception ignored) { }
        return null;
    }

    private void showQr(String text) {
        try {
            BitMatrix matrix = new MultiFormatWriter().encode(text, BarcodeFormat.QR_CODE, 560, 560);
            Bitmap bitmap = Bitmap.createBitmap(560, 560, Bitmap.Config.RGB_565);
            for (int x = 0; x < 560; x++) {
                for (int y = 0; y < 560; y++) {
                    bitmap.setPixel(x, y, matrix.get(x, y) ? Color.BLACK : Color.WHITE);
                }
            }
            runOnUiThread(() -> {
                qrView.setImageBitmap(bitmap);
                qrView.setVisibility(View.VISIBLE);
            });
        } catch (Exception e) {
            setStatus("Не удалось создать QR-код: " + e.getMessage());
        }
    }

    private void acceptAndSend() {
        List<FileEntry> entries = new ArrayList<>();
        for (DocumentFile folder : sourceFolders) {
            collectFiles(folder, safeName(folder.getName()) + "/", entries);
        }
        if (entries.isEmpty()) {
            setStatus("В выбранных папках не найдено файлов.");
            return;
        }
        try (Socket socket = serverSocket.accept()) {
            activeSocket = socket;
            socket.setSoTimeout(0);
            DataInputStream in = new DataInputStream(socket.getInputStream());
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            String receivedToken = in.readUTF();
            if (!sessionToken.equals(receivedToken)) throw new SecurityException("Неверный код сессии");
            out.writeInt(MAGIC);
            out.writeInt(PROTOCOL_VERSION);
            out.writeInt(entries.size());
            out.flush();

            byte[] buffer = new byte[BUFFER_SIZE];
            long total = 0;
            for (int index = 0; index < entries.size(); index++) {
                FileEntry entry = entries.get(index);
                out.writeUTF(entry.path);
                out.writeLong(entry.length);
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                long sent = 0;
                try (InputStream input = getContentResolver().openInputStream(entry.file.getUri())) {
                    if (input == null) throw new IllegalStateException("Не удалось открыть " + entry.path);
                    while (sent < entry.length) {
                        int wanted = (int) Math.min(buffer.length, entry.length - sent);
                        int read = input.read(buffer, 0, wanted);
                        if (read < 0) throw new IllegalStateException("Файл изменился во время передачи: " + entry.path);
                        out.write(buffer, 0, read);
                        digest.update(buffer, 0, read);
                        sent += read;
                        total += read;
                        if ((total & 0xFFFFFF) < buffer.length) {
                            final long current = total;
                            final int fileNo = index + 1;
                            setStatus("Передача: " + fileNo + "/" + entries.size()
                                    + "\nОтправлено: " + formatBytes(current));
                        }
                    }
                }
                out.writeUTF(hex(digest.digest()));
                out.flush();
            }
            out.writeUTF("DONE");
            out.flush();
            setStatus("Передача завершена. Файлов: " + entries.size()
                    + "\nОбъём: " + formatBytes(total));
        } catch (Exception e) {
            if (!stopped) setStatus("Передача прервана: " + e.getMessage());
        } finally {
            activeSocket = null;
        }
    }

    private long getFileLength(DocumentFile file) {
        try (AssetFileDescriptor descriptor =
                     getContentResolver().openAssetFileDescriptor(file.getUri(), "r")) {
            if (descriptor != null && descriptor.getLength() >= 0) {
                return descriptor.getLength();
            }
        } catch (Exception ignored) { }
        long fallback = file.length();
        return Math.max(0, fallback);
    }

    private void collectFiles(DocumentFile folder, String prefix, List<FileEntry> result) {
        DocumentFile[] children = folder.listFiles();
        for (DocumentFile child : children) {
            String name = safeName(child.getName());
            if (child.isDirectory()) {
                collectFiles(child, prefix + name + "/", result);
            } else if (child.isFile()) {
                long length = getFileLength(child);
                result.add(new FileEntry(child, prefix + name, length));
            }
        }
    }

    private String safeName(String name) {
        if (name == null || name.trim().isEmpty()) return "unnamed";
        return name.replace("/", "_").replace("\\", "_");
    }

    private void handleQr(String raw) {
        try {
            JSONObject json = new JSONObject(raw);
            if (!"VERZU-TRANSFER".equals(json.optString("app"))) {
                setStatus("Это не QR-код VERZU Transfer.");
                return;
            }
            if (destinationFolder == null) {
                setStatus("Сначала выберите папку для приёма.");
                return;
            }
            String ssid = json.getString("ssid");
            String password = json.getString("password");
            String ip = json.getString("ip");
            int port = json.getInt("port");
            String token = json.getString("token");
            connectToSender(ssid, password, ip, port, token);
        } catch (Exception e) {
            setStatus("Не удалось прочитать QR-код: " + e.getMessage());
        }
    }

    private void connectToSender(String ssid, String password, String ip, int port, String token) {
        if (Build.VERSION.SDK_INT < 29) {
            setStatus("Для прямого подключения требуется Android 10 или новее.");
            return;
        }
        try {
            WifiNetworkSpecifier specifier = new WifiNetworkSpecifier.Builder()
                    .setSsid(ssid)
                    .setWpa2Passphrase(password)
                    .build();
            NetworkRequest request = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .setNetworkSpecifier(specifier)
                    .build();
            networkCallback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    connectivityManager.bindProcessToNetwork(network);
                    setStatus("Телефоны соединены. Начинаем приём файлов…");
                    io.execute(() -> receiveFiles(ip, port, token));
                }

                @Override
                public void onUnavailable() {
                    setStatus("Не удалось подключиться к Wi-Fi-сети отправителя.");
                }

                @Override
                public void onLost(Network network) {
                    connectivityManager.bindProcessToNetwork(null);
                    if (!stopped) setStatus("Соединение Wi-Fi потеряно.");
                }
            };
            connectivityManager.requestNetwork(request, networkCallback);
            setStatus("Подтвердите подключение к сети отправителя в системном окне Android.");
        } catch (Exception e) {
            setStatus("Ошибка подключения: " + e.getMessage());
        }
    }

    private void receiveFiles(String ip, int port, String token) {
        long received = 0;
        int verified = 0;
        try (Socket socket = new Socket()) {
            activeSocket = socket;
            socket.connect(new java.net.InetSocketAddress(ip, port), 20000);
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            DataInputStream in = new DataInputStream(socket.getInputStream());
            out.writeUTF(token);
            out.flush();
            int magic = in.readInt();
            int version = in.readInt();
            if (magic != MAGIC || version != PROTOCOL_VERSION) {
                throw new IllegalStateException("Несовместимый протокол передачи");
            }
            int count = in.readInt();
            byte[] buffer = new byte[BUFFER_SIZE];
            for (int i = 0; i < count; i++) {
                String relativePath = in.readUTF();
                long length = in.readLong();
                DocumentFile target = createTargetFile(relativePath);
                if (target == null) throw new IllegalStateException("Не удалось создать файл: " + relativePath);
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                try (OutputStream output = getContentResolver().openOutputStream(target.getUri(), "w")) {
                    if (output == null) throw new IllegalStateException("Нет доступа к папке приёма");
                    long remaining = length;
                    while (remaining > 0) {
                        int read = in.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                        if (read < 0) throw new IllegalStateException("Соединение оборвалось внутри файла");
                        output.write(buffer, 0, read);
                        digest.update(buffer, 0, read);
                        remaining -= read;
                        received += read;
                    }
                    output.flush();
                }
                String expectedHash = in.readUTF();
                String actualHash = hex(digest.digest());
                if (!actualHash.equalsIgnoreCase(expectedHash)) {
                    target.delete();
                    throw new SecurityException("SHA-256 не совпал: " + relativePath);
                }
                String partName = target.getName();
                String finalName = partName != null && partName.endsWith(".verzu-part")
                        ? partName.substring(0, partName.length() - ".verzu-part".length())
                        : partName;
                if (finalName == null || !target.renameTo(finalName)) {
                    target.delete();
                    throw new IllegalStateException("Не удалось завершить запись файла: " + relativePath);
                }
                verified++;
                final int done = verified;
                final long bytes = received;
                setStatus("Приём и проверка: " + done + "/" + count
                        + "\nПолучено: " + formatBytes(bytes));
            }
            String end = in.readUTF();
            if (!"DONE".equals(end)) throw new IllegalStateException("Передача завершилась некорректно");
            setStatus("Готово. Проверено файлов: " + verified
                    + "\nПолучено: " + formatBytes(received));
        } catch (Exception e) {
            if (!stopped) setStatus("Приём прерван: " + e.getMessage());
        } finally {
            activeSocket = null;
            if (connectivityManager != null) connectivityManager.bindProcessToNetwork(null);
        }
    }

    private DocumentFile createTargetFile(String relativePath) throws Exception {
        if (relativePath.startsWith("/") || relativePath.contains("\\")
                || relativePath.contains("../") || relativePath.equals("..")) {
            throw new SecurityException("Недопустимый путь файла");
        }
        String[] parts = relativePath.split("/");
        if (parts.length == 0) throw new SecurityException("Пустой путь");
        DocumentFile parent = destinationFolder;
        for (int i = 0; i < parts.length - 1; i++) {
            String dirName = safeName(parts[i]);
            DocumentFile next = parent.findFile(dirName);
            if (next == null || !next.isDirectory()) {
                String unique = uniqueName(parent, dirName);
                next = parent.createDirectory(unique);
            }
            if (next == null) throw new IllegalStateException("Не удалось создать папку");
            parent = next;
        }
        String name = uniqueName(parent, safeName(parts[parts.length - 1]));
        String mime = URLConnection.guessContentTypeFromName(name);
        if (mime == null) mime = "application/octet-stream";
        String partName = name + ".verzu-part";
        DocumentFile stalePart = parent.findFile(partName);
        if (stalePart != null) stalePart.delete();
        return parent.createFile(mime, partName);
    }

    private String uniqueName(DocumentFile parent, String requested) {
        if (parent.findFile(requested) == null) return requested;
        int dot = requested.lastIndexOf('.');
        String base = dot > 0 ? requested.substring(0, dot) : requested;
        String ext = dot > 0 ? requested.substring(dot) : "";
        for (int i = 2; i < 10000; i++) {
            String candidate = base + " (" + i + ")" + ext;
            if (parent.findFile(candidate) == null) return candidate;
        }
        return UUID.randomUUID() + "-" + requested;
    }

    private void stopTransfer() {
        stopped = true;
        try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) { }
        try { if (activeSocket != null) activeSocket.close(); } catch (Exception ignored) { }
        try { if (hotspotReservation != null) hotspotReservation.close(); } catch (Exception ignored) { }
        hotspotReservation = null;
        if (networkCallback != null && connectivityManager != null) {
            try { connectivityManager.unregisterNetworkCallback(networkCallback); } catch (Exception ignored) { }
            networkCallback = null;
        }
        if (connectivityManager != null) connectivityManager.bindProcessToNetwork(null);
        if (qrView != null) qrView.setVisibility(View.GONE);
        setStatus("Соединение остановлено.");
    }

    private String formatBytes(long bytes) {
        double value = bytes;
        String[] units = {"Б", "КБ", "МБ", "ГБ", "ТБ"};
        int index = 0;
        while (value >= 1024 && index < units.length - 1) {
            value /= 1024;
            index++;
        }
        return String.format(Locale.US, "%.2f %s", value, units[index]);
    }

    private String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) result.append(String.format(Locale.US, "%02x", value & 0xff));
        return result.toString();
    }

    @Override
    protected void onDestroy() {
        stopTransfer();
        io.shutdownNow();
        super.onDestroy();
    }

    private static final class FileEntry {
        final DocumentFile file;
        final String path;
        final long length;

        FileEntry(DocumentFile file, String path, long length) {
            this.file = file;
            this.path = path;
            this.length = length;
        }
    }
}
