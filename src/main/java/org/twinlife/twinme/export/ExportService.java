/*
 *  Copyright (c) 2023-2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Stephane Carrez (Stephane.Carrez@twin.life)
 *   Fabrice Trescartes (Fabrice.Trescartes@twin.life)
 *   Romain Kolb (romain.kolb@skyrock.com)
 */

package org.twinlife.twinme.export;

import android.app.Service;
import android.content.ContentResolver;
import android.content.Intent;
import android.net.Uri;
import android.os.IBinder;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.documentfile.provider.DocumentFile;

import org.twinlife.twinlife.AssertPoint;
import org.twinlife.twinlife.ErrorCode;
import org.twinlife.twinlife.util.Logger;
import org.twinlife.twinme.NotificationCenter;
import org.twinlife.twinlife.ConversationService.Descriptor;
import org.twinlife.twinlife.JobService;
import org.twinlife.twinme.TwinmeApplication;
import org.twinlife.twinme.TwinmeApplicationImpl;
import org.twinlife.twinme.TwinmeContext;
import org.twinlife.twinme.models.Contact;
import org.twinlife.twinme.models.Group;
import org.twinlife.twinme.models.Space;
import org.twinlife.twinme.services.ServiceAssertPoint;
import org.twinlife.twinme.ui.Intents;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import net.lingala.zip4j.io.outputstream.ZipOutputStream;

/**
 * Export service.
 * <p>
 * The Export Service can run in background due to the possible long execution to produce the ZIP
 * file with exported content.  While it exports and produces the ZIP file, a notification is displayed
 * and the service can run as foreground service (hence with application in background).
 * </p>
 * - ACTION_SCAN prepares the export service to scan the space/group/contact to export,
 * - ACTION_EXPORT triggers the creation of the ZIP file,
 * - ACTION_CANCEL aborts the creation of the ZIP file,
 * - ACTION_STOP informs the service that the ExportActivity has finished.
 * <p>
 * While the service is scanning and exporting, it sends events with:
 * </p>
 * - MESSAGE_EVENT: the event name
 * - MESSAGE_STATE: the ExportState enum corresponding to the state
 * - MESSAGE_STATS: the ExportStats object with the current stats
 */
public class ExportService extends Service implements ExportObserver {
    private static final String LOG_TAG = "ExportService";
    private static final boolean DEBUG = false;

    private static final String EXPORT_ALL_SHORT_NAME = "all";
    private static final String EXPORT_FILE_SHORT_NAME = "file";
    private static final String EXPORT_MEDIA_SHORT_NAME = "media";
    private static final String EXPORT_MESSAGE_SHORT_NAME = "msg";
    private static final String EXPORT_VOICE_SHORT_NAME = "voice";

    /**
     * Actions supported by the service.
     */
    public static final String ACTION_SCAN = "org.twinlife.device.android.twinme.SCAN_EXPORT";
    public static final String ACTION_PREPARE = "org.twinlife.device.android.twinme.PREPARE_EXPORT";
    public static final String ACTION_EXPORT = "org.twinlife.device.android.twinme.RUN_EXPORT";
    public static final String ACTION_CANCEL = "org.twinlife.device.android.twinme.CANCEL_EXPORT";
    public static final String ACTION_STOP = "org.twinlife.device.android.twinme.STOP_EXPORT";

    /**
     * Action parameters.
     */
    public static final String PARAM_EXPORT_URI = "uri";
    public static final String PARAM_SPACE_ID = "spaceId";
    public static final String PARAM_GROUP_ID = "groupId";
    public static final String PARAM_CONTACT_ID = "contactId";
    public static final String PARAM_FILTER_TYPES = "filterTypes";
    // public static final String PARAM_BEFORE_DATE = "beforeDate";

    /**
     * Event message types.
     */
    public static final String MESSAGE_EVENT = "event";
    public static final String MESSAGE_STATE = "state";
    public static final String MESSAGE_PROGRESS = "progress";
    public static final String MESSAGE_ERROR = "error";
    public static final String MESSAGE_STATS = "stats";
    public static final String MESSAGE_EXPORT_NAME = "exportName";
    public static final String MESSAGE_ERROR_CODE = "errorCode";

