package com.sana.assistant;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;
import java.util.UUID;
import android.os.SystemClock;

public final class SanaAgent {

    private final DeviceController deviceController;

    private String activeTaskId;

    private String activeGoal;

    // SANA_TASK_SHARING_V1
    private String sharingTaskId;
    private String sharingPackage;

    // SANA_TASK_SEQUENCE_V1
    private String sequenceTaskId;
    private String sequencePackage;
    private JSONArray approvedSequence;
    private int sequencePosition = 0;

    private synchronized void clearApprovedSequence() {
        sequenceTaskId = null;
        sequencePackage = null;
        approvedSequence = null;
        sequencePosition = 0;
    }

    private synchronized boolean storeApprovedSequence(
            String taskId,
            String packageName,
            JSONArray actions
    ) {
        if (!isActiveTask(taskId)
                || !canShare(taskId, packageName)
                || actions == null
                || actions.length() == 0
                || actions.length() > MAX_STEPS - completedSteps) {
            return false;
        }

        try {
            for (int i = 0; i < actions.length(); i++) {
                JSONObject step = actions.getJSONObject(i);

                String operation = step.optString("operation");
                String target = step.optString("target");

                boolean typing = "type_text".equals(operation);

                if ((!typing && !"click_element".equals(operation))
                        || step.length() != (typing ? 3 : 2)
                        || !(step.opt("target") instanceof String)
                        || target.trim().isEmpty()
                        || target.length() > 200) {
                    return false;
                }

                if (typing &&
                        (!(step.opt("text") instanceof String)
                        || step.optString("text").length() > 500)) {
                    return false;
                }
            }

            approvedSequence = new JSONArray(actions.toString());
            sequenceTaskId = taskId;
            sequencePackage = packageName;
            sequencePosition = 0;

            return true;

        } catch (Exception e) {
            return false;
        }
    }

    private synchronized boolean matchesApprovedSequence(
            String taskId,
            String packageName,
            String action,
            String target,
            String text
    ) {
        if (!isActiveTask(taskId)
                || !canShare(taskId, packageName)
                || !taskId.equals(sequenceTaskId)
                || !packageName.equals(sequencePackage)
                || approvedSequence == null
                || sequencePosition >= approvedSequence.length()) {
            return false;
        }

        JSONObject step =
                approvedSequence.optJSONObject(sequencePosition);

        if (step == null
                || !action.equals(step.optString("operation"))
                || !target.equals(step.optString("target"))) {
            return false;
        }

        if ("type_text".equals(action)) {
            return text != null
                    && text.equals(step.optString("text"));
        }

        return text == null;
    }

    private synchronized boolean consumeApprovedSequenceStep(
            String taskId,
            String packageName,
            String action,
            String target,
            String text
    ) {
        if (!matchesApprovedSequence(
                taskId, packageName, action, target, text)) {
            return false;
        }

        sequencePosition++;

        if (sequencePosition >= approvedSequence.length()) {
            clearApprovedSequence();
        }

        return true;
    }


    private synchronized boolean canShare(
            String taskId, String packageName) {
        return isActiveTask(taskId)
                && taskId.equals(sharingTaskId)
                && packageName.equals(sharingPackage);
    }

    private synchronized boolean grantSharing(
            String taskId, String packageName) {
        if (!isActiveTask(taskId)) {
            return false;
        }
        sharingTaskId = taskId;
        sharingPackage = packageName;
        return true;
    }


    private static final int MAX_STEPS = 15;

    private int completedSteps = 0;

    private static final long TASK_TIMEOUT_MS = 120000L;

    private long taskExpiresAt = 0L;

    public SanaAgent(DeviceController deviceController) {

        this.deviceController = deviceController;
    }

    // ==========================================
    // START TASK
    // ==========================================

    public synchronized JSONObject startTask(String goal) {

        if (goal == null
                || goal.trim().isEmpty()
                || goal.length() > 1000) {

            return result(false, "Invalid task");
        }

        if (activeTaskId != null) {

            if (SystemClock.elapsedRealtime() < taskExpiresAt) {
                return result(false, "Another task is active");
            }

            cancelTask();
        }

        activeTaskId = UUID.randomUUID().toString();

        taskExpiresAt =
                SystemClock.elapsedRealtime() + TASK_TIMEOUT_MS;

        activeGoal = goal.trim();

        completedSteps = 0;

        JSONObject response = result(
                true,
                "Task initialized"
        );

        try {

            response.put("task_id", activeTaskId);

            response.put("max_steps", MAX_STEPS);

        } catch (Exception ignored) {
        }

        return response;
    }

    // ==========================================
    // VALIDATE ACTIVE TASK
    // ==========================================

    private synchronized boolean isActiveTask(String taskId) {

        if (activeTaskId != null
                && SystemClock.elapsedRealtime() >= taskExpiresAt) {

            cancelTask();
            return false;
        }

        return activeTaskId != null
                && activeTaskId.equals(taskId)
                && completedSteps < MAX_STEPS;
    }

    // ==========================================
    // NORMALIZE ELEMENT LABEL
    // ==========================================

    private String normalize(String value) {

        if (value == null) {
            return "";
        }

        return value.trim()
                .toLowerCase(Locale.ROOT)
                .replaceAll("\\s+", " ");
    }

    // ==========================================
    // DYNAMIC ELEMENT IDENTIFICATION
    // ==========================================


