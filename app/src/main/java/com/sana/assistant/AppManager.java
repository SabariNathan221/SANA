
package com.sana.assistant;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public class AppManager {

    private static final String TAG = "SANA_APPS";

    private final Context context;

    private final PackageManager packageManager;


    // ==========================================
    // CONSTRUCTOR
    // ==========================================

    public AppManager(Context context) {

        this.context = context.getApplicationContext();

        this.packageManager =
                context.getPackageManager();
    }


    // ==========================================
    // GET INSTALLED APPLICATIONS
    // ==========================================

    public JSONArray getInstalledApps() {

        JSONArray apps = new JSONArray();

        Set<String> seenPackages = new HashSet<>();

        Intent intent = new Intent(Intent.ACTION_MAIN);

        intent.addCategory(Intent.CATEGORY_LAUNCHER);

        List<ResolveInfo> installedApps =
                packageManager.queryIntentActivities(
                        intent, 0
                );

        for (ResolveInfo info : installedApps) {

            try {

                String appName = info.loadLabel(
                        packageManager
                ).toString();

                String packageName =
                        info.activityInfo.packageName;

                if (!seenPackages.add(packageName)) {

                    continue;
                }

                JSONObject app = new JSONObject();

                app.put("app_name", appName);

                app.put("package_name", packageName);

                apps.put(app);

            } catch (Exception e) {

                Log.e(
                        TAG,
                        "App detection failed",
                        e
                );
            }
        }

        return apps;
    }


    // ==========================================
    // NORMALIZE APPLICATION NAME
    // ==========================================

    private String normalize(String name) {

        if (name == null) {

            return "";
        }

        return name
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]", "");
    }


    // ==========================================
    // FIND APPLICATION DYNAMICALLY
    // ==========================================

    public JSONObject findApplication(String appName) {

        try {

            String requestedName = normalize(appName);

            if (requestedName.isEmpty()) {

                return result(
                        false,
                        "Application name is required"
                );
            }

            JSONArray installedApps = getInstalledApps();

            List<JSONObject> exactMatches =
                    new ArrayList<>();

            List<JSONObject> partialMatches =
                    new ArrayList<>();

            for (int i = 0; i < installedApps.length(); i++) {

                JSONObject app =
                        installedApps.getJSONObject(i);

                String actualName =
                        app.getString("app_name");

                String normalizedName =
                        normalize(actualName);

                if (normalizedName.equals(requestedName)) {

                    exactMatches.add(app);

                } else if (
                        normalizedName.contains(requestedName)
                ) {

                    partialMatches.add(app);
                }
            }


            // Exact matches receive priority

            List<JSONObject> matches =
                    exactMatches.isEmpty()
                            ? partialMatches
                            : exactMatches;


            // No application found

            if (matches.isEmpty()) {

                return result(
                        false,
                        "Application not found: " + appName
                );
            }


            // Multiple applications found

            if (matches.size() > 1) {

                JSONObject response = result(
                        false,
                        "Multiple matching applications found"
                );

                JSONArray candidates = new JSONArray();

                for (JSONObject app : matches) {

                    candidates.put(app);
                }

                response.put("ambiguous", true);

                response.put("candidates", candidates);

                return response;
            }


            // Unique application found

            JSONObject selectedApp = matches.get(0);

            JSONObject response = result(
                    true,
                    "Application found"
            );

            response.put(
                    "app_name",
                    selectedApp.getString("app_name")
            );

            response.put(
                    "package_name",
                    selectedApp.getString("package_name")
            );

            return response;

        } catch (Exception e) {

            Log.e(TAG, "Application search failed", e);

            return result(
                    false,
                    "Application search failed"
            );
        }
    }


    // ==========================================
    // OPEN APPLICATION BY NAME
    // ==========================================


    public JSONObject playMedia(
            String appName,
            String query
    ) {
        return playMedia(appName, query, true);
    }

    public JSONObject playMedia(
            String appName,
            String query,
            boolean backgroundOnly
    ) {

        try {

            if (appName == null
                    || appName.trim().isEmpty()
                    || appName.length() > 100
                    || query == null
                    || query.trim().isEmpty()
                    || query.length() > 500) {

                return result(false, "Invalid media request");
            }

            JSONObject application =
                    findApplication(appName);

            if (!application.optBoolean("success")) {
                return result(false,
                        application.optString(
                                "message",
                                "Application unavailable"
                        ));
            }

            String packageName =
                    application.getString("package_name");


            String nativeStatus = SanaMediaAccess.requestSearch(
                    context, packageName, query);

            if ("dispatched".equals(nativeStatus)) {

                Log.i(TAG, "MediaSession request dispatched");

                JSONObject response = result(
                        true,
                        "MediaSession playback requested; playback not verified"
                );

                response.put("app_name",
                        application.getString("app_name"));

                response.put("package_name", packageName);
                response.put("dispatch_accepted", true);
                response.put("outcome_verified", false);

                return response;
            }

            if ("unknown".equals(nativeStatus)) {
                return result(false,
                        "Native playback outcome unknown; do not retry");
            }

            if (backgroundOnly) {
                return result(false,
                        "Native media search unavailable before dispatch");
            }

            Intent intent = new Intent(
                    android.provider.MediaStore
                            .INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH
            );

            intent.setPackage(packageName);

            intent.putExtra(
                    android.app.SearchManager.QUERY,
                    query
            );

            intent.putExtra(
                    android.provider.MediaStore.EXTRA_MEDIA_FOCUS,
                    "vnd.android.cursor.item/*"
            );

            intent.addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK
            );

            ResolveInfo handler =
                    packageManager.resolveActivity(intent, 0);

            if (handler == null
                    || handler.activityInfo == null
                    || !handler.activityInfo.exported
                    || !packageName.equals(
                            handler.activityInfo.packageName)) {

                return result(false,
                        "Application does not expose a supported direct playback action");
            }

            SanaAccessibilityService service =
                    SanaAccessibilityService.getInstance();

            if (MainActivity.isActivityAvailable()) {

                context.startActivity(intent);

            } else if (service != null) {

                service.startActivity(intent);

            } else {

                return result(false,
                        "Android background launch is unavailable");
            }

            Log.i(TAG, "Direct media request dispatched");

            JSONObject response = result(
                    true,
                    "Playback request dispatched; playback not verified"
            );

            response.put("app_name",
                    application.getString("app_name"));

            response.put("package_name", packageName);

            response.put("dispatch_accepted", true);
            response.put("outcome_verified", false);

            return response;

        } catch (SecurityException e) {

            return result(false,
                    "Android denied the playback request");

        } catch (Exception e) {

            return result(false,
                    "Direct playback request failed");
        }
    }

    public JSONObject openApplication(String appName) {


        try {

            JSONObject application =
                    findApplication(appName);

            if (!application.optBoolean("success")) {

                return application;
            }

            String packageName =
                    application.getString("package_name");

            String actualName =
                    application.getString("app_name");

            Intent launchIntent =
                    packageManager.getLaunchIntentForPackage(
                            packageName
                    );

            if (launchIntent == null) {

                return result(
                        false,
                        "Application cannot be launched: "
                                + actualName
                );
            }

            launchIntent.addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK
            );


            // ==================================
            // ACCESSIBILITY SERVICE LAUNCH
            // ==================================

            SanaAccessibilityService accessibilityService =
                    SanaAccessibilityService.getInstance();

            String launchMethod;

            if (accessibilityService != null) {

                accessibilityService.startActivity(
                        launchIntent
                );

                launchMethod = "accessibility_service";

                Log.d(
                        TAG,
                        "Application launch requested through "
                                + "Accessibility Service: "
                                + actualName
                );

            } else if (MainActivity.isActivityAvailable()) {

                // Fallback when SANA is visible

                context.startActivity(launchIntent);

                launchMethod = "application_context";

                Log.d(
                        TAG,
                        "Application launch requested through "
                                + "normal context: "
                                + actualName
                );

            } else {

                return result(
                        false,
                        "SANA Accessibility Service is not connected. "
                                + "Enable it in Android Settings."
                );
            }


            // ==================================
            // APPLICATION LAUNCH RESPONSE
            // ==================================

            JSONObject response = result(
                    true,
                    "Launch requested for " + actualName
            );

            response.put("app_name", actualName);

            response.put("package_name", packageName);

            response.put("launch_method", launchMethod);

            response.put("launch_requested", true);

            response.put("launch_verified", false);

            return response;

        } catch (SecurityException e) {

            Log.e(TAG, "Android blocked application launch", e);

            return result(
                    false,
                    "Android blocked application launch"
            );

        } catch (Exception e) {

            Log.e(TAG, "Application launch failed", e);

            return result(
                    false,
                    "Unable to launch application"
            );
        }
    }


    // ==========================================
    // STANDARD JSON RESPONSE
    // ==========================================

    public boolean isApplicationForeground(
            String expectedPackage
    ) {

        if (expectedPackage == null
                || expectedPackage.trim().isEmpty()) {

            return false;
        }

        android.view.accessibility.AccessibilityNodeInfo root =
                null;

        try {

            android.app.KeyguardManager keyguard =
                    (android.app.KeyguardManager)
                            context.getSystemService(
                                    Context.KEYGUARD_SERVICE
                            );

            android.os.PowerManager power =
                    (android.os.PowerManager)
                            context.getSystemService(
                                    Context.POWER_SERVICE
                            );

            if (keyguard == null
                    || power == null
                    || keyguard.isKeyguardLocked()
                    || !power.isInteractive()) {

                return false;
            }

            SanaAccessibilityService service =
                    SanaAccessibilityService.getInstance();

            if (service == null) {

                return false;
            }

            root = service.getRootInActiveWindow();

            if (root == null) {

                return false;
            }

            CharSequence currentPackage =
                    root.getPackageName();

            return currentPackage != null
                    && expectedPackage.contentEquals(
                            currentPackage
                    )
                    && !keyguard.isKeyguardLocked()
                    && power.isInteractive();

        } catch (Exception e) {

            return false;

        } finally {

            if (root != null) {

                root.recycle();
            }
        }
    }

    public JSONObject requestApplicationClose(
            String appName,
            ActionExecutor executor
    ) {
        try {
            JSONObject app = findApplication(appName);

            if (!app.optBoolean("success", false)) {
                return result(false, app.optString(
                        "message", "Application not found"));
            }

            String target = app.getString("package_name");

            if (target.equals(context.getPackageName())) {
                return result(false,
                        "Use a standby command to stop SANA");
            }

            Intent homeIntent = new Intent(Intent.ACTION_MAIN);
            homeIntent.addCategory(Intent.CATEGORY_HOME);

            ResolveInfo home = packageManager.resolveActivity(
                    homeIntent, PackageManager.MATCH_DEFAULT_ONLY);

            if (home == null || home.activityInfo == null) {
                return result(false, "Home application unavailable");
            }

            String homePackage = home.activityInfo.packageName;

            if (target.equals(homePackage)) {
                return result(false, "Cannot close the Home application");
            }

            if (!isApplicationForeground(target)) {
                return result(false,
                        "Requested application is not the active foreground app");
            }

            JSONObject dispatched = executor.pressHome();

            if (!dispatched.optBoolean("success", false)) {
                return result(false, dispatched.optString(
                        "message", "Home action rejected"));
            }

            JSONObject pending = result(true, "Home action requested");
            pending.put("home_package", homePackage);

            return pending;

        } catch (Exception e) {
            Log.e(TAG, "Application close request failed", e);
            return result(false, "Application close request failed");
        }
    }

    public JSONObject verifyApplicationClose(JSONObject pending) {

        JSONObject response = result(
                false, "Application exit could not be verified");

        try {
            response.put("outcome_verified", false);

            String homePackage = pending.optString(
                    "home_package", "");

            if (homePackage.isEmpty()) {
                return response;
            }

            long deadline =
                    android.os.SystemClock.elapsedRealtime() + 2500L;

            while (android.os.SystemClock.elapsedRealtime()
                    < deadline) {

                if (isApplicationForeground(homePackage)) {

                    response.put("success", true);
                    response.put("message",
                            "Application exited to Home");
                    response.put("outcome_verified", true);

                    Log.i(TAG, "APP CLOSE: VERIFIED");

                    return response;
                }

                Thread.sleep(150L);
            }

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();

        } catch (Exception e) {
            Log.e(TAG, "Application close verification failed", e);
        }

        return response;
    }

    public JSONObject verifyApplicationLaunch(
            JSONObject launchResult
    ) {

        if (launchResult == null) {

            return result(
                    false,
                    "Application launch result unavailable"
            );
        }

        if (!launchResult.optBoolean("success", false)
                || !launchResult.optBoolean(
                        "launch_requested", false
                )) {

            return launchResult;
        }

        // Never wait on the Android main thread.

        if (android.os.Looper.myLooper()
                == android.os.Looper.getMainLooper()) {

            return launchResult;
        }

        String packageName =
                launchResult.optString("package_name", "");

        String appName =
                launchResult.optString("app_name", "");

        if (packageName.isEmpty()) {

            return launchResult;
        }

        long deadline =
                android.os.SystemClock.elapsedRealtime()
                        + 2500L;

        try {

            while (android.os.SystemClock.elapsedRealtime()
                    < deadline) {

                if (Thread.currentThread().isInterrupted()) {

                    return launchResult;
                }

                if (isApplicationForeground(packageName)) {

                    launchResult.put(
                            "launch_verified", true
                    );

                    launchResult.put(
                            "message",
                            appName + " is open"
                    );

                    Log.d(
                            TAG,
                            "Application foreground verified"
                    );

                    return launchResult;
                }

                Thread.sleep(150L);
            }

            launchResult.put(
                    "launch_verified", false
            );

            launchResult.put(
                    "message",
                    "Launch requested for " + appName
                            + ", but foreground could not be verified"
            );

        } catch (InterruptedException e) {

            Thread.currentThread().interrupt();

        } catch (Exception e) {

            Log.w(TAG, "Application verification unavailable");
        }

        return launchResult;
    }

    private JSONObject result(
            boolean success,
            String message
    ) {

        JSONObject response = new JSONObject();

        try {

            response.put("success", success);

            response.put("message", message);

        } catch (Exception e) {

            Log.e(TAG, "JSON response failed", e);
        }

        return response;
    }
}
