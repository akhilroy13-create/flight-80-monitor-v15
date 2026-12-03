/**
 * Flight-80 Monitor — Trusted Firebase Notification & Family Pairing Relay
 * Hosted on Google Apps Script (Free Consumer Tier, linked to GCP project "flight80monitor").
 *
 * Required Script Properties (Project Settings -> Script Properties):
 *   - FIREBASE_PROJECT_ID : "flight80monitor"
 *   - FIREBASE_DB_URL     : "https://flight80monitor-default-rtdb.firebaseio.com" (exact RTDB URL, no trailing slash)
 *   - FIREBASE_WEB_API_KEY: "<Web API Key from Firebase Console Project Settings>"
 *
 * Architecture & Security Notes:
 *   - Never hardcode keys, service-account JSONs, or RTSP credentials in this file.
 *   - Every mutating/query action requires a valid Firebase Auth ID token verified against BOTH
 *     JWT claims (aud / iss === config.projectId) and Google Identity Toolkit `accounts:lookup`.
 *   - Firebase RTDB REST API does not support cross-path multi-key ACID transactions; therefore
 *     invitation redemption implements an explicit recoverable state machine:
 *       CREATED -> RESERVED (bounded 60s TTL, locked via ETag CAS) -> COMMITTED
 *     with safe same-UID retry recovery on partial writes and capacity verification before commit.
 *   - Apps Script Web Apps always return HTTP 200 at the HTTP layer for ContentService responses;
 *     structured status codes are returned in JSON `{ ok: boolean, status: number, ... }`.
 */

var DEFAULT_PROJECT_ID = 'flight80monitor';
var MAX_INVITE_ATTEMPTS = 5;
var INVITE_WINDOW_MS = 15 * 60 * 1000;
var INVITE_LOCKOUT_MS = 15 * 60 * 1000;
var RESERVATION_TTL_MS = 60 * 1000;
// Exceeds Apps Script's 6-minute (360s) max execution timeout so an active worker's
// IN_PROGRESS claim cannot naturally expire while it is still dispatching FCM calls.
var CLAIM_TTL_MS = 7 * 60 * 1000;
var MAX_ALERTS_PER_MINUTE_PER_FAMILY = 20;
var DEFAULT_INVITE_TTL_MS = 15 * 60 * 1000;
var MAX_INVITE_TTL_MS = 24 * 60 * 60 * 1000;

function doGet() {
  return jsonResponse({
    ok: true,
    status: 200,
    service: 'flight80-monitor-relay',
    message: 'Use HTTPS POST with action and Firebase idToken.'
  });
}

function doPost(e) {
  try {
    if (!e || !e.postData || !e.postData.contents) {
      return jsonResponse({ ok: false, status: 400, error: 'Missing JSON request body.' });
    }

    var body;
    try {
      body = JSON.parse(e.postData.contents);
    } catch (parseErr) {
      return jsonResponse({ ok: false, status: 400, error: 'Malformed JSON body.' });
    }

    var action = sanitizeString(body.action, 48);
    if (!action) {
      return jsonResponse({ ok: false, status: 400, error: 'Missing action field.' });
    }

    if (action === 'healthCheck') {
      var cfg = getConfig();
      return jsonResponse({
        ok: Boolean(cfg.projectId && cfg.dbUrl && cfg.webApiKey),
        status: 200,
        projectId: cfg.projectId,
        configuredDbUrl: Boolean(cfg.dbUrl),
        configuredWebApiKey: Boolean(cfg.webApiKey)
      });
    }

    var config = requireConfig();
    var idToken = sanitizeString(body.idToken, 4096);
    if (!idToken) {
      return jsonResponse({ ok: false, status: 401, error: 'Missing Firebase idToken.' });
    }

    var verifiedUser = verifyFirebaseIdToken(idToken, config);
    if (!verifiedUser) {
      return jsonResponse({ ok: false, status: 401, error: 'Invalid, expired, or wrong-project Firebase ID token.' });
    }

    switch (action) {
      case 'sendAlertNotification':
        return handleSendAlertNotification(body, verifiedUser, config);
      case 'generateInvitation':
        return handleGenerateInvitation(body, verifiedUser, config);
      case 'redeemInvitation':
        return handleRedeemInvitation(body, verifiedUser, config);
      case 'registerMonitorDevice':
        return handleRegisterMonitorDevice(body, verifiedUser, config);
      default:
        return jsonResponse({ ok: false, status: 400, error: 'Unsupported action.' });
    }
  } catch (err) {
    return jsonResponse({
      ok: false,
      status: 500,
      error: err && err.message ? String(err.message).slice(0, 200) : 'Internal relay error.'
    });
  }
}

// ---------------------------------------------------------------------------
// 1. Per-Recipient FCM Partial Delivery & Retry Handler
// ---------------------------------------------------------------------------

