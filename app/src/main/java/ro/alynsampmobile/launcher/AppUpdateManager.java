package ro.alynsampmobile.launcher;

import android.app.ProgressDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.core.content.FileProvider;

import com.joom.paranoid.Obfuscate;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.TimeUnit;

import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

@Obfuscate
public final class AppUpdateManager {
    private static final String TAG = "AppUpdateManager";
    private static final String RELEASE_API =
            "https://api.github.com/repos/gabydndytb-sketch/SAMP-MOBILE-CEF-LAUNCHER-AGUSSAMP/releases/latest";
    private static final String RELEASE_DOWNLOAD_PREFIX =
            "https://github.com/gabydndytb-sketch/SAMP-MOBILE-CEF-LAUNCHER-AGUSSAMP/releases/download/";
    private static final String APK_NAME = "alyn_sampmobile.apk";
    private static final String UPDATE_PREFERENCES = "app_update";
    private static final String VERSION_BEFORE_INSTALL = "version_before_install";

    private final MainActivity activity;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final OkHttpClient httpClient = new OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.MINUTES)
            .callTimeout(15, TimeUnit.MINUTES)
            .build();

    private Call updateCheckCall;
    private Call activeCall;
    private boolean updateCheckInProgress;
    private boolean updateCheckRequestedByUser;
    private ProgressDialog progressDialog;
    private File pendingInstallFile;

    public AppUpdateManager(MainActivity activity) {
        this.activity = activity;
    }

    static boolean consumePendingAppUpdate(Context context) {
        SharedPreferences preferences =
                context.getSharedPreferences(UPDATE_PREFERENCES, Context.MODE_PRIVATE);
        String previousVersion = preferences.getString(VERSION_BEFORE_INSTALL, null);
        if (previousVersion == null) {
            return false;
        }
        preferences.edit().remove(VERSION_BEFORE_INSTALL).apply();
        return !previousVersion.equals(BuildConfig.VERSION_NAME);
    }

    public void checkForUpdate() {
        checkForUpdate(false);
    }

    public void checkForUpdate(boolean userInitiated) {
        if (userInitiated) {
            updateCheckRequestedByUser = true;
            Toast.makeText(activity, "Se verifică actualizările...", Toast.LENGTH_SHORT).show();
        }
        if (updateCheckInProgress) {
            return;
        }
        updateCheckInProgress = true;

        Request request = new Request.Builder()
                .url(RELEASE_API)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "SAMP-Mobile-Launcher")
                .build();

        updateCheckCall = httpClient.newCall(request);
        updateCheckCall.enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                if (call.isCanceled()) {
                    return;
                }
                Log.w(TAG, "Could not check for app updates", e);
                mainHandler.post(() -> finishUpdateCheck(() ->
                        showDownloadError("Nu s-a putut verifica actualizarea. Verifică conexiunea la internet și încearcă din nou.")));
            }

            @Override
            public void onResponse(Call call, Response response) {
                try (Response ignored = response) {
                    if (!response.isSuccessful() || response.body() == null) {
                        throw new IOException("GitHub release check returned HTTP " + response.code());
                    }

                    JSONObject release = new JSONObject(response.body().string());
                    String latestVersion = release.getString("tag_name");
                    if (compareVersions(latestVersion, BuildConfig.VERSION_NAME) <= 0) {
                        mainHandler.post(() -> finishUpdateCheck(AppUpdateManager.this::showUpToDate));
                        return;
                    }

                    String downloadUrl = findApkDownloadUrl(release.getJSONArray("assets"));
                    mainHandler.post(() -> finishUpdateCheck(
                            () -> showUpdatePrompt(latestVersion, downloadUrl), true));
                } catch (IOException | JSONException | NumberFormatException e) {
                    Log.w(TAG, "Could not read the latest app release", e);
                    mainHandler.post(() -> finishUpdateCheck(() ->
                            showDownloadError("Nu s-a putut verifica actualizarea. Încearcă din nou mai târziu.")));
                }
            }
        });
    }

    private void finishUpdateCheck(Runnable userResult) {
        finishUpdateCheck(userResult, false);
    }

    private void finishUpdateCheck(Runnable userResult, boolean showWhenAutomatic) {
        boolean notifyUser = updateCheckRequestedByUser;
        updateCheckRequestedByUser = false;
        updateCheckInProgress = false;
        updateCheckCall = null;

        if (activity.isFinishing() || activity.isDestroyed()
                || (!notifyUser && !showWhenAutomatic)) {
            return;
        }
        userResult.run();
    }

    private void showUpToDate() {
        new AlertDialog.Builder(activity)
                .setTitle("Actualizări")
                .setMessage("Folosești cea mai recentă versiune (" + BuildConfig.VERSION_NAME + ").")
                .setPositiveButton("Bine", null)
                .show();
    }

    private static int compareVersions(String latestVersion, String currentVersion) {
        String[] latestParts = parseVersion(latestVersion);
        String[] currentParts = parseVersion(currentVersion);
        int partCount = Math.max(latestParts.length, currentParts.length);

        for (int i = 0; i < partCount; i++) {
            long latest = i < latestParts.length ? Long.parseLong(latestParts[i]) : 0;
            long current = i < currentParts.length ? Long.parseLong(currentParts[i]) : 0;
            if (latest != current) {
                return Long.compare(latest, current);
            }
        }
        return 0;
    }

    private static String[] parseVersion(String version) {
        String normalized = version.replaceFirst("^[vV]", "");
        if (!normalized.matches("\\d+(\\.\\d+)*")) {
            throw new NumberFormatException("Unsupported version tag: " + version);
        }
        return normalized.split("\\.");
    }

    private static String findApkDownloadUrl(JSONArray assets) throws JSONException, IOException {
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.getJSONObject(i);
            if (APK_NAME.equals(asset.optString("name"))) {
                String url = asset.getString("browser_download_url");
                if (url.startsWith(RELEASE_DOWNLOAD_PREFIX)) {
                    return url;
                }
                throw new IOException("APK release asset has an unexpected download URL");
            }
        }
        throw new IOException("Latest release does not contain " + APK_NAME);
    }

    private void showUpdatePrompt(String latestVersion, String downloadUrl) {
        if (activity.isFinishing() || activity.isDestroyed()) {
            return;
        }

        new AlertDialog.Builder(activity)
                .setTitle("Actualizare disponibilă")
                .setMessage("Versiunea " + latestVersion + " este disponibilă. Vrei să o descarci acum?")
                .setNegativeButton("Mai târziu", null)
                .setPositiveButton("Actualizează", (dialog, which) -> downloadAndInstall(downloadUrl))
                .show();
    }

    private void downloadAndInstall(String downloadUrl) {
        File externalFilesDir = activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (externalFilesDir == null) {
            showDownloadError("Nu s-a putut accesa spațiul de stocare pentru descărcare.");
            return;
        }

        File downloadsDir = new File(externalFilesDir, "app-update");
        if (!downloadsDir.exists() && !downloadsDir.mkdirs()) {
            showDownloadError("Nu s-a putut pregăti spațiul pentru descărcare.");
            return;
        }

        File temporaryFile = new File(downloadsDir, APK_NAME + ".part");
        File apkFile = new File(downloadsDir, APK_NAME);
        Request request = new Request.Builder()
                .url(downloadUrl)
                .header("User-Agent", "SAMP-Mobile-Launcher")
                .build();

        activeCall = httpClient.newCall(request);
        showDownloadProgress();
        activeCall.enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                temporaryFile.delete();
                if (!call.isCanceled()) {
                    mainHandler.post(() -> showDownloadError("Descărcarea actualizării a eșuat."));
                    Log.e(TAG, "APK download failed", e);
                }
            }

            @Override
            public void onResponse(Call call, Response response) {
                try (Response ignored = response) {
                    if (!response.isSuccessful() || response.body() == null) {
                        throw new IOException("APK download returned HTTP " + response.code());
                    }

                    ResponseBody body = response.body();
                    long totalBytes = body.contentLength();
                    long downloadedBytes = copyApk(call, body, temporaryFile, totalBytes);
                    if (downloadedBytes == 0 || !isZipFile(temporaryFile)) {
                        throw new IOException("Downloaded file is not a valid APK archive");
                    }
                    if (apkFile.exists() && !apkFile.delete()) {
                        throw new IOException("Could not replace the previous APK download");
                    }
                    if (!temporaryFile.renameTo(apkFile)) {
                        throw new IOException("Could not finalize the APK download");
                    }

                    mainHandler.post(() -> {
                        dismissProgress();
                        if (!activity.isFinishing() && !activity.isDestroyed()) {
                            installApk(apkFile);
                        }
                    });
                } catch (IOException e) {
                    temporaryFile.delete();
                    if (call.isCanceled()) {
                        return;
                    }
                    Log.e(TAG, "APK download failed", e);
                    mainHandler.post(() -> showDownloadError("Descărcarea actualizării a eșuat."));
                }
            }
        });
    }

    private long copyApk(Call call, ResponseBody body, File destination, long totalBytes) throws IOException {
        long downloadedBytes = 0;
        long lastProgressUpdate = 0;
        byte[] buffer = new byte[16 * 1024];

        if (totalBytes > 0) {
            mainHandler.post(() -> setProgressIndeterminate(false));
        }

        try (InputStream input = body.byteStream();
             FileOutputStream output = new FileOutputStream(destination, false)) {
            int bytesRead;
            while ((bytesRead = input.read(buffer)) != -1) {
                if (call.isCanceled()) {
                    throw new IOException("APK download cancelled");
                }
                output.write(buffer, 0, bytesRead);
                downloadedBytes += bytesRead;

                long now = System.currentTimeMillis();
                if (totalBytes > 0 && now - lastProgressUpdate >= 100) {
                    lastProgressUpdate = now;
                    int progress = (int) (downloadedBytes * 100 / totalBytes);
                    mainHandler.post(() -> updateProgress(progress));
                }
            }
        }
        if (call.isCanceled()) {
            throw new IOException("APK download cancelled");
        }
        return downloadedBytes;
    }

    private static boolean isZipFile(File file) throws IOException {
        try (FileInputStream input = new FileInputStream(file)) {
            return input.read() == 'P' && input.read() == 'K'
                    && input.read() == 3 && input.read() == 4;
        }
    }

    private void showDownloadProgress() {
        progressDialog = new ProgressDialog(activity);
        progressDialog.setTitle("Se descarcă actualizarea");
        progressDialog.setMessage("Pregătire...");
        progressDialog.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        progressDialog.setMax(100);
        progressDialog.setIndeterminate(true);
        progressDialog.setCancelable(false);
        progressDialog.setButton(DialogInterface.BUTTON_NEGATIVE, "Anulează",
                (dialog, which) -> {
                    if (activeCall != null) {
                        activeCall.cancel();
                    }
                    dismissProgress();
                });
        progressDialog.show();
    }

    private void setProgressIndeterminate(boolean indeterminate) {
        if (progressDialog != null && progressDialog.isShowing()) {
            progressDialog.setIndeterminate(indeterminate);
            progressDialog.setMessage("Descărcarea APK-ului...");
        }
    }

    private void updateProgress(int progress) {
        if (progressDialog != null && progressDialog.isShowing()) {
            progressDialog.setProgress(progress);
            progressDialog.setMessage("Descărcarea APK-ului: " + progress + "%");
        }
    }

    private void showDownloadError(String message) {
        dismissProgress();
        if (!activity.isFinishing() && !activity.isDestroyed()) {
            new AlertDialog.Builder(activity)
                    .setTitle("Actualizare")
                    .setMessage(message)
                    .setPositiveButton("OK", null)
                    .show();
        }
    }

    private void installApk(File apkFile) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && !activity.getPackageManager().canRequestPackageInstalls()) {
            pendingInstallFile = apkFile;
            new AlertDialog.Builder(activity)
                    .setTitle("Permisiune necesară")
                    .setMessage("Permite instalarea aplicațiilor din această sursă în Setări, apoi reveni aici.")
                    .setNegativeButton("Anulează", (dialog, which) -> pendingInstallFile = null)
                    .setPositiveButton("Deschide setările", (dialog, which) -> {
                        Intent intent = new Intent(
                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + activity.getPackageName()));
                        activity.startActivity(intent);
                    })
                    .show();
            return;
        }
        launchInstaller(apkFile);
    }

    public void onResume() {
        if (pendingInstallFile == null) {
            return;
        }

        File apkFile = pendingInstallFile;
        pendingInstallFile = null;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O
                || activity.getPackageManager().canRequestPackageInstalls()) {
            launchInstaller(apkFile);
        } else {
            Toast.makeText(activity, "Instalarea nu a fost permisă.", Toast.LENGTH_LONG).show();
        }
    }

    private void launchInstaller(File apkFile) {
        try {
            Uri apkUri = FileProvider.getUriForFile(
                    activity,
                    activity.getPackageName() + ".provider",
                    apkFile);
            activity.getSharedPreferences(UPDATE_PREFERENCES, Context.MODE_PRIVATE)
                    .edit()
                    .putString(VERSION_BEFORE_INSTALL, BuildConfig.VERSION_NAME)
                    .apply();
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(apkUri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(intent);
        } catch (android.content.ActivityNotFoundException | IllegalArgumentException | SecurityException e) {
            Log.e(TAG, "Could not open the Android package installer", e);
            showDownloadError("Nu s-a putut deschide instalatorul Android.");
        }
    }

    public void onDestroy() {
        if (updateCheckCall != null) {
            updateCheckCall.cancel();
        }
        if (activeCall != null) {
            activeCall.cancel();
        }
        dismissProgress();
    }

    private void dismissProgress() {
        if (progressDialog != null && progressDialog.isShowing()) {
            progressDialog.dismiss();
        }
        progressDialog = null;
    }
}
