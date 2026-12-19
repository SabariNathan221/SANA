package com.sana.assistant;

import android.os.SystemClock;

import java.util.UUID;
import java.util.Set;
import java.util.HashSet;
import java.util.Collections;

public final class TaskAuthorization {

    private static final long MAX_DURATION_MS = 30000L;

    private static final int MAX_ELEMENTS = 20;

    private String activeTaskId;

    private String authorizedPackage;

    private String authorizedSnapshot;

    private long expiresAt;

    private boolean active = false;

    private String approvedAgentTask;
    private String approvedAction;
    private String approvedTarget;
    private String approvedText;
    private int approvedElement = -1;


    private final Set<Integer> authorizedElements =
            new HashSet<>();

    public synchronized String authorizeLocalTask(
            String packageName,
            String snapshotId,
            Set<Integer> elementIds,
            long durationMs
    ) {

        revoke();

        if (packageName == null
                || packageName.trim().isEmpty()
                || snapshotId == null) {

            return null;
        }

        try {

            UUID.fromString(snapshotId);

        } catch (IllegalArgumentException e) {

            return null;
        }

        if (durationMs <= 0
                || durationMs > MAX_DURATION_MS) {

            return null;
        }

        if (elementIds == null
                || elementIds.isEmpty()
                || elementIds.size() > MAX_ELEMENTS) {

            return null;
        }

        Set<Integer> requestedElements =
                new HashSet<>(elementIds);

        for (Integer id : requestedElements) {

            if (id == null || id < 0) {

                return null;
            }
        }

        activeTaskId = UUID.randomUUID().toString();

        authorizedPackage = packageName;

        authorizedSnapshot = snapshotId;

        authorizedElements.addAll(requestedElements);

        expiresAt = SystemClock.elapsedRealtime()
                + durationMs;

        active = true;

        return activeTaskId;
    }


    synchronized String authorizeExactAction(
            String agentTaskId,
            String packageName,
            String snapshotId,
            int elementId,
            String action,
            String target,
            String text
    ) {

        revoke();

        if (agentTaskId == null
                || target == null
                || target.trim().isEmpty()
                || target.length() > 200
                || elementId < 0) {

            return null;
        }

        if (!"click_element".equals(action)
                && !"type_text".equals(action)) {

            return null;
        }

        if ("type_text".equals(action)
                && (text == null || text.length() > 500)) {

            return null;
        }

        if ("click_element".equals(action)
                && text != null) {

            return null;
        }

        String grant = authorizeLocalTask(
                packageName,
                snapshotId,
                Collections.singleton(elementId),
                10000L
        );

        if (grant == null) {
            return null;
        }

        approvedAgentTask = agentTaskId;
        approvedAction = action;
        approvedTarget = target;
        approvedText = text;
        approvedElement = elementId;

        return grant;
    }

    synchronized boolean consumeExactAction(
            String authorizationId,
            String agentTaskId,
            String packageName,
            String snapshotId,
            int elementId,
            String action,
            String target,
            String text
    ) {

        boolean allowed =
                isAuthorized(
                        authorizationId,
                        packageName,
                        snapshotId
                )
                && approvedAgentTask != null
                && approvedAgentTask.equals(agentTaskId)
                && approvedElement == elementId
                && java.util.Objects.equals(
                        approvedAction, action
                )
                && java.util.Objects.equals(
                        approvedTarget, target
                )
                && java.util.Objects.equals(
                        approvedText, text
                )
                && authorizedElements.contains(elementId);

        revoke();

        return allowed;
    }

    public synchronized boolean isAuthorized(
            String taskId,
            String packageName,
            String snapshotId
    ) {

        if (!active) {

            return false;
        }

        if (SystemClock.elapsedRealtime() >= expiresAt) {

            revoke();

            return false;
        }

        return activeTaskId.equals(taskId)
                && authorizedPackage.equals(packageName)
                && authorizedSnapshot.equals(snapshotId);
    }

    public synchronized Set<Integer> consumeElements(
            String taskId,
            String packageName,
            String snapshotId
    ) {

        if (!isAuthorized(
                taskId,
                packageName,
                snapshotId
        )) {

            return Collections.emptySet();
        }

        Set<Integer> permittedElements =
                new HashSet<>(authorizedElements);

        revoke();

        return Collections.unmodifiableSet(
                permittedElements
        );
    }

    public synchronized boolean consume(
            String taskId,
            String packageName,
            String snapshotId
    ) {

        return !consumeElements(
                taskId,
                packageName,
                snapshotId
        ).isEmpty();
    }

    public synchronized void revoke() {

        active = false;

        activeTaskId = null;

        authorizedPackage = null;

        authorizedSnapshot = null;

        authorizedElements.clear();

        approvedAgentTask = null;
        approvedAction = null;
        approvedTarget = null;
        approvedText = null;
        approvedElement = -1;

        expiresAt = 0L;
    }

    public synchronized boolean hasActiveTask() {

        if (!active) {

            return false;
        }

        if (SystemClock.elapsedRealtime() >= expiresAt) {

            revoke();

            return false;
        }

        return true;
    }
}