function handleSendAlertNotification(body, user, config) {
  var familyId = validateKey(body.familyId);
  var eventId = validateKey(body.eventId);
  var deviceId = validateKey(body.deviceId);
  if (!familyId || !eventId || !deviceId) {
    return jsonResponse({ ok: false, status: 400, error: 'Invalid familyId, eventId, or deviceId.' });
  }

  // 1. Verify active family membership & active registered monitor_tablet ownership
  var member = rtdbGet(config, 'families/' + familyId + '/members/' + user.uid);
  if (!member || member.active === false) {
    return jsonResponse({ ok: false, status: 403, error: 'Caller is not an active member of this family.' });
  }

  var device = rtdbGet(config, 'families/' + familyId + '/devices/' + deviceId);
  if (!device || device.active !== true || device.ownerUid !== user.uid || device.deviceRole !== 'monitor_tablet') {
    return jsonResponse({ ok: false, status: 403, error: 'Device is not an active authorized monitor tablet for this user.' });
  }

  // 2. Verify the alert record actually exists in RTDB and belongs to this device/user
  var alertRecord = rtdbGet(config, 'families/' + familyId + '/alerts/' + eventId);
  if (!alertRecord || alertRecord.deviceId !== deviceId || alertRecord.deviceOwnerUid !== user.uid) {
    return jsonResponse({ ok: false, status: 404, error: 'Matching alert record not found in family database.' });
  }

  // 3. Gather authorized active parent phone FCM tokens only (strictly exclude monitor_device, inactive, unregistered)
  var tokensByUser = rtdbGet(config, 'familyPrivateTokens/' + familyId) || {};
  var membersMap = rtdbGet(config, 'families/' + familyId + '/members') || {};
  var devicesMap = rtdbGet(config, 'families/' + familyId + '/devices') || {};
  var activeRecipients = [];

  Object.keys(tokensByUser).forEach(function (memberUid) {
    var memberRecord = membersMap[memberUid];
    if (!memberRecord || memberRecord.role !== 'parent' || memberRecord.active === false) {
      return; // Never send push notifications to monitor_device, removed, or inactive members
    }
    var deviceTokens = tokensByUser[memberUid] || {};
    Object.keys(deviceTokens).forEach(function (targetDeviceId) {
      if (targetDeviceId === deviceId) {
        return; // Originating monitor tablet already triggers its local alarm directly
      }
      var tokenEntry = deviceTokens[targetDeviceId];
      if (!tokenEntry || typeof tokenEntry.token !== 'string' || tokenEntry.token.length < 20) {
        return;
      }
      if (tokenEntry.uid !== memberUid || tokenEntry.deviceId !== targetDeviceId || tokenEntry.role !== 'parent') {
        return; // Token metadata must strictly match parent role and owning uid/deviceId
      }
      var devSummary = devicesMap[targetDeviceId];
      if (!devSummary ||
        devSummary.active !== true ||
        devSummary.ownerUid !== memberUid ||
        devSummary.deviceRole !== 'parent_phone') {
        return; // Exclude unregistered, deactivated, or non-parent_phone devices
      }
      var devLabel = devSummary.deviceName
        ? sanitizeString(devSummary.deviceName, 36)
        : (sanitizeString(memberRecord.displayName, 24) || 'Parent Device');
      activeRecipients.push({
        recipientKey: memberUid + '_' + targetDeviceId,
        uid: memberUid,
        deviceId: targetDeviceId,
        memberLabel: devLabel,
        token: tokenEntry.token
      });
    });
  });

  // 4. Atomically claim PENDING / retryable recipients with LockService + ETag CAS IN_PROGRESS lease
  var ledgerPath = 'families/' + familyId + '/notificationDeliveries/' + eventId;
  var claimId = 'claim-' + sha256Hex(Utilities.getUuid() + ':' + Date.now()).slice(0, 16);
  var recipientsToSend = [];
  var noRecipientsHandled = false;
  var preCountsResult = null;
  var rateLimited = false;
  var inProgressSkipped = 0;

  var claimLock = LockService.getScriptLock();
  if (!claimLock.tryLock(5000)) {
    return jsonResponse({
      ok: false,
      status: 409,
      error: 'Concurrent notification dispatch in progress. Retry shortly.'
    });
  }

  try {
    var casAttempt = 0;
    var claimedOk = false;
    while (casAttempt < 3 && !claimedOk) {
      casAttempt++;
      var claimNowMs = Date.now();
      var ledgerFetch = rtdbGetWithEtag(config, ledgerPath);
      var existingDelivery = ledgerFetch.data || {};
      var deliveryRecipients = cloneObject(existingDelivery.recipients || {});

      if (activeRecipients.length === 0 && Object.keys(deliveryRecipients).length === 0) {
        var emptyLedger = {
          eventId: eventId,
          overallState: 'NO_RECIPIENTS',
          updatedAtEpochMs: claimNowMs,
          sentCount: 0,
          inProgressCount: 0,
          retryableFailureCount: 0,
          permanentFailureCount: 0,
          recipients: {}
        };
        if (rtdbPutIfMatchWithEtag(config, ledgerPath, emptyLedger, ledgerFetch.etag).ok) {
          rtdbPatch(config, 'families/' + familyId + '/alerts/' + eventId + '/notificationStatus', {
            state: 'NO_RECIPIENTS',
            updatedAtEpochMs: claimNowMs,
            deliveredCount: 0,
            failedCount: 0,
            retryableFailureCount: 0,
            permanentFailureCount: 0,
            detail: 'No authorized active parent phone FCM tokens registered.'
          });
          noRecipientsHandled = true;
          claimedOk = true;
          break;
        }
        continue;
      }

      recipientsToSend = [];
      inProgressSkipped = 0;
      var claimExpiresAt = claimNowMs + CLAIM_TTL_MS;

      activeRecipients.forEach(function (recipient) {
        var prior = deliveryRecipients[recipient.recipientKey];
        if (prior && prior.status === 'SENT') {
          return; // Skip already delivered device
        }
        if (prior && prior.status === 'IN_PROGRESS' && Number(prior.claimExpiresAtEpochMs || 0) > claimNowMs) {
          inProgressSkipped++;
          return; // Another simultaneous worker holds an active claim for this recipient
        }
        deliveryRecipients[recipient.recipientKey] = {
          recipientKey: recipient.recipientKey,
          uid: recipient.uid,
          deviceId: recipient.deviceId,
          memberLabel: recipient.memberLabel,
          status: 'IN_PROGRESS',
          claimId: claimId,
          claimExpiresAtEpochMs: claimExpiresAt,
          attemptCount: prior ? Number(prior.attemptCount || 0) : 0,
          lastAttemptEpochMs: prior ? Number(prior.lastAttemptEpochMs || 0) : 0,
          lastHttpCode: prior ? Number(prior.lastHttpCode || 0) : 0,
          lastError: prior && prior.lastError ? prior.lastError : ''
        };
        recipientsToSend.push(recipient);
      });

      if (recipientsToSend.length === 0) {
        preCountsResult = summarizeDeliveryRecipients(deliveryRecipients);
        claimedOk = true;
        break;
      }

      if (!canSendFamilyNotificationRateUnlocked(familyId)) {
        rateLimited = true;
        claimedOk = true;
        break;
      }

      var pendingCounts = summarizeDeliveryRecipients(deliveryRecipients);
      var claimLedger = {
        eventId: eventId,
        overallState: pendingCounts.overallState,
        updatedAtEpochMs: claimNowMs,
        sentCount: pendingCounts.sentCount,
        inProgressCount: pendingCounts.inProgressCount,
        retryableFailureCount: pendingCounts.retryableFailureCount,
        permanentFailureCount: pendingCounts.permanentFailureCount,
        recipients: deliveryRecipients
      };
      var casClaim = rtdbPutIfMatchWithEtag(config, ledgerPath, claimLedger, ledgerFetch.etag);
      if (casClaim.ok) {
        consumeFamilyNotificationRateUnlocked(familyId);
        claimedOk = true;
      }
    }

    if (!claimedOk) {
      return jsonResponse({
        ok: false,
        status: 409,
        error: 'Unable to acquire exclusive notification delivery claim due to contention.'
      });
    }
  } finally {
    claimLock.releaseLock();
  }

  if (noRecipientsHandled) {
    return jsonResponse({
      ok: true,
      status: 200,
      state: 'NO_RECIPIENTS',
      deliveredCount: 0,
      failedCount: 0,
      retryableFailureCount: 0,
      permanentFailureCount: 0,
      detail: 'NO_RECIPIENTS'
    });
  }

  if (rateLimited) {
    return jsonResponse({
      ok: false,
      status: 429,
      error: 'Notification rate limit exceeded for family. Alert remains saved in Firebase.'
    });
  }

  if (recipientsToSend.length === 0 && preCountsResult) {
    return jsonResponse({
      ok: true,
      status: 200,
      deduplicated: true,
      inProgress: inProgressSkipped > 0,
      state: preCountsResult.overallState,
      deliveredCount: preCountsResult.sentCount,
      failedCount: preCountsResult.retryableFailureCount + preCountsResult.permanentFailureCount,
      retryableFailureCount: preCountsResult.retryableFailureCount,
      permanentFailureCount: preCountsResult.permanentFailureCount,
      detail: inProgressSkipped > 0
        ? (buildDeliveryDetail(preCountsResult) + ', InProgress=' + inProgressSkipped)
        : buildDeliveryDetail(preCountsResult)
    });
  }

  // 5. Send sanitized data-only FCM HTTP v1 push notifications outside lock (never include RTSP credentials or tokens)
  var nowMs = Date.now();
  var safeTitle = sanitizeString(alertRecord.title, 120) || 'Flight-80 Monitor Alert';
  var safeBody = sanitizeString(alertRecord.description, 240) || 'Please check the monitoring dashboard and the baby.';
  var safePriority = sanitizeString(alertRecord.priority, 24) || 'HIGH';
  var safeCategory = sanitizeString(alertRecord.category, 64) || 'ALERT';
  var dataPayload = {
    eventId: String(eventId),
    familyId: String(familyId),
    deviceId: String(deviceId),
    category: safeCategory,
    priority: safePriority,
    title: safeTitle,
    body: safeBody,
    createdAtEpochMs: String(alertRecord.createdAtEpochMs || nowMs),
    sourceTimestampEpochMs: String(alertRecord.sourceTimestampEpochMs || nowMs)
  };

  var outcomesByKey = {};
  var prunedCount = 0;

  recipientsToSend.forEach(function (recipient) {
    // Refresh lease & confirm we still own this recipient's IN_PROGRESS claim before dispatching FCM
    var preSendLease = renewFcmDeliveryLease(config, ledgerPath, recipient.recipientKey, claimId);
    if (preSendLease.lostClaim) {
      return; // Another worker reclaimed or finalized this recipient; do not send duplicate FCM
    }

    var sendResult = sendFcmHttpV1WithRetry(
      config.projectId,
      recipient.token,
      dataPayload,
      function () {
        var retryLease = renewFcmDeliveryLease(config, ledgerPath, recipient.recipientKey, claimId);
        return !retryLease.lostClaim;
      }
    );

    if (sendResult.abortedClaimLost) {
      return; // Lease was lost before retry; do not overwrite the new owner's claim
    }

    var attemptTs = Date.now();
    var outcome = {
      recipientKey: recipient.recipientKey,
      uid: recipient.uid,
      deviceId: recipient.deviceId,
      memberLabel: recipient.memberLabel,
      attemptsUsed: sendResult.attemptsUsed,
      lastAttemptEpochMs: attemptTs,
      lastHttpCode: sendResult.httpCode,
      claimId: null,
      claimExpiresAtEpochMs: 0
    };

    if (sendResult.ok) {
      outcome.status = 'SENT';
      outcome.lastError = '';
    } else if (sendResult.shouldPruneToken) {
      outcome.status = 'PERMANENT_FAILURE';
      outcome.lastError = sanitizeString(sendResult.errorMessage || 'Unregistered FCM token (pruned).', 120);
      rtdbDelete(config, 'familyPrivateTokens/' + familyId + '/' + recipient.uid + '/' + recipient.deviceId);
      prunedCount++;
    } else {
      outcome.status = 'RETRYABLE_FAILURE';
      outcome.lastError = sanitizeString(sendResult.errorMessage || ('Transient FCM error HTTP ' + sendResult.httpCode), 120);
    }

    outcomesByKey[recipient.recipientKey] = outcome;
  });

  // 6. CAS-merge our claimed outcomes back into notificationDeliveries & summary notificationStatus
  var finalNowMs = Date.now();
  var finalCounts = null;
  var finalDetail = '';
  var updatedAny = false;

  var finalizeLock = LockService.getScriptLock();
  var gotFinalizeLock = finalizeLock.tryLock(5000);
  try {
    var mergedOk = false;
    for (var mergeTry = 0; mergeTry < 3 && !mergedOk; mergeTry++) {
      var latestFetch = rtdbGetWithEtag(config, ledgerPath);
      var latestLedger = latestFetch.data || {};
      var mergedRecipients = cloneObject(latestLedger.recipients || {});
      updatedAny = false;

      Object.keys(outcomesByKey).forEach(function (k) {
        var out = outcomesByKey[k];
        var existingRec = mergedRecipients[k];
        // Update strictly only when the stored claimId still matches our worker's claimId.
        // Never overwrite another worker's active IN_PROGRESS claim or newer completed state.
        if (existingRec && existingRec.claimId === claimId) {
          var priorAttempts = Number(existingRec.attemptCount || 0);
          mergedRecipients[k] = {
            recipientKey: out.recipientKey,
            uid: out.uid,
            deviceId: out.deviceId,
            memberLabel: out.memberLabel,
            status: out.status,
            claimId: null,
            claimExpiresAtEpochMs: 0,
            attemptCount: priorAttempts + Number(out.attemptsUsed || 1),
            lastAttemptEpochMs: out.lastAttemptEpochMs,
            lastHttpCode: out.lastHttpCode,
            lastError: out.lastError
          };
          updatedAny = true;
        }
      });

      finalCounts = summarizeDeliveryRecipients(mergedRecipients);
      finalDetail = buildDeliveryDetail(finalCounts, prunedCount);

      if (!updatedAny) {
        // Nothing owned by this worker remains in the ledger; preserve authoritative state untouched
        mergedOk = true;
        break;
      }

      var finalLedger = {
        eventId: eventId,
        overallState: finalCounts.overallState,
        updatedAtEpochMs: finalNowMs,
        sentCount: finalCounts.sentCount,
        inProgressCount: finalCounts.inProgressCount,
        retryableFailureCount: finalCounts.retryableFailureCount,
        permanentFailureCount: finalCounts.permanentFailureCount,
        recipients: mergedRecipients
      };
      mergedOk = rtdbPutIfMatchWithEtag(config, ledgerPath, finalLedger, latestFetch.etag).ok;
    }

    if (mergedOk && updatedAny && finalCounts) {
      var failedSum = finalCounts.retryableFailureCount + finalCounts.permanentFailureCount;
      rtdbPatch(config, 'families/' + familyId + '/alerts/' + eventId + '/notificationStatus', {
        state: finalCounts.overallState,
        updatedAtEpochMs: finalNowMs,
        deliveredCount: finalCounts.sentCount,
        failedCount: failedSum,
        retryableFailureCount: finalCounts.retryableFailureCount,
        permanentFailureCount: finalCounts.permanentFailureCount,
        detail: finalDetail
      });
    }
  } finally {
    if (gotFinalizeLock) {
      finalizeLock.releaseLock();
    }
  }

  if (!finalCounts) {
    finalCounts = summarizeDeliveryRecipients(outcomesByKey);
    finalDetail = buildDeliveryDetail(finalCounts, prunedCount);
  }
  var failedTotal = finalCounts.retryableFailureCount + finalCounts.permanentFailureCount;

  var shouldReportOk = finalCounts.overallState === 'SENT' ||
    finalCounts.overallState === 'PARTIAL' ||
    finalCounts.overallState === 'NO_RECIPIENTS' ||
    finalCounts.overallState === 'PENDING' ||
    (finalCounts.overallState === 'FAILED' && finalCounts.retryableFailureCount === 0);

  return jsonResponse({
    ok: shouldReportOk,
    status: shouldReportOk ? 200 : 502,
    inProgress: finalCounts.inProgressCount > 0,
    state: finalCounts.overallState,
    deliveredCount: finalCounts.sentCount,
    failedCount: failedTotal,
    retryableFailureCount: finalCounts.retryableFailureCount,
    permanentFailureCount: finalCounts.permanentFailureCount,
    prunedCount: prunedCount,
    detail: finalDetail,
    error: shouldReportOk ? null : finalDetail
  });
}