    private boolean matchesScreenLabel(
            String target,
            String label
    ) {
        String wanted = normalize(target);
        String actual = normalize(label);

        if (wanted.isEmpty() || actual.isEmpty()) {
            return false;
        }

        if (wanted.equals(actual)) {
            return true;
        }

        String cleaned = actual.replaceFirst(
                ",\\s*tab\\s+\\d+\\s+of\\s+\\d+$",
                ""
        ).trim();

        return wanted.equals(cleaned);
    }

    private boolean isPathPrefix(
            JSONArray parent,
            JSONArray child
    ) {
        if (parent == null || child == null
                || parent.length() > child.length()) {
            return false;
        }

        for (int i = 0; i < parent.length(); i++) {
            if (parent.optInt(i, -1)
                    != child.optInt(i, -2)) {
                return false;
            }
        }

        return true;
    }

    private int resolveScreenTarget(
            JSONObject filtered,
            String target,
            String capability
    ) throws Exception {

        if (filtered.optBoolean("possibly_truncated", true)) {
            return -1;
        }

        JSONObject raw = ScreenReader.getSnapshot(
                filtered.getString("snapshot_id")
        );

        if (raw == null) {
            return -1;
        }

        JSONArray elements = filtered.getJSONArray("elements");
        JSONArray originals = raw.getJSONArray("elements");

        if (elements.length() != originals.length()) {
            return -1;
        }

        java.util.Set<Integer> matches =
                new java.util.HashSet<>();

        for (int i = 0; i < elements.length(); i++) {

            JSONObject label = elements.getJSONObject(i);

            if (!label.optBoolean("enabled", false)
                    || label.optBoolean("redacted", true)
                    || label.optBoolean("editable", false)) {
                continue;
            }

            if (!matchesScreenLabel(
                        target, label.optString("text"))
                    && !matchesScreenLabel(
                        target, label.optString("description"))) {
                continue;
            }

            JSONArray childPath = originals
                    .getJSONObject(i)
                    .optJSONArray("node_path");

            int bestId = -1;
            int bestDepth = -1;

            for (int j = 0; j < elements.length(); j++) {

                JSONObject candidate =
                        elements.getJSONObject(j);

                if (!candidate.optBoolean("enabled", false)
                        || candidate.optBoolean("redacted", true)
                        || !candidate.optBoolean(capability, false)) {
                    continue;
                }

                JSONArray parentPath = originals
                        .getJSONObject(j)
                        .optJSONArray("node_path");

                if (!isPathPrefix(parentPath, childPath)) {
                    continue;
                }

                if (!"clickable".equals(capability) && i != j) {
                    continue;
                }

                if (childPath.length() - parentPath.length() > 8) {
                    continue;
                }

                if (parentPath.length() > bestDepth) {
                    bestDepth = parentPath.length();
                    bestId = candidate.optInt("element_id", -1);
                }
            }

            if (bestId >= 0) {
                matches.add(bestId);
            }
        }

        if (matches.size() != 1) {
            return -1;
        }

        return matches.iterator().next();
    }

    public synchronized JSONObject findTarget(
            String taskId,
            String target,
            String capability
    ) {

        if (!isActiveTask(taskId)) {

            return result(false, "No valid active task");
        }

        if (target == null
                || target.trim().isEmpty()
                || target.length() > 200) {

            return result(false, "Invalid target");
        }

        if (!"clickable".equals(capability)
                && !"editable".equals(capability)
                && !"scrollable".equals(capability)) {

            return result(false, "Unsupported capability");
        }

        try {

            JSONObject privacy =
                    ScreenReader.validateCurrentScreenPrivacy();

            if (!privacy.optBoolean("success", false)) {

                return result(false, "Screen access blocked");
            }

            JSONObject screen =
                    deviceController.execute(
                            "get_current_screen",
                            new JSONObject()
                    );

            if (!screen.optBoolean("success", false)) {

                return result(false, "Screen unavailable");
            }

            String snapshotId =
                    screen.optString("snapshot_id", "");

            String packageName =
                    screen.optString("package_name", "");

            if (snapshotId.isEmpty()
                    || packageName.isEmpty()) {

                return result(false, "Invalid screen snapshot");
            }

            ScreenReader reader = new ScreenReader();

            JSONObject filtered =
                    reader.createPrivacyFilteredSnapshot(
                            snapshotId
                    );

            if (!filtered.optBoolean("success", false)
                    || !packageName.equals(
                    filtered.optString("package_name")
            )
                    || !snapshotId.equals(
                    filtered.optString("snapshot_id")
            )) {

                return result(false, "Screen validation failed");
            }

            JSONArray elements =
                    filtered.optJSONArray("elements");

            if (elements == null) {

                return result(false, "No screen elements");
            }


            int matchedId = resolveScreenTarget(
                    filtered, target, capability
            );

            int matchCount = matchedId >= 0 ? 1 : 0;

            if (matchCount == 0) {

                return result(
                        false,
                        "Requested element not found"
                );
            }

            if (matchCount > 1) {

                JSONObject response = result(
                        false,
                        "Multiple matching elements"
                );

                response.put("ambiguous", true);

                response.put("match_count", matchCount);

                return response;
            }

            if (filtered.optBoolean(
                    "possibly_truncated", true
            )) {

                return result(
                        false,
                        "Screen incomplete; unique target cannot be confirmed"
                );
            }

            JSONObject finalValidation =
                    ScreenReader.validateSnapshot(snapshotId);

            if (!finalValidation.optBoolean("success", false)) {

                return result(false, "Screen changed");
            }

            JSONObject response = result(
                    true,
                    "Target identified"
            );

            response.put("snapshot_id", snapshotId);

            response.put("element_id", matchedId);

            response.put("package_name", packageName);

            response.put("capability", capability);

            response.put("external_sharing_allowed", false);

            return response;

        } catch (Exception e) {

            return result(false, "Target identification failed");
        }
    }