    // Descriptor types in the order used to build the export file name (same order as the UI list).
    private static final Descriptor.Type[] EXPORT_TYPE_ORDER = new Descriptor.Type[] {
            Descriptor.Type.OBJECT_DESCRIPTOR,
            Descriptor.Type.IMAGE_DESCRIPTOR,
            Descriptor.Type.VIDEO_DESCRIPTOR,
            Descriptor.Type.AUDIO_DESCRIPTOR,
            Descriptor.Type.NAMED_FILE_DESCRIPTOR
    };

    @Nullable
    private NotificationCenter mNotificationCenter;
    private volatile int mNotificationId;
    private JobService.ProcessingLock mProcessingLock;
    // The state below is updated from the main thread (actions), the twinlife thread (state changes)
    // and the export thread (progress).
    @NonNull
    private final Set<Descriptor.Type> mFilterTypes = new HashSet<>();
    @Nullable
    private volatile ExportExecutor mExport;
    @Nullable
    private ZipOutputStream mZipOutputstream;
    @Nullable
    private DocumentFile mZipFile;
    @NonNull
    private volatile ExportState mState = ExportState.EXPORT_READY;
    @NonNull
    private volatile ExportStats mStats = new ExportStats();
    private long mLastMessage;
    private volatile int mLastProgress;
    private final AtomicBoolean mFinished = new AtomicBoolean(false);

    @NonNull
    private String mApplicationName = "Twinme";
    @Nullable
    private volatile String mExportName;
    private volatile long mExportTotalSize;
    private boolean mExportAll;

    @Nullable
    private TwinmeContext mTwinmeContext;

    private volatile long startTime = -1;

    @Override
    public void onCreate() {
        if (DEBUG) {
            Log.d(LOG_TAG, "onCreate");
        }

        startTime = -1;

        mLastMessage = 0;
        mLastProgress = 0;
        mFilterTypes.add(Descriptor.Type.OBJECT_DESCRIPTOR);
        mFilterTypes.add(Descriptor.Type.IMAGE_DESCRIPTOR);
        mFilterTypes.add(Descriptor.Type.VIDEO_DESCRIPTOR);
        mFilterTypes.add(Descriptor.Type.AUDIO_DESCRIPTOR);
        mFilterTypes.add(Descriptor.Type.NAMED_FILE_DESCRIPTOR);

        TwinmeApplication twinmeApplication = TwinmeApplicationImpl.getInstance(this);
        if (twinmeApplication != null) {
            mTwinmeContext = twinmeApplication.getTwinmeContext();
            if (mTwinmeContext != null) {
                mExport = new ExportExecutor(mTwinmeContext, this, false, false);

                mNotificationCenter = mTwinmeContext.getNotificationCenter();
            }
            mApplicationName = twinmeApplication.getApplicationName();
            // Get the power processing lock to tell the system we need the CPU.
            mProcessingLock = twinmeApplication.allocateProcessingLock();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onStartCommand");
        }

        if (intent == null || intent.getAction() == null) {

            return START_NOT_STICKY;
        }

        final String action = intent.getAction();
        switch (action) {
            case ACTION_SCAN:
                onActionScan(intent);
                break;

            case ACTION_PREPARE:
                onActionPrepare(intent);
                break;

            case ACTION_EXPORT:
                onActionExport(intent);
                break;

            case ACTION_CANCEL:
                onActionCancel(intent);
                break;

            case ACTION_STOP:
                onActionStop(intent);
                break;

        }

        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onBind");
        }