function renewFcmDeliveryLease(config, ledgerPath, recipientKey, claimId) {
  var lock = LockService.getScriptLock();
  if (!lock.tryLock(2000)) {
    // Unable to acquire short lock; rely on existing CLAIM_TTL_MS rather than falsely aborting
    return { ok: true, renewed: false, lostClaim: false };
  }
  try {
    for (var attempt = 0; attempt < 3; attempt++) {
      var fetch = rtdbGetWithEtag(config, ledgerPath);
      var ledger = fetch.data;
      if (!ledger || !ledger.recipients || !ledger.recipients[recipientKey]) {
        return { ok: false, renewed: false, lostClaim: true };
      }
      var rec = ledger.recipients[recipientKey];
      if (rec.status !== 'IN_PROGRESS' || rec.claimId !== claimId) {
        return { ok: false, renewed: false, lostClaim: true };
      }
      var nowMs = Date.now();
      var nextLedger = cloneObject(ledger);
      nextLedger.updatedAtEpochMs = nowMs;
      nextLedger.recipients[recipientKey].claimExpiresAtEpochMs = nowMs + CLAIM_TTL_MS;
      if (rtdbPutIfMatchWithEtag(config, ledgerPath, nextLedger, fetch.etag).ok) {
        return {
          ok: true,
          renewed: true,
          lostClaim: false,
          claimExpiresAtEpochMs: nextLedger.recipients[recipientKey].claimExpiresAtEpochMs
        };
      }
    }
    return { ok: true, renewed: false, lostClaim: false };
  } finally {
    lock.releaseLock();
  }
}