    // ==========================================
    // TASK PROGRESS
    // ==========================================


    public synchronized JSONObject executeStep(
            String taskId,
            String direction
    ) {

        if (!isActiveTask(taskId)) {
            return result(false, "No valid active task");
        }

        if (!"up".equals(direction)
                && !"down".equals(direction)) {
            return result(false, "Invalid scroll direction");
        }

        try {

            JSONObject privacy =
                    ScreenReader.validateCurrentScreenPrivacy();

            if (!privacy.optBoolean("success", false)) {
                return result(false, "Screen access blocked");
            }

            JSONObject arguments = new JSONObject();

            arguments.put(
                    "direction",
                    "down".equals(direction) ? "up" : "down"
            );

            // Count attempts to enforce the task limit.
            completedSteps++;

            JSONObject actionResult =
                    deviceController.execute(
                            "swipe_screen",
                            arguments
                    );

            boolean accepted =
                    actionResult.optBoolean("success", false);

            JSONObject response = result(
                    accepted,
                    accepted
                        ? "Scroll gesture accepted"
                        : "Scroll gesture rejected"
            );

            response.put("outcome_verified", false);

            response.put(
                    "remaining_steps",
                    Math.max(0, MAX_STEPS - completedSteps)
            );

            return response;

        } catch (Exception e) {

            return result(false, "Scroll execution failed");
        }
    }


    // GENERIC LOCAL SCREEN ACTION EXECUTION

    synchronized JSONObject executeLocalAction(
            String taskId,
            String action,
            String target,
            String text,
            String expectedPackage,
            TaskAuthorization authorization,
            String authorizationId,
            String approvedSnapshot,
            int approvedElementId
    ) {

        if (!isActiveTask(taskId)) {
            return result(false, "No valid active task");
        }

        if (authorization == null
                || authorizationId == null
                || expectedPackage == null
                || approvedSnapshot == null
                || approvedElementId < 0) {

            return result(false, "Local authorization required");
        }

        if (!"click_element".equals(action)
                && !"type_text".equals(action)) {

            return result(false, "Unsupported local action");
        }

        if (target == null
                || target.trim().isEmpty()
                || target.length() > 200) {

            return result(false, "Invalid target");
        }

        if ("type_text".equals(action)
                && (text == null || text.length() > 500)) {

            return result(false, "Invalid input text");
        }

        try {

            JSONObject privacy =
                    ScreenReader.validateCurrentScreenPrivacy();

            if (!privacy.optBoolean("success", false)) {
                return result(false, "Screen access blocked");
            }

            JSONObject validation =
                    ScreenReader.validateSnapshot(approvedSnapshot);

            if (!validation.optBoolean("success", false)) {
                return result(false, "Approved screen changed");
            }

            ScreenReader reader = new ScreenReader();

            JSONObject screen =
                    reader.createPrivacyFilteredSnapshot(
                            approvedSnapshot
                    );

            if (!screen.optBoolean("success", false)
                    || !expectedPackage.equals(
                            screen.optString("package_name")
                    )
                    || screen.optBoolean(
                            "possibly_truncated", true
                    )) {

                return result(false, "Screen validation failed");
            }

            JSONArray elements =
                    screen.optJSONArray("elements");

            if (elements == null) {
                return result(false, "Screen unavailable");
            }

            String capability =
                    "click_element".equals(action)
                            ? "clickable" : "editable";


            int matches = 0;
            int matchedId = -1;

            if ("click_element".equals(action)) {

                matchedId = resolveScreenTarget(
                        screen, target, "clickable"
                );

                matches = matchedId >= 0 ? 1 : 0;

            } else {

                for (int i = 0; i < elements.length(); i++) {

                    JSONObject element =
                            elements.optJSONObject(i);

                    if (element == null
                            || element.optBoolean("redacted", true)
                            || !element.optBoolean("enabled", false)
                            || !element.optBoolean("editable", false)) {
                        continue;
                    }

                    matchedId = element.optInt("element_id", -1);
                    matches++;
                }
            }

            if (matches != 1
                    || matchedId != approvedElementId) {

                return result(false, "Target missing or ambiguous");
            }

            if (!authorization.consumeExactAction(
                    authorizationId,
                    taskId,
                    expectedPackage,
                    approvedSnapshot,
                    matchedId,
                    action,
                    target,
                    text
            )) {

                return result(false, "Action not authorized");
            }

            if (!isActiveTask(taskId)) {
                return result(false, "Task expired");
            }

            JSONObject args = new JSONObject();

            args.put("snapshot_id", approvedSnapshot);
            args.put("element_id", matchedId);

            if ("type_text".equals(action)) {
                args.put("text", text);
            }

            completedSteps++;

            JSONObject execution =
                    deviceController.execute(action, args);

            boolean accepted =
                    execution.optBoolean("success", false);

            JSONObject response = result(
                    accepted,
                    accepted
                            ? "Local action accepted"
                            : "Local action rejected"
            );

            response.put(
                    "outcome_verified",
                    accepted
                    && execution.optBoolean(
                            "outcome_verified", false
                    )
            );

            response.put(
                    "remaining_steps",
                    Math.max(0, MAX_STEPS - completedSteps)
            );

            return response;

        } catch (Exception e) {

            return result(false, "Local execution failed");

        } finally {

            authorization.revoke();
        }
    }