        // We don't provide binding, so return null
        return null;
    }

    @Override
    public void onDestroy() {
        if (DEBUG) {
            Log.d(LOG_TAG, "onDestroy");
        }

        final ExportExecutor export = mExport;
        mExport = null;
        if (export != null) {
            export.dispose();
        }

        // If a zip file is still opened, the export was interrupted: close and remove the partial file.
        closeExport(false);

        // Force a cancel of the notification since the service may not be associated with the notification
        // if the service was started while in background and with battery restrictions.
        if (mNotificationId > 0 && mNotificationCenter != null) {
            mNotificationCenter.cancel(mNotificationId);
        }

        if (mProcessingLock != null) {
            mProcessingLock.release();
            mProcessingLock = null;
        }

        super.onDestroy();
    }

    @Override
    public void onTimeout(int startId, int fgsType) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onTimeout: startId=" + startId + " fgsType=" + fgsType);
        }

        if (mTwinmeContext != null) {
            long duration = -1;
            if (startTime != -1) {
                duration = System.currentTimeMillis() - startTime;
            }

            mTwinmeContext.assertion(ServiceAssertPoint.SERVICE_TIMEOUT, AssertPoint.createLength(duration));
            mTwinmeContext.execute(this::abortExport);
        }

        onError(ErrorCode.TIMEOUT_ERROR, "export timeout");
    }

    /**
     * Give information about the exporter progress.
     *
     * @param state the current export state.
     * @param stats the current stats about the export.
     */
    @Override
    public void onProgress(@NonNull ExportState state, @NonNull ExportStats stats) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onProgress state=" + state);
        }

        // Once stopped, dispose() reports a last EXPORT_ERROR that we must ignore.
        if (mFinished.get()) {
            return;
        }

        mStats = stats;
        mState = state;
        if (state == ExportState.EXPORT_DONE) {
            // The ZIP central directory is written by close(): the archive is complete only after
            // the stream is closed, hence close it before reporting the success.
            if (!closeExport(true)) {
                mState = ExportState.EXPORT_ERROR;
                sendMessage(MESSAGE_STATE, ExportState.EXPORT_ERROR, stats);
            } else {
                mLastProgress = 100;
                sendMessage(MESSAGE_STATE, state, stats);
            }
            finish();

        } else if (state == ExportState.EXPORT_ERROR) {
            // The export is aborted (write failure, cancel, dispose): remove the partial archive,
            // report the error and stop the service, otherwise it stays in foreground forever
            // when the activity is gone.
            closeExport(false);
            sendMessage(MESSAGE_STATE, state, stats);
            finish();

        } else if (state == ExportState.EXPORT_WAIT) {
            sendMessage(MESSAGE_STATE, state, stats);

        } else {
            long now = System.currentTimeMillis();

            // Report progress on the notification only when we are exporting and the progress has changed.
            if (state == ExportState.EXPORT_EXPORTING) {
                long exported = getExportSize(stats);
                int progress = (exported >= mExportTotalSize) ? 100 : (int) ((100L * exported) / mExportTotalSize);
                if (mNotificationCenter != null && progress != mLastProgress) {
                    mLastProgress = progress;
                    mNotificationId = mNotificationCenter.startExportService(this, progress);
                }
            }

            // Rate limit 4 messages/second.
            if ((now - mLastMessage) < 250) {
                return;
            }

            mLastMessage = now;
            sendMessage(MESSAGE_PROGRESS, state, stats);
        }
    }

    /**
     * Report an error raised while exporting medias.
     *
     * @param errorCode the error code to report.
     * @param message the error message.
     */
    @Override
    public void onError(@NonNull ErrorCode errorCode, @NonNull String message) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onError errorCode=" + errorCode + " message=" + message);
        }

        if (mExport == null) {
            return;
        }
        Intent intent = new Intent(Intents.INTENT_EXPORT_SERVICE_MESSAGE);
        intent.setPackage(getPackageName());
        intent.putExtra(MESSAGE_ERROR, message);
        intent.putExtra(MESSAGE_ERROR_CODE, errorCode);
        sendBroadcast(intent);
    }

    /**
     * Action to scan the space/group/contact to be exported.
     *
     * @param intent the intent parameters.
     */
    private void onActionScan(@NonNull Intent intent) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onActionScan intent=" + intent);
        }

        if (mExport == null) {
            finish();
            return;
        }

        // If we are not in the good state, do nothing but report the current state.
        // The UI will update accordingly.
        if (mState != ExportState.EXPORT_READY) {

            sendMessage(MESSAGE_STATE, mState, mStats);
            return;
        }

        final UUID spaceId = (UUID)intent.getSerializableExtra(PARAM_SPACE_ID);
        final UUID groupId = (UUID)intent.getSerializableExtra(PARAM_GROUP_ID);
        final UUID contactId = (UUID)intent.getSerializableExtra(PARAM_CONTACT_ID);

        mExportName = null;
        mExportAll = false;
        mExport.setTypeFilter(mFilterTypes.toArray(new Descriptor.Type[0]));
        if (groupId != null) {
            mExport.prepareGroup(groupId);
        } else if (contactId != null) {
            mExport.prepareContact(contactId);
        } else if (spaceId != null) {
            mExport.prepareSpace(spaceId);
        } else {
            mExportAll = true;
            mExport.prepareAll();
        }
    }

    /**
     * Action to prepare the export of space/group/contact by indicating the contents to export
     * and build the final export name.
     *
     * @param intent the intent parameters.
     */
    private void onActionPrepare(@NonNull Intent intent) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onActionPrepare intent=" + intent);
        }

        if (mExport == null || mNotificationCenter == null) {
            finish();
            return;
        }

        // If we are not in the good state, do nothing.
        if (mState != ExportState.EXPORT_WAIT) {

            sendMessage(MESSAGE_STATE, mState, mStats);
            return;
        }

        final String types = intent.getStringExtra(PARAM_FILTER_TYPES);
        if (types != null) {
            mFilterTypes.clear();
            for (String type : types.split(",")) {
                switch (type) {
                    case "message":
                        mFilterTypes.add(Descriptor.Type.OBJECT_DESCRIPTOR);
                        break;

                    case "image":
                        mFilterTypes.add(Descriptor.Type.IMAGE_DESCRIPTOR);
                        break;

                    case "audio":
                        mFilterTypes.add(Descriptor.Type.AUDIO_DESCRIPTOR);
                        break;

                    case "video":
                        mFilterTypes.add(Descriptor.Type.VIDEO_DESCRIPTOR);
                        break;

                    case "file":
                        mFilterTypes.add(Descriptor.Type.NAMED_FILE_DESCRIPTOR);
                        break;

                }
            }
        }
        mExportTotalSize = getExportSize(mStats);

        mExportName = getExportFileName();
        sendMessage(MESSAGE_PROGRESS, mState, mStats);
    }

    /**
     * Action to start the export of space/group/contact previously selected with onActionScan().
     *
     * @param intent the intent parameters.
     */
    private void onActionExport(@NonNull Intent intent) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onActionExport intent=" + intent);
        }

        final ExportExecutor export = mExport;
        if (export == null || mNotificationCenter == null) {
            finish();
            return;
        }

        // If we are not in the good state, do nothing.
        if (mState != ExportState.EXPORT_WAIT) {

            sendMessage(MESSAGE_STATE, mState, mStats);
            return;
        }

        final Uri uri = intent.getParcelableExtra(PARAM_EXPORT_URI);
        if (uri == null) {
            onError(ErrorCode.BAD_REQUEST, "export failed: no destination");
            return;
        }

        // Open the destination first: when it fails (revoked permission, removed folder), we stay
        // in EXPORT_WAIT without a foreground notification and the user can choose another location.
        final ZipOutputStream zipOutputStream;
        final DocumentFile zipFile;
        try {
            final ContentResolver resolver = getContentResolver();
            final OutputStream outputStream = resolver.openOutputStream(uri, "wt");
            if (outputStream == null) {
                onError(ErrorCode.BAD_REQUEST, "export failed: cannot open " + uri);
                return;
            }
            zipOutputStream = new ZipOutputStream(outputStream);
            zipFile = DocumentFile.fromSingleUri(this, uri);
        } catch (SecurityException exception) {
            if (Logger.ERROR) {
                Log.e(LOG_TAG, "Export failed: ", exception);
            }
            onError(ErrorCode.NOT_AUTHORIZED_OPERATION, "export forbidden: " + exception.getMessage());
            return;

        } catch (FileNotFoundException exception) {
            if (Logger.ERROR) {
                Log.e(LOG_TAG, "Export failed: ", exception);
            }
            onError(ErrorCode.FILE_NOT_FOUND, "file not found: " + exception.getMessage());
            return;

        } catch (IOException exception) {
            if (Logger.ERROR) {
                Log.e(LOG_TAG, "Export failed: ", exception);
            }
            onError(ErrorCode.NO_STORAGE_SPACE, "export failed: " + exception.getMessage());
            return;

        } catch (Exception exception) {
            if (Logger.ERROR) {
                Log.e(LOG_TAG, "Export failed: ", exception);
            }
            onError(ErrorCode.LIBRARY_ERROR, "export failed: " + exception.getMessage());
            return;
        }

        synchronized (this) {
            mZipOutputstream = zipOutputStream;
            mZipFile = zipFile;
        }
        startTime = System.currentTimeMillis();
        mLastProgress = 0;
        mNotificationId = mNotificationCenter.startExportService(this, 0);
        export.setTypeFilter(mFilterTypes.toArray(new Descriptor.Type[0]));
        export.runExport(zipOutputStream);
    }

    /**
     * Compute the actual exported size based on filters.
     * Note: messages are ignored.
     *
     * @param stats the stats reported by the ExportExecutor
     * @return the current exported size.
     */
    private long getExportSize(@NonNull ExportStats stats) {
        if (DEBUG) {
            Log.d(LOG_TAG, "getExportSize stats=" + stats);
        }

        long total = 0;

        for (Descriptor.Type type : mFilterTypes) {
            switch (type) {
                case IMAGE_DESCRIPTOR:
                    total += stats.imageSize;
                    break;

                case AUDIO_DESCRIPTOR:
                    total += stats.audioSize;
                    break;

                case VIDEO_DESCRIPTOR:
                    total += stats.videoSize;
                    break;

                case NAMED_FILE_DESCRIPTOR:
                    total += stats.fileSize;
                    break;

                default:
                    break;
            }
        }
        return total;
    }

    /**
     * Action to cancel an export.
     *
     * @param intent the intent parameters.
     */
    private void onActionCancel(@NonNull Intent intent) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onActionCancel intent=" + intent);
        }

        if (mExport == null || mTwinmeContext == null) {
            finish();
            return;
        }

        mTwinmeContext.execute(this::abortExport);
    }

    /**
     * Abort the export: the exporter is disposed (which reports EXPORT_ERROR and makes the export thread
     * stop), the partial ZIP file is closed and removed, and the service is stopped.
     */
    private void abortExport() {
        if (DEBUG) {
            Log.d(LOG_TAG, "abortExport");
        }

        final ExportExecutor export = mExport;
        mExport = null;
        if (export != null) {
            export.dispose();
        }

        // dispose() reports EXPORT_ERROR through onProgress() only while an export is running:
        // make sure the archive is removed and the service stopped in every case.
        closeExport(false);
        if (mState != ExportState.EXPORT_ERROR) {
            mState = ExportState.EXPORT_ERROR;
            sendMessage(MESSAGE_STATE, mState, mStats);
        }
        finish();
    }

    /**
     * Close the ZIP output stream.  When the export did not succeed, the partial archive is removed.
     *
     * @param success true when the export completed successfully.
     * @return true if the archive was closed successfully or was already closed.
     */
    private boolean closeExport(boolean success) {
        if (DEBUG) {
            Log.d(LOG_TAG, "closeExport success=" + success);
        }

        boolean result = true;
        final ZipOutputStream outputStream;
        final DocumentFile zipFile;
        synchronized (this) {
            outputStream = mZipOutputstream;
            mZipOutputstream = null;

            zipFile = mZipFile;
            mZipFile = null;
        }
        if (outputStream != null) {
            try {
                outputStream.close();

            } catch (IOException exception) {
                if (Logger.ERROR) {
                    Logger.error(LOG_TAG, "Export close error", exception);
                }
                if (success) {
                    onError(ErrorCode.NO_STORAGE_SPACE, "Close error: " + exception.getMessage());
                }
                result = false;
            } catch (Exception exception) {
                if (Logger.ERROR) {
                    Log.e(LOG_TAG, "Could not close the ZIP file", exception);
                }
                if (success) {
                    onError(ErrorCode.NO_STORAGE_SPACE, "Close error: " + exception.getMessage());
                }
                result = false;
            }
        }
        if (zipFile != null) {
            if (!success || !result) {
                try {
                    zipFile.delete();
                } catch (Exception exception) {
                    if (Logger.ERROR) {
                        Log.e(LOG_TAG, "Could not remove the ZIP file", exception);
                    }
                }
            }
        }
        return result;
    }

    /**
     * Action to stop the service (unless an export is in progress).
     *
     * @param intent intent the intent parameters.
     */
    private void onActionStop(@NonNull Intent intent) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onActionExport intent=" + intent);
        }

        // If we are exporting, don't stop.
        if (mState != ExportState.EXPORT_EXPORTING) {
            finish();
        }
    }

    /**
     * Broadcast a message about the current export.
     *
     * @param event the event type.
     * @param state the current state.
     * @param stats the current stats.
     */
    private void sendMessage(@NonNull String event, @NonNull ExportState state, @NonNull ExportStats stats) {
        if (DEBUG) {
            Log.d(LOG_TAG, "sendMessage: event=" + event);
        }

        mState = state;
        Intent intent = new Intent(Intents.INTENT_EXPORT_SERVICE_MESSAGE);
        intent.setPackage(getPackageName());
        intent.putExtra(MESSAGE_EVENT, event);
        intent.putExtra(MESSAGE_STATE, state);
        intent.putExtra(MESSAGE_STATS, stats);
        if (mExportName != null) {
            intent.putExtra(MESSAGE_EXPORT_NAME, mExportName);
        }
        if (state == ExportState.EXPORT_EXPORTING || state == ExportState.EXPORT_DONE) {
            intent.putExtra(MESSAGE_PROGRESS, mLastProgress);
        }
        sendBroadcast(intent);
    }

    @NonNull
    private String getExportFileName() {
        if (DEBUG) {
            Log.d(LOG_TAG, "getExportFileName");
        }

        final StringBuilder builder = new StringBuilder();
        final String prefixFileName;
        final ExportExecutor export = mExport;
        if (export != null && !mExportAll) {
            final Space space = export.getSpace();
            final Contact contact = export.getContact();
            final Group group = export.getGroup();
            if (space != null) {
                prefixFileName = ExportExecutor.exportName(space.getSpaceSettings().getName());
            } else if (contact != null && contact.getName() != null) {
                prefixFileName = ExportExecutor.exportName(contact.getName());
            } else if (group != null && group.getName() != null) {
                prefixFileName = ExportExecutor.exportName(group.getName());
            } else {
                prefixFileName = mApplicationName;
            }
        } else {
            prefixFileName = mApplicationName;
        }

        builder.append(prefixFileName);
        builder.append("-");

        if (mFilterTypes.size() == EXPORT_TYPE_ORDER.length) {
            builder.append(EXPORT_ALL_SHORT_NAME);
            builder.append("-");
        } else {
            // Use a fixed order and remember the short names already used: image and video share
            // the same short name and the contact or space name may itself contain a short name.
            final Set<String> usedShortNames = new HashSet<>();
            for (Descriptor.Type type : EXPORT_TYPE_ORDER) {
                if (!mFilterTypes.contains(type)) {
                    continue;
                }
                String shortTypeName = getContentTypeShortName(type);
                if (!shortTypeName.isEmpty() && usedShortNames.add(shortTypeName)) {
                    builder.append(shortTypeName);
                    builder.append("-");
                }
            }
        }

        // Note YY is not supported old Android, use ISO format.  Use Locale.US to always get ASCII digits.
        SimpleDateFormat simpleDateFormat = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        builder.append(simpleDateFormat.format(new Date()));
        builder.append(".zip");

        return builder.toString();
    }

    @NonNull
    private String getContentTypeShortName(@NonNull Descriptor.Type type) {
        if (DEBUG) {
            Log.d(LOG_TAG, "getContentTypeShortName type=" + type);
        }

        switch (type) {
            case OBJECT_DESCRIPTOR:
                return EXPORT_MESSAGE_SHORT_NAME;

            case IMAGE_DESCRIPTOR:
            case VIDEO_DESCRIPTOR:
                return EXPORT_MEDIA_SHORT_NAME;

            case NAMED_FILE_DESCRIPTOR:
                return EXPORT_FILE_SHORT_NAME;

            case AUDIO_DESCRIPTOR:
                return EXPORT_VOICE_SHORT_NAME;

            default:
                return "";
        }
    }

    /**
     * Finish and stop the service.
     */
    private void finish() {
        if (DEBUG) {
            Log.d(LOG_TAG, "finish");
        }

        // finish() can be reached several times (error reported by the export thread and by dispose()).
        if (!mFinished.compareAndSet(false, true)) {
            return;
        }

        stopForeground(true);

        // Force a cancel of the notification since the service may not be associated with the notification
        // if the service was started while in background and with battery restrictions.
        if (mNotificationId > 0 && mNotificationCenter != null) {
            mNotificationCenter.cancel(mNotificationId);
        }
        stopSelf();
    }
}