function summarizeDeliveryRecipients(recipientsMap) {
  var sentCount = 0;
  var inProgressCount = 0;
  var retryableFailureCount = 0;
  var permanentFailureCount = 0;
  var pendingCount = 0;
  var keys = Object.keys(recipientsMap || {});

  keys.forEach(function (k) {
    var rec = recipientsMap[k];
    if (!rec) return;
    if (rec.status === 'SENT') sentCount++;
    else if (rec.status === 'IN_PROGRESS') inProgressCount++;
    else if (rec.status === 'RETRYABLE_FAILURE') retryableFailureCount++;
    else if (rec.status === 'PERMANENT_FAILURE') permanentFailureCount++;
    else pendingCount++;
  });

  var total = sentCount + inProgressCount + retryableFailureCount + permanentFailureCount + pendingCount;
  var overallState = 'NO_RECIPIENTS';
  if (total > 0) {
    if (sentCount === total) overallState = 'SENT';
    else if (sentCount > 0) overallState = 'PARTIAL';
    else if ((inProgressCount > 0 || pendingCount > 0) && retryableFailureCount === 0 && permanentFailureCount === 0) overallState = 'PENDING';
    else overallState = 'FAILED';
  }

  return {
    total: total,
    sentCount: sentCount,
    inProgressCount: inProgressCount,
    retryableFailureCount: retryableFailureCount,
    permanentFailureCount: permanentFailureCount,
    pendingCount: pendingCount,
    overallState: overallState
  };
}

function buildDeliveryDetail(counts, prunedCount) {
  var prunedSuffix = prunedCount && prunedCount > 0 ? (', Pruned=' + prunedCount) : '';
  return 'Sent=' + counts.sentCount +
    ', RetryableFailed=' + counts.retryableFailureCount +
    ', PermanentFailed=' + counts.permanentFailureCount +
    prunedSuffix;
}

// ---------------------------------------------------------------------------
// 2. Invitation Generation & Recoverable Saga Redemption
//    State Machine: CREATED -> RESERVED (60s TTL, ETag CAS) -> COMMITTED
// ---------------------------------------------------------------------------

function handleGenerateInvitation(body, user, config) {
  var familyId = validateKey(body.familyId);
  if (!familyId) {
    return jsonResponse({ ok: false, status: 400, error: 'Invalid familyId.' });
  }

  var member = rtdbGet(config, 'families/' + familyId + '/members/' + user.uid);
  if (!member || member.role !== 'parent') {
    return jsonResponse({ ok: false, status: 403, error: 'Only an existing family parent can generate invitations.' });
  }

  var meta = rtdbGet(config, 'families/' + familyId + '/meta');
  if (!meta) {
    return jsonResponse({ ok: false, status: 404, error: 'Family metadata not found.' });
  }

  var members = rtdbGet(config, 'families/' + familyId + '/members') || {};
  var parentCount = countParents(members);
  var maxParents = Number(meta.maxParents || 2);
  if (parentCount >= maxParents) {
    return jsonResponse({
      ok: false,
      status: 409,
      error: 'Maximum number of authorized parents (' + maxParents + ') already reached.'
    });
  }

  var ttlMs = Number(body.ttlMs || DEFAULT_INVITE_TTL_MS);
  if (!isFinite(ttlMs) || ttlMs < 60000 || ttlMs > MAX_INVITE_TTL_MS) {
    ttlMs = DEFAULT_INVITE_TTL_MS;
  }

  var rawCode = generateInviteCode();
  var codeHash = sha256Hex(normalizeInviteCode(rawCode));
  var nowMs = Date.now();
  var expiresAt = nowMs + ttlMs;

  var saved = rtdbPut(config, 'invitations/' + codeHash, {
    codeHash: codeHash,
    familyId: familyId,
    familyName: sanitizeString(meta.familyName, 64) || 'Flight-80 Family',
    createdByUid: user.uid,
    createdAtEpochMs: nowMs,
    expiresAtEpochMs: expiresAt,
    status: 'CREATED',
    used: false,
    reservedByUid: null,
    reservedAtEpochMs: null,
    reservationExpiresAtEpochMs: null,
    committedByUid: null,
    committedAtEpochMs: null,
    usedByUid: null,
    usedAtEpochMs: null,
    targetRole: 'parent'
  });

  if (!saved) {
    return jsonResponse({ ok: false, status: 503, error: 'Failed to store invitation in Firebase RTDB.' });
  }

  return jsonResponse({
    ok: true,
    status: 200,
    inviteCode: rawCode,
    familyId: familyId,
    familyName: meta.familyName,
    expiresAtEpochMs: expiresAt
  });
}