    private final java.util.concurrent.atomic.AtomicBoolean
            approvalPending =
            new java.util.concurrent.atomic.AtomicBoolean(false);


    private JSONObject getApprovedElement(
            JSONObject snapshot,
            int elementId
    ) {
        if (snapshot == null) {
            return null;
        }

        JSONArray elements = snapshot.optJSONArray("elements");

        if (elements == null) {
            return null;
        }

        for (int i = 0; i < elements.length(); i++) {
            JSONObject element = elements.optJSONObject(i);

            if (element != null
                    && element.optInt("element_id", -1)
                    == elementId) {
                return element;
            }
        }

        return null;
    }

    private boolean sameApprovedElement(
            JSONObject original,
            JSONObject current
    ) {
        if (original == null || current == null) {
            return false;
        }

        String[] identityFields = {
                "class_name",
                "view_id",
                "text",
                "description",
                "node_path",
                "clickable",
                "editable",
                "enabled",
                "selected",
                "checked"
        };

        for (String field : identityFields) {
            if (!original.has(field)
                    || !current.has(field)
                    || !original.optString(field).equals(
                            current.optString(field))) {
                return false;
            }
        }

        return current.optBoolean("enabled", false);
    }


    // SANA_ACTION_AUTHORIZATION_V2
    private void executeAuthorizedAction(
            android.os.Handler main,
            String taskId,
            String packageName,
            String action,
            String target,
            String text,
            JSONObject originalSnapshot,
            JSONObject originalElement,
            java.util.function.Consumer<JSONObject> callback
    ) {
                main.postDelayed(() -> {

                    try {

                        if (!isActiveTask(taskId)) {

                            callback.accept(
                                    result(false, "Task expired")
                            );

                            return;
                        }

                        
                        JSONObject fresh;

                        if ("click_element".equals(action)) {
                            fresh = findTarget(
                                    taskId, target, "clickable"
                            );
                        } else {
                            fresh = findUniqueEditableTarget(
                                    taskId, packageName
                            );
                        }

                        if (!fresh.optBoolean("success", false)
                                || !packageName.equals(
                                        fresh.optString("package_name"))) {

                            callback.accept(
                                    result(false,
                                            "Target changed after approval")
                            );
                            return;
                        }

                        String freshSnapshotId =
                                fresh.getString("snapshot_id");

                        int freshElementId =
                                fresh.getInt("element_id");

                        JSONObject freshSnapshot =
                                ScreenReader.getSnapshot(
                                        freshSnapshotId
                                );

                        JSONObject freshElement =
                                getApprovedElement(
                                        freshSnapshot,
                                        freshElementId
                                );

                        if (freshSnapshot == null
                                || originalSnapshot.optInt("window_id", -1)
                                != freshSnapshot.optInt("window_id", -2)
                                || !sameApprovedElement(
                                        originalElement,
                                        freshElement)) {

                            android.util.Log.w(
                                    "SANA_AGENT",
                                    "Approved target identity changed"
                            );

                            callback.accept(
                                    result(false,
                                            "Target identity changed")
                            );
                            return;
                        }

                        android.util.Log.i(
                                "SANA_AGENT",
                                "FRESH TARGET VERIFIED"
                        );

                        TaskAuthorization authorization =
                                new TaskAuthorization();

                        String grant =
                                authorization.authorizeExactAction(
                                        taskId,
                                        packageName,
                                        freshSnapshotId,
                                        freshElementId,
                                        action,
                                        target,
                                        text
                                );

                        if (grant == null) {

                            callback.accept(
                                    result(false, "Authorization failed")
                            );

                            return;
                        }

                        JSONObject response = executeLocalAction(
                                taskId,
                                action,
                                target,
                                text,
                                packageName,
                                authorization,
                                grant,
                                freshSnapshotId,
                                freshElementId
                        );

                        android.util.Log.i(
                                "SANA_AGENT",
                                "Execution success: "
                                        + response.optBoolean("success")
                                        + " | "
                                        + response.optString("message")
                        );

                        callback.accept(response);

                    } catch (Exception e) {

                        callback.accept(
                                result(false, "Local execution failed")
                        );

                    } finally {

                        approvalPending.set(false);
                    }

                }, 800);
    }