function verifyActiveReservation(config, codeHash, uid) {
  var checkFetch = rtdbGetWithEtag(config, 'invitations/' + codeHash);
  var inv = checkFetch.data;
  var checkNowMs = Date.now();
  if (!inv) {
    return { ok: false, error: 'Invitation record vanished during redemption.' };
  }
  if (inv.status !== 'RESERVED') {
    return { ok: false, error: 'Invitation reservation is no longer in RESERVED state.' };
  }
  if (inv.reservedByUid !== uid) {
    return { ok: false, error: 'Invitation reservation is held by another account.' };
  }
  if (checkNowMs > Number(inv.reservationExpiresAtEpochMs || 0)) {
    return { ok: false, error: 'Invitation reservation expired during processing. Please retry.' };
  }
  if (checkNowMs > Number(inv.expiresAtEpochMs || 0)) {
    return { ok: false, error: 'Invitation code expired during processing.' };
  }
  return { ok: true, invite: inv, etag: checkFetch.etag };
}

function rollbackPartialRedemption(config, familyId, uid, wroteMemberInThisCall, wroteUserFamilyInThisCall) {
  if (wroteUserFamilyInThisCall) {
    rtdbDelete(config, 'userFamilies/' + uid + '/' + familyId);
  }
  if (wroteMemberInThisCall) {
    rtdbDelete(config, 'families/' + familyId + '/members/' + uid);
  }
}

function handleRedeemInvitation(body, user, config) {
  var rawCode = sanitizeString(body.inviteCode, 64);
  var normalizedCode = normalizeInviteCode(rawCode);
  if (!normalizedCode || normalizedCode.length < 8) {
    return jsonResponse({ ok: false, status: 400, error: 'Enter a valid invitation code.' });
  }

  var redeemLock = LockService.getScriptLock();
  if (!redeemLock.tryLock(5000)) {
    return jsonResponse({
      ok: false,
      status: 409,
      error: 'Concurrent invitation redemption in progress. Retry in a few seconds.'
    });
  }

  try {
    var nowMs = Date.now();
    var attemptRecord = rtdbGet(config, 'inviteAttempts/' + user.uid) || {
      failedCount: 0,
      windowStartedAtEpochMs: nowMs,
      lockedUntilEpochMs: 0
    };

    if (attemptRecord.lockedUntilEpochMs && nowMs < attemptRecord.lockedUntilEpochMs) {
      var retrySec = Math.ceil((attemptRecord.lockedUntilEpochMs - nowMs) / 1000);
      return jsonResponse({
        ok: false,
        status: 429,
        error: 'Too many invalid invitation attempts. Try again in ' + retrySec + ' seconds.'
      });
    }

    var codeHash = sha256Hex(normalizedCode);
    var inviteFetch = rtdbGetWithEtag(config, 'invitations/' + codeHash);
    var invite = inviteFetch.data;

    if (!invite) {
      recordFailedInviteAttempt(config, user.uid, attemptRecord, nowMs);
      return jsonResponse({ ok: false, status: 404, error: 'Invitation code is invalid or expired.' });
    }

    // Idempotent replay check: if already committed by THIS same user and membership exists, succeed safely
    if (invite.status === 'COMMITTED' || invite.used === true) {
      if ((invite.committedByUid === user.uid || invite.usedByUid === user.uid) && invite.familyId) {
        var existingMember = rtdbGet(config, 'families/' + invite.familyId + '/members/' + user.uid);
        var existingUserFamily = rtdbGet(config, 'userFamilies/' + user.uid + '/' + invite.familyId);
        if (existingMember && existingUserFamily) {
          return jsonResponse({
            ok: true,
            status: 200,
            familyId: invite.familyId,
            familyName: invite.familyName || 'Flight-80 Family',
            role: 'parent'
          });
        }
      }
      recordFailedInviteAttempt(config, user.uid, attemptRecord, nowMs);
      return jsonResponse({ ok: false, status: 409, error: 'This invitation code has already been used.' });
    }

    if (nowMs > Number(invite.expiresAtEpochMs || 0)) {
      recordFailedInviteAttempt(config, user.uid, attemptRecord, nowMs);
      return jsonResponse({ ok: false, status: 410, error: 'This invitation code has expired.' });
    }

    var familyId = validateKey(invite.familyId);
    if (!familyId) {
      return jsonResponse({ ok: false, status: 500, error: 'Corrupt invitation family reference.' });
    }

    // Check active reservation ownership BEFORE reserving or writing membership
    var isReserved = invite.status === 'RESERVED';
    var reservationActive = isReserved && Number(invite.reservationExpiresAtEpochMs || 0) > nowMs;
    if (reservationActive && invite.reservedByUid !== user.uid) {
      return jsonResponse({
        ok: false,
        status: 409,
        error: 'Invitation code is currently reserved by another pending join. Retry in a few seconds.'
      });
    }

    // Verify family exists and has parent capacity (allows same-UID recovery if member row was already written)
    var members = rtdbGet(config, 'families/' + familyId + '/members') || {};
    var meta = rtdbGet(config, 'families/' + familyId + '/meta');
    if (!meta) {
      return jsonResponse({ ok: false, status: 404, error: 'Target family no longer exists.' });
    }
    var maxParents = Number(meta.maxParents || 2);
    if (!members[user.uid] && countParents(members) >= maxParents) {
      return jsonResponse({
        ok: false,
        status: 409,
        error: 'Family already has the maximum number of authorized parents (' + maxParents + ').'
      });
    }

    // Step 1: Transition CREATED (or expired RESERVED, or extend same-UID RESERVED) -> RESERVED via ETag CAS
    var reserveNowMs = Date.now();
    var reservedInvite = cloneObject(invite);
    reservedInvite.status = 'RESERVED';
    reservedInvite.used = false;
    reservedInvite.reservedByUid = user.uid;
    reservedInvite.reservedAtEpochMs = reserveNowMs;
    reservedInvite.reservationExpiresAtEpochMs = reserveNowMs + RESERVATION_TTL_MS;

    var reserveCas = rtdbPutIfMatchWithEtag(config, 'invitations/' + codeHash, reservedInvite, inviteFetch.etag);
    if (!reserveCas.ok) {
      return jsonResponse({
        ok: false,
        status: 409,
        error: 'Invitation code was updated concurrently. Retry redeeming.'
      });
    }

    // Step 2: Re-verify reservation immediately BEFORE writing members/{uid}
    var wroteMemberInThisCall = false;
    var wroteUserFamilyInThisCall = false;

    var checkBeforeMember = verifyActiveReservation(config, codeHash, user.uid);
    if (!checkBeforeMember.ok) {
      return jsonResponse({ ok: false, status: 409, error: checkBeforeMember.error });
    }

    var displayName = sanitizeString(body.displayName, 48) ||
      sanitizeString(user.displayName, 48) ||
      deriveNameFromEmail(user.email);

    if (!members[user.uid] || members[user.uid].role !== 'parent') {
      var memberSaved = rtdbPut(config, 'families/' + familyId + '/members/' + user.uid, {
        uid: user.uid,
        email: user.email || '',
        displayName: displayName,
        role: 'parent',
        joinedAt: reserveNowMs
      });
      if (!memberSaved) {
        return jsonResponse({
          ok: false,
          status: 503,
          error: 'Temporary database error saving family membership. Safe to retry with the same invitation code.'
        });
      }
      wroteMemberInThisCall = !members[user.uid];
    }

    // Step 3: Re-verify reservation immediately BEFORE writing userFamilies/{uid}/{familyId}
    var checkBeforeUserFamily = verifyActiveReservation(config, codeHash, user.uid);
    if (!checkBeforeUserFamily.ok) {
      rollbackPartialRedemption(config, familyId, user.uid, wroteMemberInThisCall, false);
      return jsonResponse({ ok: false, status: 409, error: checkBeforeUserFamily.error });
    }

    var existingUserFamily = rtdbGet(config, 'userFamilies/' + user.uid + '/' + familyId);
    if (!existingUserFamily || existingUserFamily.role !== 'parent') {
      var userFamilySaved = rtdbPut(config, 'userFamilies/' + user.uid + '/' + familyId, {
        role: 'parent',
        joinedAt: reserveNowMs
      });
      if (!userFamilySaved) {
        return jsonResponse({
          ok: false,
          status: 503,
          error: 'Temporary database error linking user family index. Safe to retry with the same invitation code.'
        });
      }
      wroteUserFamilyInThisCall = !existingUserFamily;
    }

    // Step 4: Re-verify reservation ownership & expiry immediately BEFORE COMMITTED ETag CAS transition
    var checkBeforeCommit = verifyActiveReservation(config, codeHash, user.uid);
    if (!checkBeforeCommit.ok) {
      rollbackPartialRedemption(config, familyId, user.uid, wroteMemberInThisCall, wroteUserFamilyInThisCall);
      return jsonResponse({ ok: false, status: 409, error: checkBeforeCommit.error });
    }

    var commitTs = Date.now();
    var committedInvite = cloneObject(checkBeforeCommit.invite);
    committedInvite.status = 'COMMITTED';
    committedInvite.used = true;
    committedInvite.committedByUid = user.uid;
    committedInvite.committedAtEpochMs = commitTs;
    committedInvite.usedByUid = user.uid;
    committedInvite.usedAtEpochMs = commitTs;

    var commitCas = rtdbPutIfMatchWithEtag(
      config,
      'invitations/' + codeHash,
      committedInvite,
      checkBeforeCommit.etag
    );
    if (!commitCas.ok) {
      var latestAfterConflict = rtdbGet(config, 'invitations/' + codeHash);
      if (!latestAfterConflict || latestAfterConflict.status !== 'COMMITTED' || latestAfterConflict.committedByUid !== user.uid) {
        rollbackPartialRedemption(config, familyId, user.uid, wroteMemberInThisCall, wroteUserFamilyInThisCall);
        return jsonResponse({
          ok: false,
          status: 409,
          error: 'Invitation reservation conflicted or expired before finalization. Partial changes rolled back; please retry.'
        });
      }
    }

    rtdbDelete(config, 'inviteAttempts/' + user.uid);

    return jsonResponse({
      ok: true,
      status: 200,
      familyId: familyId,
      familyName: meta.familyName || invite.familyName || 'Flight-80 Family',
      role: 'parent'
    });
  } finally {
    redeemLock.releaseLock();
  }
}

// ---------------------------------------------------------------------------
// 3. Parent-Only Monitor Device Registration & Atomic ETag CAS Replacement
// ---------------------------------------------------------------------------

function handleRegisterMonitorDevice(body, user, config) {
  var familyId = validateKey(body.familyId);
  var deviceId = validateKey(body.deviceId);
  var deviceName = sanitizeString(body.deviceName, 64) || 'Monitoring Tablet';
  var replaceExisting = body.replaceExisting === true;

  if (!familyId || !deviceId) {
    return jsonResponse({ ok: false, status: 400, error: 'Invalid familyId or deviceId.' });
  }

  var member = rtdbGet(config, 'families/' + familyId + '/members/' + user.uid);
  if (!member || member.role !== 'parent' || member.active === false) {
    return jsonResponse({
      ok: false,
      status: 403,
      error: 'Only an authorized family parent can register or replace the primary monitoring tablet.'
    });
  }

  var deviceLock = LockService.getScriptLock();
  if (!deviceLock.tryLock(5000)) {
    return jsonResponse({
      ok: false,
      status: 409,
      error: 'Concurrent monitoring tablet registration in progress. Retry shortly.'
    });
  }

  try {
    var devicesPath = 'families/' + familyId + '/devices';
    var devicesFetch = rtdbGetWithEtag(config, devicesPath);
    var devices = cloneObject(devicesFetch.data || {});
    var targetExisting = devices[deviceId];

    // Preserve ownerUid immutability across updates/transfers
    if (targetExisting && targetExisting.ownerUid && targetExisting.ownerUid !== user.uid) {
      return jsonResponse({
        ok: false,
        status: 403,
        error: 'Cannot reassign device ownership belonging to another user.'
      });
    }

    var activeMonitors = [];
    Object.keys(devices).forEach(function (id) {
      var dev = devices[id];
      if (dev && dev.deviceRole === 'monitor_tablet' && dev.active === true && id !== deviceId) {
        activeMonitors.push(dev);
      }
    });

    if (activeMonitors.length > 0 && !replaceExisting) {
      return jsonResponse({
        ok: false,
        status: 409,
        error: 'An active monitoring tablet (' + activeMonitors[0].deviceName + ') is already registered. Enable Replace Existing Tablet to transfer.'
      });
    }

    // Atomically deactivate prior monitor_tablet(s) and register this monitor_tablet in a single ETag CAS write
    var nowMs = Date.now();
    var nextDevices = cloneObject(devices);
    for (var i = 0; i < activeMonitors.length; i++) {
      var existingMonitor = activeMonitors[i];
      if (nextDevices[existingMonitor.deviceId]) {
        nextDevices[existingMonitor.deviceId].active = false;
      }
    }
    nextDevices[deviceId] = {
      deviceId: deviceId,
      ownerUid: targetExisting && targetExisting.ownerUid ? targetExisting.ownerUid : user.uid,
      deviceName: deviceName,
      deviceRole: 'monitor_tablet',
      registeredAt: targetExisting && targetExisting.registeredAt ? targetExisting.registeredAt : nowMs,
      active: true
    };

    var atomicCasOk = rtdbPutIfMatch(config, devicesPath, nextDevices, devicesFetch.etag);
    if (!atomicCasOk) {
      return jsonResponse({
        ok: false,
        status: 409,
        error: 'Concurrent monitoring tablet registration detected. Retry registering this device.'
      });
    }

    return jsonResponse({
      ok: true,
      status: 200,
      familyId: familyId,
      deviceId: deviceId,
      active: true
    });
  } finally {
    deviceLock.releaseLock();
  }
}