    // SANA_SEQUENCE_APPROVAL_V1
    void requestSequenceApproval(
            String taskId,
            String packageName,
            JSONArray actions,
            java.util.function.Consumer<JSONObject> callback
    ) {
        if (!isActiveTask(taskId)
                || !canShare(taskId, packageName)
                || actions == null
                || actions.length() == 0
                || actions.length() > MAX_STEPS - completedSteps) {
            callback.accept(result(false, "Invalid task sequence"));
            return;
        }

        final JSONArray proposed;
        final StringBuilder preview = new StringBuilder();

        try {
            proposed = new JSONArray(actions.toString());

            for (int i = 0; i < proposed.length(); i++) {
                JSONObject step = proposed.getJSONObject(i);

                String operation = step.optString("operation");
                String target = step.optString("target");

                boolean typing = "type_text".equals(operation);

                if ((!typing && !"click_element".equals(operation))
                        || step.length() != (typing ? 3 : 2)
                        || !(step.opt("target") instanceof String)
                        || target.trim().isEmpty()
                        || target.length() > 200) {
                    callback.accept(result(false, "Invalid sequence action"));
                    return;
                }

                if (typing &&
                        (!(step.opt("text") instanceof String)
                        || step.optString("text").length() > 500)) {
                    callback.accept(result(false, "Invalid sequence input"));
                    return;
                }

                preview.append(i + 1)
                        .append(". ")
                        .append(typing ? "Type into: " : "Tap: ")
                        .append(target);

                if (typing) {
                    preview.append("\nInput: ")
                            .append(step.getString("text"));
                }

                preview.append("\n\n");
            }

        } catch (Exception e) {
            callback.accept(result(false, "Invalid sequence"));
            return;
        }

        if (!approvalPending.compareAndSet(false, true)) {
            callback.accept(result(false, "Approval already pending"));
            return;
        }

        android.os.Handler main = new android.os.Handler(
                android.os.Looper.getMainLooper());

        main.post(() -> {
            try {
                SanaAccessibilityService service =
                        SanaAccessibilityService.getInstance();

                if (service == null
                        || !isActiveTask(taskId)
                        || !canShare(taskId, packageName)
                        || !ScreenReader.validateCurrentScreenPrivacy()
                                .optBoolean("success", false)) {
                    approvalPending.set(false);
                    callback.accept(result(false, "Task unavailable"));
                    return;
                }

                JSONObject screen = deviceController.execute(
                        "get_current_screen", new JSONObject());

                if (!screen.optBoolean("success", false)
                        || !packageName.equals(
                                screen.optString("package_name"))) {
                    approvalPending.set(false);
                    callback.accept(result(false, "Application changed"));
                    return;
                }

                android.app.AlertDialog dialog =
                        new android.app.AlertDialog.Builder(service)
                        .setTitle("SANA - Approve task actions")
                        .setMessage(
                                "Task: " + activeGoal
                                + "\nApplication: " + packageName
                                + "\n\nApprove only the actions below:"
                                + "\n\n" + preview
                                + "Unexpected actions require new approval."
                                + "\nPermission expires with this task."
                        )
                        .setPositiveButton("Approve sequence", null)
                        .setNegativeButton("Reject", null)
                        .setCancelable(false)
                        .create();

                java.util.concurrent.atomic.AtomicBoolean finished =
                        new java.util.concurrent.atomic.AtomicBoolean(false);

                java.util.function.Consumer<Boolean> finish = approved -> {
                    if (!finished.compareAndSet(false, true)) {
                        return;
                    }

                    dialog.dismiss();

                    boolean granted = approved
                            && storeApprovedSequence(
                                    taskId, packageName, proposed);

                    if (!granted) {
                        clearApprovedSequence();
                    }

                    approvalPending.set(false);

                    callback.accept(result(
                            granted,
                            granted
                                ? "Action sequence approved"
                                : "Sequence rejected or expired"
                    ));
                };

                if (dialog.getWindow() == null) {
                    finish.accept(false);
                    return;
                }

                dialog.getWindow().setType(
                        android.view.WindowManager.LayoutParams
                                .TYPE_ACCESSIBILITY_OVERLAY);

                dialog.show();

                dialog.getButton(
                        android.app.AlertDialog.BUTTON_POSITIVE
                ).setOnClickListener(v -> finish.accept(true));

                dialog.getButton(
                        android.app.AlertDialog.BUTTON_NEGATIVE
                ).setOnClickListener(v -> finish.accept(false));

                main.postDelayed(
                        () -> finish.accept(false), 20000L);

            } catch (Exception e) {
                clearApprovedSequence();
                approvalPending.set(false);
                callback.accept(result(false, "Sequence approval failed"));
            }
        });
    }


    // SANA_SEQUENCE_SECURITY_V1
    private boolean requiresSeparateApproval(
            String action,
            String target,
            JSONObject element
    ) {

        if (element == null || target == null) {
            return true;
        }

        // Text entry requires separate approval until
        // input purpose can be reliably verified.
        if (!"click_element".equals(action)) {
            return true;
        }

        String context = (
                target + " "
                + element.optString("text", "") + " "
                + element.optString("description", "") + " "
                + element.optString("view_id", "")
        ).toLowerCase(java.util.Locale.ROOT);

        String[] sensitiveTerms = {
                "password", "passcode", "credential",
                "otp", "pin", "cvv", "security",
                "permission", "administrator",
                "payment", "purchase", "checkout",
                "transfer", "pay", "buy", "subscribe",
                "delete", "erase", "remove", "reset",
                "uninstall", "install", "send",
                "share", "publish", "submit",
                "confirm", "approve", "authorize",
                "allow", "accept", "agree",
                "call", "dial", "sign in", "login",
                "unlock", "proceed", "continue"
        };

        for (String term : sensitiveTerms) {
            if (context.contains(term)) {
                return true;
            }
        }

        if (element.optBoolean("editable", false)
                || !element.optBoolean("enabled", false)) {
            return true;
        }

        return false;
    }