// ---------------------------------------------------------------------------
// Firebase Identity Toolkit + JWT Claim Check + FCM HTTP v1 + RTDB Helpers
// ---------------------------------------------------------------------------

function decodeJwtPayload(idToken) {
  try {
    var parts = String(idToken).split('.');
    if (parts.length !== 3 || !parts[1]) return null;
    var bytes = Utilities.base64DecodeWebSafe(parts[1]);
    var jsonStr = Utilities.newBlob(bytes).getDataAsString('UTF-8');
    return JSON.parse(jsonStr);
  } catch (err) {
    return null;
  }
}

function verifyFirebaseIdToken(idToken, config) {
  var jwtPayload = decodeJwtPayload(idToken);
  if (!jwtPayload) {
    return null;
  }
  var expectedIssuer = 'https://securetoken.google.com/' + config.projectId;
  if (jwtPayload.aud !== config.projectId || jwtPayload.iss !== expectedIssuer) {
    return null;
  }
  if (!jwtPayload.sub || Number(jwtPayload.exp || 0) * 1000 <= Date.now()) {
    return null;
  }

  var url = 'https://identitytoolkit.googleapis.com/v1/accounts:lookup?key=' + encodeURIComponent(config.webApiKey);
  var response = UrlFetchApp.fetch(url, {
    method: 'post',
    contentType: 'application/json',
    payload: JSON.stringify({ idToken: idToken }),
    muteHttpExceptions: true
  });
  if (response.getResponseCode() !== 200) {
    return null;
  }
  var parsed = JSON.parse(response.getContentText());
  if (!parsed || !parsed.users || parsed.users.length === 0) {
    return null;
  }
  var u = parsed.users[0];
  if (u.disabled === true || !u.localId || String(u.localId) !== String(jwtPayload.sub)) {
    return null;
  }
  return {
    uid: String(u.localId),
    email: u.email ? String(u.email) : '',
    displayName: u.displayName ? String(u.displayName) : ''
  };
}

function sendFcmHttpV1WithRetry(projectId, token, dataPayload, beforeRetryFn) {
  var endpoint = 'https://fcm.googleapis.com/v1/projects/' + encodeURIComponent(projectId) + '/messages:send';
  var oauthToken = ScriptApp.getOAuthToken();
  var payload = {
    message: {
      token: token,
      data: dataPayload,
      android: {
        priority: 'HIGH',
        ttl: '3600s'
      }
    }
  };

  var lastHttpCode = 0;
  var lastErrorText = '';

  for (var attempt = 0; attempt < 3; attempt++) {
    if (attempt > 0) {
      var backoffMs = 250 * Math.pow(2, attempt - 1);
      Utilities.sleep(backoffMs);
      if (typeof beforeRetryFn === 'function' && beforeRetryFn() === false) {
        return {
          ok: false,
          abortedClaimLost: true,
          shouldPruneToken: false,
          httpCode: lastHttpCode || 409,
          attemptsUsed: attempt,
          errorMessage: 'FCM delivery aborted because IN_PROGRESS claim was reclaimed.'
        };
      }
    }
    var resp;
    try {
      resp = UrlFetchApp.fetch(endpoint, {
        method: 'post',
        contentType: 'application/json',
        headers: { Authorization: 'Bearer ' + oauthToken },
        payload: JSON.stringify(payload),
        muteHttpExceptions: true
      });
    } catch (netErr) {
      lastHttpCode = 503;
      lastErrorText = netErr && netErr.message ? String(netErr.message) : 'Network failure calling FCM.';
      continue;
    }

    var code = resp.getResponseCode();
    lastHttpCode = code;
    if (code >= 200 && code < 300) {
      return { ok: true, shouldPruneToken: false, httpCode: code, attemptsUsed: attempt + 1, errorMessage: '' };
    }

    var text = resp.getContentText() || '';
    lastErrorText = text;
    if (code === 404 ||
      text.indexOf('UNREGISTERED') !== -1 ||
      text.indexOf('INVALID_ARGUMENT') !== -1 ||
      text.indexOf('SENDER_ID_MISMATCH') !== -1) {
      return {
        ok: false,
        shouldPruneToken: true,
        httpCode: code,
        attemptsUsed: attempt + 1,
        errorMessage: 'Invalid/unregistered FCM token (' + code + ').'
      };
    }
    if (code === 401 || code === 403) {
      // Relay OAuth or project permission error: do NOT prune the user's device token
      return {
        ok: false,
        shouldPruneToken: false,
        httpCode: code,
        attemptsUsed: attempt + 1,
        errorMessage: 'FCM relay authorization error (' + code + ').'
      };
    }
    if (code !== 429 && code < 500) {
      return {
        ok: false,
        shouldPruneToken: false,
        httpCode: code,
        attemptsUsed: attempt + 1,
        errorMessage: 'FCM rejected message (' + code + ').'
      };
    }
  }
  return {
    ok: false,
    shouldPruneToken: false,
    httpCode: lastHttpCode || 503,
    attemptsUsed: 3,
    errorMessage: sanitizeString(lastErrorText, 120) || 'FCM transient failure after retries.'
  };
}

function rtdbGet(config, path) {
  return rtdbGetWithEtag(config, path).data;
}

function rtdbGetWithEtag(config, path) {
  var url = config.dbUrl + '/' + path + '.json';
  var resp = UrlFetchApp.fetch(url, {
    method: 'get',
    headers: {
      Authorization: 'Bearer ' + ScriptApp.getOAuthToken(),
      'X-Firebase-ETag': 'true'
    },
    muteHttpExceptions: true
  });
  if (resp.getResponseCode() !== 200) {
    return { data: null, etag: null };
  }
  var headers = resp.getAllHeaders();
  var etag = headers.ETag || headers.etag || null;
  var text = resp.getContentText();
  if (!text || text === 'null') {
    return { data: null, etag: etag };
  }
  return { data: JSON.parse(text), etag: etag };
}

function rtdbPut(config, path, value) {
  var url = config.dbUrl + '/' + path + '.json';
  var resp = UrlFetchApp.fetch(url, {
    method: 'put',
    contentType: 'application/json',
    headers: { Authorization: 'Bearer ' + ScriptApp.getOAuthToken() },
    payload: JSON.stringify(value),
    muteHttpExceptions: true
  });
  return resp.getResponseCode() >= 200 && resp.getResponseCode() < 300;
}