    void requestLocalApproval(
            String taskId,
            String packageName,
            String action,
            String target,
            String text,
            String snapshotId,
            int elementId,
            java.util.function.Consumer<JSONObject> callback
    ) {

        if ("com.sana.assistant".equals(packageName)) {
            callback.accept(
                    result(false, "Assistant window protected")
            );
            return;
        }



        if (!isActiveTask(taskId)) {
            callback.accept(result(false, "Task unavailable"));
            return;
        }

        if (!"click_element".equals(action)
                && !"type_text".equals(action)) {

            callback.accept(result(false, "Unsupported action"));
            return;
        }

        if (packageName == null
                || packageName.isEmpty()
                || target == null
                || target.trim().isEmpty()
                || target.length() > 200
                || snapshotId == null
                || elementId < 0) {

            callback.accept(result(false, "Invalid action"));
            return;
        }

        if ("type_text".equals(action)
                && (text == null || text.length() > 500)) {

            callback.accept(result(false, "Invalid input"));
            return;
        }

        if (!approvalPending.compareAndSet(false, true)) {
            callback.accept(result(false, "Approval already pending"));
            return;
        }

        android.os.Handler main = new android.os.Handler(
                android.os.Looper.getMainLooper()
        );

        main.post(() -> {

            SanaAccessibilityService service =
                    SanaAccessibilityService.getInstance();

            if (service == null || !isActiveTask(taskId)) {

                approvalPending.set(false);

                callback.accept(
                        result(false, "Accessibility unavailable")
                );

                return;
            }

            JSONObject privacy =
                    ScreenReader.validateCurrentScreenPrivacy();

            if (!privacy.optBoolean("success", false)) {

                approvalPending.set(false);

                callback.accept(
                        result(false, "Protected screen")
                );

                return;
            }


            final JSONObject originalSnapshot =
                    ScreenReader.getSnapshot(snapshotId);

            final JSONObject originalElement =
                    getApprovedElement(
                            originalSnapshot, elementId
                    );

            if (originalElement == null) {
                approvalPending.set(false);
                callback.accept(
                        result(false, "Approved element unavailable")
                );
                return;
            }


            // SANA_SEQUENCE_EXECUTION_V1
            if (matchesApprovedSequence(
                    taskId,
                    packageName,
                    action,
                    target,
                    text)
                    && !requiresSeparateApproval(
                            action,
                            target,
                            originalElement)) {

                if (originalSnapshot == null
                        || !packageName.equals(
                                originalSnapshot.optString("package_name"))
                        || !ScreenReader.validateSnapshot(snapshotId)
                                .optBoolean("success", false)) {

                    clearApprovedSequence();
                    approvalPending.set(false);

                    callback.accept(
                            result(false, "Sequence screen changed")
                    );

                    return;
                }

                if (!consumeApprovedSequenceStep(
                        taskId,
                        packageName,
                        action,
                        target,
                        text)) {

                    clearApprovedSequence();
                    approvalPending.set(false);

                    callback.accept(
                            result(false, "Sequence authorization expired")
                    );

                    return;
                }

                android.util.Log.i(
                        "SANA_AGENT",
                        "APPROVED SEQUENCE STEP AUTHORIZED"
                );

                executeAuthorizedAction(
                        main,
                        taskId,
                        packageName,
                        action,
                        target,
                        text,
                        originalSnapshot,
                        originalElement,
                        response -> {
                            if (!response.optBoolean("success", false)) {
                                clearApprovedSequence();
                            }

                            callback.accept(response);
                        }
                );

                return;
            }

            // An unexpected action invalidates the remaining sequence.
            // Continue through the existing individual approval dialog.
            clearApprovedSequence();

            android.app.AlertDialog dialog =
                    new android.app.AlertDialog.Builder(service)
                            .setTitle("SANA - Approve action")
                            .setMessage(
                                    "Application: " + packageName
                                    + "\nAction: " + action
                                    + "\nTarget: " + target
                                    + (
                                        "type_text".equals(action)
                                        ? "\nInput: " + text
                                        : ""
                                    )
                            )
                            .setPositiveButton("Approve", null)
                            .setNegativeButton("Reject", null)
                            .setCancelable(false)
                            .create();

            java.util.concurrent.atomic.AtomicBoolean finished =
                    new java.util.concurrent.atomic.AtomicBoolean(false);

            java.util.function.Consumer<Boolean> finish =
                    approved -> {

                if (!finished.compareAndSet(false, true)) {
                    return;
                }

                dialog.dismiss();

                android.util.Log.i(
                        "SANA_AGENT",
                        approved
                                ? "LOCAL APPROVAL ACCEPTED"
                                : "LOCAL APPROVAL REJECTED OR EXPIRED"
                );

                if (!approved) {

                    approvalPending.set(false);

                    callback.accept(
                            result(false, "Action not approved")
                    );

                    return;
                }

                executeAuthorizedAction(
                        main,
                        taskId,
                        packageName,
                        action,
                        target,
                        text,
                        originalSnapshot,
                        originalElement,
                        callback
                );
            };

            try {

                if (dialog.getWindow() == null) {
                    throw new IllegalStateException("Window unavailable");
                }

                dialog.getWindow().setType(
                        android.view.WindowManager.LayoutParams
                                .TYPE_ACCESSIBILITY_OVERLAY
                );

                dialog.show();

                dialog.getButton(
                        android.app.AlertDialog.BUTTON_POSITIVE
                ).setOnClickListener(v -> finish.accept(true));

                dialog.getButton(
                        android.app.AlertDialog.BUTTON_NEGATIVE
                ).setOnClickListener(v -> finish.accept(false));

                main.postDelayed(
                        () -> finish.accept(false),
                        20000
                );

            } catch (Exception e) {

                finish.accept(false);
            }
        });
    }


    synchronized JSONObject findUniqueEditableTarget(
            String taskId,
            String expectedPackage
    ) {

        if (!isActiveTask(taskId)) {
            return result(false, "Task unavailable");
        }

        try {

            JSONObject privacy =
                    ScreenReader.validateCurrentScreenPrivacy();

            if (!privacy.optBoolean("success", false)) {
                return result(false, "Protected screen");
            }

            JSONObject screen = deviceController.execute(
                    "get_current_screen",
                    new JSONObject()
            );

            if (!screen.optBoolean("success", false)
                    || screen.optBoolean("possibly_truncated", true)
                    || expectedPackage == null
                    || !expectedPackage.equals(
                            screen.optString("package_name")
                    )) {

                return result(false, "Screen unavailable");
            }

            String snapshotId =
                    screen.getString("snapshot_id");

            JSONObject filtered =
                    new ScreenReader()
                            .createPrivacyFilteredSnapshot(snapshotId);

            if (!filtered.optBoolean("success", false)
                    || !expectedPackage.equals(
                            filtered.optString("package_name")
                    )) {

                return result(false, "Screen validation failed");
            }

            JSONArray elements =
                    filtered.getJSONArray("elements");

            int matchedId = -1;
            int matches = 0;

            for (int i = 0; i < elements.length(); i++) {

                JSONObject element =
                        elements.getJSONObject(i);

                if (element.optBoolean("redacted", true)
                        || !element.optBoolean("editable", false)
                        || !element.optBoolean("enabled", false)) {

                    continue;
                }

                int id = element.optInt("element_id", -1);

                if (id >= 0) {
                    matchedId = id;
                    matches++;
                }
            }

            if (matches != 1) {

                return result(
                        false,
                        matches == 0
                                ? "No editable field found"
                                : "Multiple editable fields found"
                );
            }

            JSONObject validation =
                    ScreenReader.validateSnapshot(snapshotId);

            if (!validation.optBoolean("success", false)) {
                return result(false, "Screen changed");
            }

            JSONObject response =
                    result(true, "Unique editable field identified");

            response.put("snapshot_id", snapshotId);
            response.put("element_id", matchedId);
            response.put("package_name", expectedPackage);
            response.put("capability", "editable");
            response.put("external_sharing_allowed", false);

            return response;

        } catch (Exception e) {

            return result(false, "Editable identification failed");
        }
    }



    void observeScreen(
            String taskId,
            java.util.function.Consumer<JSONObject> callback
    ) {
        if (!isActiveTask(taskId)) {
            callback.accept(result(false, "No active task"));
            return;
        }

        if (!approvalPending.compareAndSet(false, true)) {
            callback.accept(result(false, "Approval already pending"));
            return;
        }

        android.os.Handler handler =
                new android.os.Handler(
                        android.os.Looper.getMainLooper());

        handler.post(() -> {
            try {
                SanaAccessibilityService service =
                        SanaAccessibilityService.getInstance();

                if (service == null || !isActiveTask(taskId)) {
                    approvalPending.set(false);
                    callback.accept(result(false, "Screen unavailable"));
                    return;
                }

                JSONObject screen = deviceController.execute(
                        "get_current_screen", new JSONObject());

                if (!screen.optBoolean("success")
                        || screen.optBoolean("possibly_truncated")) {
                    approvalPending.set(false);
                    callback.accept(result(false, "Screen inspection unavailable"));
                    return;
                }

                String packageName =
                        screen.optString("package_name", "");

                if (packageName.isEmpty()
                        || packageName.equals("com.sana.assistant")) {
                    approvalPending.set(false);
                    callback.accept(result(false, "Screen not eligible"));
                    return;
                }

                JSONObject filtered =
                        new ScreenReader().createPrivacyFilteredSnapshot(
                                screen.getString("snapshot_id"));

                if (!filtered.optBoolean("success")
                        || filtered.optBoolean("possibly_truncated")
                        || !packageName.equals(
                                filtered.optString("package_name"))) {
                    approvalPending.set(false);
                    callback.accept(result(false, "Privacy check failed"));
                    return;
                }

                org.json.JSONArray elements =
                        filtered.optJSONArray("elements");

                org.json.JSONArray visible =
                        new org.json.JSONArray();

                if (elements != null) {
                    for (int i = 0;
                         i < elements.length() && visible.length() < 80;
                         i++) {

                        JSONObject item =
                                elements.optJSONObject(i);

                        if (item == null
                                || (item.optBoolean("redacted")
                                    && !item.optBoolean("editable"))
                                || !item.optBoolean("enabled")) {
                            continue;
                        }

                        JSONObject safe = new JSONObject();

                        boolean editable =
                                item.optBoolean("editable");

                        String text = editable ? "" :
                                item.optString("text", "");

                        String description = editable ? "" :
                                item.optString("description", "");

                        if (text.isEmpty()
                                && description.isEmpty()
                                && !editable) {
                            continue;
                        }

                        safe.put("text", text);
                        safe.put("description", description);
                        safe.put("clickable",
                                item.optBoolean("clickable"));
                        safe.put("editable", editable);
                        safe.put("selected",
                                item.optBoolean("selected"));

                        int id = item.optInt("element_id", -1);

                        if (id < 0) {
                            continue;
                        }

                        safe.put("element_id", id);

                        // Editable values are observation data,
                        // never clickable target labels.
                        if (editable) {
                            String value =
                                    new ScreenReader()
                                    .readTaskEditableValue(
                                        screen.getString("snapshot_id"),
                                        id
                                    );

                            safe.put("text", value);
                        }

                        String label = !text.isEmpty()
                                ? text : description;

                        int resolved =
                                (editable || label.isEmpty()) ? -1 :
                                resolveScreenTarget(
                                        filtered, label, "clickable"
                                );

                        safe.put("click_target_id", resolved);
                        safe.put("clickable", resolved >= 0);

                        visible.put(safe);
                    }
                }

                JSONObject payload = new JSONObject();
                payload.put("success", true);
                payload.put("message", "Approved screen observation");
                payload.put("package_name", packageName);
                payload.put("elements", visible);

                if (canShare(taskId, packageName)) {
                    approvalPending.set(false);
                    callback.accept(payload);
                    return;
                }

                final String preview = payload.toString(2);

                java.util.concurrent.atomic.AtomicBoolean finished =
                        new java.util.concurrent.atomic.AtomicBoolean(false);

                android.app.AlertDialog dialog =
                        new android.app.AlertDialog.Builder(service)
                        .setTitle("SANA - Authorize task screen sharing?")
                        .setMessage(
                                "Task: " + activeGoal
                                        + "\nApplication: " + packageName
                                        + "\nAllow filtered screen information, including eligible editable field values, to be sent to Gemini during this task and subsequent screens."
                                        + "\nPermission expires when the task ends or times out."
                                        + "\n\nCurrent information:\n\n"
                                        + preview)
                        .setCancelable(false)
                        .setPositiveButton("Allow task", (d, w) -> {
                            if (!finished.compareAndSet(false, true)) {
                                return;
                            }

                            approvalPending.set(false);

                            if (!isActiveTask(taskId)) {
                                callback.accept(result(false, "Task expired"));
                                return;
                            }

                            if (!grantSharing(taskId, packageName)) {
                                callback.accept(result(false, "Task expired"));
                                return;
                            }

                            callback.accept(payload);
                        })
                        .setNegativeButton("Deny", (d, w) -> {
                            if (finished.compareAndSet(false, true)) {
                                approvalPending.set(false);
                                callback.accept(result(false, "Sharing denied"));
                            }
                        })
                        .create();

                dialog.getWindow().setType(
                        android.view.WindowManager.LayoutParams
                                .TYPE_ACCESSIBILITY_OVERLAY);

                dialog.show();

                handler.postDelayed(() -> {
                    if (finished.compareAndSet(false, true)) {
                        dialog.dismiss();
                        approvalPending.set(false);
                        callback.accept(result(false, "Sharing approval expired"));
                    }
                }, 20000L);

            } catch (Exception e) {
                approvalPending.set(false);
                callback.accept(result(false, "Observation failed"));
            }
        });
    }