function rtdbPutIfMatch(config, path, value, etag) {
  return rtdbPutIfMatchWithEtag(config, path, value, etag).ok;
}

function rtdbPutIfMatchWithEtag(config, path, value, etag) {
  var url = config.dbUrl + '/' + path + '.json';
  var headers = {
    Authorization: 'Bearer ' + ScriptApp.getOAuthToken(),
    'X-Firebase-ETag': 'true'
  };
  if (etag) {
    headers['if-match'] = etag;
  }
  var resp = UrlFetchApp.fetch(url, {
    method: 'put',
    contentType: 'application/json',
    headers: headers,
    payload: JSON.stringify(value),
    muteHttpExceptions: true
  });
  var code = resp.getResponseCode();
  var respHeaders = resp.getAllHeaders ? resp.getAllHeaders() : {};
  var nextEtag = respHeaders.ETag || respHeaders.etag || null;
  return {
    ok: code >= 200 && code < 300,
    etag: nextEtag
  };
}

function rtdbPatch(config, path, value) {
  var url = config.dbUrl + '/' + path + '.json';
  var resp = UrlFetchApp.fetch(url, {
    method: 'patch',
    contentType: 'application/json',
    headers: { Authorization: 'Bearer ' + ScriptApp.getOAuthToken() },
    payload: JSON.stringify(value),
    muteHttpExceptions: true
  });
  return resp.getResponseCode() >= 200 && resp.getResponseCode() < 300;
}

function rtdbDelete(config, path) {
  var url = config.dbUrl + '/' + path + '.json';
  UrlFetchApp.fetch(url, {
    method: 'delete',
    headers: { Authorization: 'Bearer ' + ScriptApp.getOAuthToken() },
    muteHttpExceptions: true
  });
}

// ---------------------------------------------------------------------------
// Validation, Rate Limiting & Crypto Utilities
// ---------------------------------------------------------------------------

function recordFailedInviteAttempt(config, uid, prev, nowMs) {
  var withinWindow = (nowMs - Number(prev.windowStartedAtEpochMs || 0)) <= INVITE_WINDOW_MS;
  var failedCount = withinWindow ? (Number(prev.failedCount || 0) + 1) : 1;
  var windowStart = withinWindow ? Number(prev.windowStartedAtEpochMs || nowMs) : nowMs;
  var lockedUntil = failedCount >= MAX_INVITE_ATTEMPTS ? (nowMs + INVITE_LOCKOUT_MS) : 0;

  rtdbPut(config, 'inviteAttempts/' + uid, {
    failedCount: failedCount,
    windowStartedAtEpochMs: windowStart,
    lockedUntilEpochMs: lockedUntil
  });
}

function canSendFamilyNotificationRateUnlocked(familyId) {
  var props = PropertiesService.getScriptProperties();
  var minuteBucket = Math.floor(Date.now() / 60000);
  var key = 'RATE_' + familyId;
  var raw = props.getProperty(key);
  var parsed = raw ? JSON.parse(raw) : { bucket: minuteBucket, count: 0 };
  if (parsed.bucket !== minuteBucket) {
    parsed = { bucket: minuteBucket, count: 0 };
  }
  return parsed.count < MAX_ALERTS_PER_MINUTE_PER_FAMILY;
}

function consumeFamilyNotificationRateUnlocked(familyId) {
  var props = PropertiesService.getScriptProperties();
  var minuteBucket = Math.floor(Date.now() / 60000);
  var key = 'RATE_' + familyId;
  var raw = props.getProperty(key);
  var parsed = raw ? JSON.parse(raw) : { bucket: minuteBucket, count: 0 };
  if (parsed.bucket !== minuteBucket) {
    parsed = { bucket: minuteBucket, count: 0 };
  }
  parsed.count += 1;
  props.setProperty(key, JSON.stringify(parsed));
}

function allowFamilyNotificationRate(familyId) {
  var lock = LockService.getScriptLock();
  if (!lock.tryLock(2000)) {
    return true;
  }
  try {
    if (!canSendFamilyNotificationRateUnlocked(familyId)) {
      return false;
    }
    consumeFamilyNotificationRateUnlocked(familyId);
    return true;
  } finally {
    lock.releaseLock();
  }
}

function countParents(membersMap) {
  var count = 0;
  Object.keys(membersMap || {}).forEach(function (uid) {
    if (membersMap[uid] && membersMap[uid].role === 'parent') {
      count++;
    }
  });
  return count;
}

function generateInviteCode() {
  var alphabet = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
  var seed = sha256Hex(Utilities.getUuid() + ':' + Date.now() + ':' + Math.random());
  var chars = [];
  for (var i = 0; i < 8; i++) {
    var byteVal = parseInt(seed.substr(i * 2, 2), 16);
    chars.push(alphabet.charAt(byteVal % alphabet.length));
  }
  return 'FLT80-' + chars.slice(0, 4).join('') + '-' + chars.slice(4, 8).join('');
}

function normalizeInviteCode(code) {
  return String(code || '').trim().toUpperCase().replace(/[^A-Z0-9]/g, '');
}

function sha256Hex(text) {
  var digest = Utilities.computeDigest(Utilities.DigestAlgorithm.SHA_256, text, Utilities.Charset.UTF_8);
  return digest.map(function (b) {
    var v = (b < 0 ? b + 256 : b).toString(16);
    return v.length === 1 ? '0' + v : v;
  }).join('');
}

function cloneObject(obj) {
  return JSON.parse(JSON.stringify(obj || {}));
}

function validateKey(value) {
  if (typeof value !== 'string') return '';
  var trimmed = value.trim();
  if (!/^[A-Za-z0-9_-]{3,128}$/.test(trimmed)) return '';
  return trimmed;
}

function sanitizeString(value, maxLen) {
  if (value === null || value === undefined) return '';
  return String(value).replace(/[\u0000-\u001F\u007F]/g, '').trim().slice(0, maxLen);
}

function deriveNameFromEmail(email) {
  if (!email) return 'Parent';
  var at = email.indexOf('@');
  return at > 0 ? email.slice(0, at) : email;
}

function getConfig() {
  var props = PropertiesService.getScriptProperties();
  var dbUrl = (props.getProperty('FIREBASE_DB_URL') || '').replace(/\/+$/, '');
  return {
    projectId: props.getProperty('FIREBASE_PROJECT_ID') || DEFAULT_PROJECT_ID,
    dbUrl: dbUrl,
    webApiKey: props.getProperty('FIREBASE_WEB_API_KEY') || ''
  };
}

function requireConfig() {
  var cfg = getConfig();
  if (!cfg.dbUrl || !cfg.webApiKey) {
    throw new Error('Relay Script Properties FIREBASE_DB_URL and FIREBASE_WEB_API_KEY must be configured.');
  }
  return cfg;
}

function jsonResponse(obj) {
  return ContentService
    .createTextOutput(JSON.stringify(obj))
    .setMimeType(ContentService.MimeType.JSON);
}