    void executeApprovedStep(
            String taskId,
            String packageName,
            String action,
            String target,
            String text,
            java.util.function.Consumer<JSONObject> callback
    ) {

        if (!isActiveTask(taskId)) {
            callback.accept(result(false, "Task unavailable"));
            return;
        }

        JSONObject found;

        if ("type_text".equals(action)) {

            found = findUniqueEditableTarget(
                    taskId, packageName
            );

        } else if ("click_element".equals(action)) {

            found = findTarget(
                    taskId, target, "clickable"
            );

        } else {

            callback.accept(result(false, "Unsupported action"));
            return;
        }

        if (!found.optBoolean("success", false)) {

            android.util.Log.w(
                    "SANA_AGENT",
                    "Target resolution failed: "
                            + found.optString("message", "Unknown")
            );

            callback.accept(result(false,
                    "Target unavailable or ambiguous"));
            return;
        }

        if (!packageName.equals(
                found.optString("package_name"))) {

            callback.accept(result(false,
                    "Application changed"));
            return;
        }

        requestLocalApproval(
                taskId,
                packageName,
                action,
                target,
                text,
                found.optString("snapshot_id"),
                found.optInt("element_id", -1),
                callback
        );
    }

    synchronized boolean recordCompletedStep(String taskId) {

        if (!isActiveTask(taskId)) {

            return false;
        }

        completedSteps++;

        return true;
    }

    public synchronized JSONObject getTaskStatus() {

        if (activeTaskId != null
                && SystemClock.elapsedRealtime() >= taskExpiresAt) {

            cancelTask();
        }

        JSONObject response = result(
                activeTaskId != null,
                activeTaskId != null
                        ? "Task active"
                        : "No active task"
        );

        try {

            response.put(
                    "completed_steps",
                    completedSteps
            );

            response.put(
                    "remaining_steps",
                    Math.max(0, MAX_STEPS - completedSteps)
            );

            response.put(
                    "step_limit_reached",
                    completedSteps >= MAX_STEPS
            );

        } catch (Exception ignored) {
        }

        return response;
    }

    // ==========================================
    // CANCEL TASK
    // ==========================================

    public synchronized void cancelTask() {

        activeTaskId = null;

        activeGoal = null;

        sharingTaskId = null;
        sharingPackage = null;

        clearApprovedSequence();

        taskExpiresAt = 0L;

        completedSteps = 0;

        deviceController.revokeTaskAuthorization();
    }

    // ==========================================
    // STANDARD RESPONSE
    // ==========================================

    private JSONObject result(
            boolean success,
            String message
    ) {

        JSONObject response = new JSONObject();

        try {

            response.put("success", success);

            response.put("message", message);

        } catch (Exception ignored) {
        }

        return response;
    }
}