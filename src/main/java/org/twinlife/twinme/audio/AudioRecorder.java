/*
 *  Copyright (c) 2025-2026 twinlife SA.
 *  SPDX-License-Identifier: AGPL-3.0-only
 *
 *  Contributors:
 *   Romain Kolb (romain.kolb@skyrock.com)
 */

package org.twinlife.twinme.audio;

import android.app.ActivityManager;
import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.GuardedBy;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.annotation.UiThread;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.transformer.Composition;
import androidx.media3.transformer.EditedMediaItem;
import androidx.media3.transformer.EditedMediaItemSequence;
import androidx.media3.transformer.ExportException;
import androidx.media3.transformer.ExportResult;
import androidx.media3.transformer.TransformationRequest;
import androidx.media3.transformer.Transformer;

import org.twinlife.twinlife.AssertPoint;
import org.twinlife.twinlife.util.Utils;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class AudioRecorder {
    private static final boolean DEBUG = false;
    private static final String LOG_TAG = "AudioRecorder";

    private static final int TIMER_REFRESH_RATE = 100; //ms

    public enum ErrorCode {
        MEDIA_RECORDER_ERROR,
        TRANSFORMER_ERROR,
        EMPTY_FILE,
        NO_STORAGE_SPACE,
        IO_ERROR,
        MEDIA_PLAYER_ERROR,
        // MediaRecorder.start() failed after a successful prepare(): for audio-only recording, start() creates
        // the audio input and the encoder (no input device, encoder setup error) then starts the capture
        // (microphone busy, phone call in progress, permission denied).
        MEDIA_RECORDER_START_ERROR,
        // MediaRecorder.start() refused (IllegalStateException) while a phone call or another recording
        // holds the microphone: expected, not reported as an assertion.
        MICROPHONE_BUSY;

        private static final Map<org.twinlife.twinlife.ErrorCode, ErrorCode> ERROR_CODES_MAPPING = Map.of(
                org.twinlife.twinlife.ErrorCode.NO_STORAGE_SPACE, ErrorCode.NO_STORAGE_SPACE,
                org.twinlife.twinlife.ErrorCode.FILE_NOT_FOUND, ErrorCode.EMPTY_FILE,
                org.twinlife.twinlife.ErrorCode.NO_PERMISSION, ErrorCode.IO_ERROR);

        public static ErrorCode fromBaseServiceErrorCode(@NonNull org.twinlife.twinlife.ErrorCode errorCode) {
            ErrorCode mapping = ERROR_CODES_MAPPING.get(errorCode);
            return mapping != null ? mapping : ErrorCode.IO_ERROR;
        }
    }

    public interface AudioRecorderListener {
        void onRecordingStarted();

        void onRecordingStopped();

        void onPlaybackStopped();

        /**
         * @param values the assertion values (error code, exception class, segment count and length,
         *               MediaRecorder what/extra codes) to report with the exception.
         */
        void onRecordingError(@NonNull ErrorCode errorCode, @NonNull AssertPoint.Values values, @Nullable Exception exception);

        void onTimerUpdated(long duration, int amplitude);

        /**
         * Called if the recording is made up of several segments that need to be merged.
         * If there is a single segment, onRecordingReady() will be called instantly.
         */
        void onRecordingProcessing();

        void onRecordingReady(@Nullable File recording);
    }

    @OptIn(markerClass = UnstableApi.class)
    private class TransformerListener implements Transformer.Listener {
        @Override
        public void onCompleted(@NonNull Composition composition, @NonNull ExportResult exportResult) {
            if (DEBUG) {
                Log.d(LOG_TAG, "onCompleted: composition=" + composition + " exportResult=" + exportResult);
            }

            mMainThreadHandler.post(() -> mListener.onRecordingReady(mOutput));
        }

        @Override
        public void onError(@NonNull Composition composition, @NonNull ExportResult exportResult, @NonNull ExportException exportException) {
            if (DEBUG) {
                Log.d(LOG_TAG, "onError: composition=" + composition + " exportResult=" + exportResult + " exportException=" + exportException);
            }

            if (!mExecutor.isShutdown()) {
                mExecutor.execute(() -> handleError(ErrorCode.TRANSFORMER_ERROR, exportException));
            }
            release();
        }

        @Override
        public void onFallbackApplied(@NonNull Composition composition, @NonNull TransformationRequest originalTransformationRequest, @NonNull TransformationRequest fallbackTransformationRequest) {
            if (DEBUG) {
                Log.d(LOG_TAG, "onFallbackApplied: composition=" + composition + " originalTransformationRequest=" + originalTransformationRequest + " fallbackTransformationRequest=" + fallbackTransformationRequest);
            }

            // This shouldn't happen?
        }
    }

    private class Player {
        @NonNull
        private final ExoPlayer exoPlayer = createExoPlayer(mContext);
        private long playPosition = 0;

        @NonNull
        private final ExoPlayer.Listener exoPlayerListener = new ExoPlayer.Listener() {
            @Override
            public void onPlaybackStateChanged(int playbackState) {
                if (DEBUG) {
                    Log.d(LOG_TAG, "onPlaybackStateChanged: playbackState=" + playbackState);
                }

                if (playbackState == androidx.media3.common.Player.STATE_ENDED) {
                    Log.i(LOG_TAG, "All segments finished playing.");
                    mMainThreadHandler.post(mListener::onPlaybackStopped);
                } else if (playbackState == androidx.media3.common.Player.STATE_BUFFERING) {
                    Log.d(LOG_TAG, "Playback buffering...");
                } else if (playbackState == androidx.media3.common.Player.STATE_READY) {
                    Log.d(LOG_TAG, "Playback ready.");
                }
            }

            @Override
            public void onPlayerError(@NonNull androidx.media3.common.PlaybackException error) {
                Log.e(LOG_TAG, "ExoPlayer error during playback", error);
                if (!mExecutor.isShutdown()) {
                    mExecutor.execute(() -> handleError(ErrorCode.MEDIA_PLAYER_ERROR, error));
                }
                stopPlayback();
            }
        };

        @UiThread
        private void startPlayback() {
            if (DEBUG) {
                Log.d(LOG_TAG, "startPlayback");
            }

            boolean isRecording;
            boolean isPlaying;
            List<File> segments;

            synchronized (AudioRecorder.this) {
                isRecording = mIsRecording;
                isPlaying = exoPlayer.isPlaying();
                segments = getAudioSegments();
            }

            if (isRecording) {
                if (DEBUG) {
                    Log.d(LOG_TAG, "Cannot start playback while recording is active.");
                }
                mListener.onPlaybackStopped();
                return;
            }

            if (segments.isEmpty()) {
                if (DEBUG) {
                    Log.d(LOG_TAG, "No audio segments to play.");
                }
                mListener.onPlaybackStopped();
                return;
            }

            if (isPlaying) {
                if (DEBUG) {
                    Log.d(LOG_TAG, "Playback is already in progress.");
                }
                return;
            }

            List<MediaItem> mediaItems = new ArrayList<>();
            for (File segmentFile : segments) {
                if (segmentFile.exists()) {
                    mediaItems.add(MediaItem.fromUri(Uri.fromFile(segmentFile)));
                }
            }

            if (mediaItems.isEmpty()) {
                if (DEBUG) {
                    Log.d(LOG_TAG, "No audio segments found to play.");
                }
                stopPlayback();
                return;
            }

            exoPlayer.addListener(exoPlayerListener);

            exoPlayer.setMediaItems(mediaItems);
            exoPlayer.prepare();
            exoPlayer.play();

            playPosition = 0;
            mMainThreadHandler.postDelayed(this::updatePlayPosition, TIMER_REFRESH_RATE);
        }

        @UiThread
        private void updatePlayPosition() {
            if (!exoPlayer.isPlaying()) {
                return;
            }

            playPosition += TIMER_REFRESH_RATE;
            mMainThreadHandler.postDelayed(this::updatePlayPosition, TIMER_REFRESH_RATE);
        }

        @UiThread
        private void pausePlayback() {
            if (DEBUG) {
                Log.d(LOG_TAG, "pausePlayback");
            }

            synchronized (AudioRecorder.this) {
                exoPlayer.setPlayWhenReady(!exoPlayer.isPlaying());
            }
        }

        @UiThread
        private void stopPlayback() {
            if (DEBUG) {
                Log.d(LOG_TAG, "internalStopPlayback");
            }

            synchronized (AudioRecorder.this) {
                exoPlayer.stop();
            }
            mListener.onPlaybackStopped();
        }

        private void release() {

            mMainThreadHandler.post(exoPlayer::release);
        }
    }

    @NonNull
    private final Context mContext;
    @NonNull
    private final AudioRecorderListener mListener;
    @NonNull
    private final List<File> mAudioSegments = new ArrayList<>();
    @NonNull
    private final ExecutorService mExecutor = Executors.newSingleThreadExecutor(r -> new Thread(r, "AudioRecorder"));

    @Nullable
    private MediaRecorder mRecorder;
    private int mSegmentId = 0;
    private boolean mIsRecording = false;
    @GuardedBy("this")
    private boolean mReleased = false;
    private long mRecordingTotalTime = 0;

    @Nullable
    private Player mPlayer = null;

    @NonNull
    private final Handler mMainThreadHandler = new Handler(Looper.getMainLooper());

    @Nullable
    private File mOutput;

    public AudioRecorder(@NonNull Context context, @NonNull AudioRecorderListener listener) {
        mContext = context;
        mListener = listener;
    }

    public void start() {
        // Be careful that even for start(), the executor could have been shutdown.
        if (!mExecutor.isShutdown()) {
            mExecutor.execute(this::internalStart);
        }
    }

    public void stop() {
        if (!mExecutor.isShutdown()) {
            mExecutor.execute(this::internalStop);
        }
    }

    @UiThread
    public synchronized void startPlayback() {
        if (mPlayer == null) {
            mPlayer = new Player();
        }

        mPlayer.startPlayback();
    }

    @UiThread
    public synchronized void pausePlayback() {
        if (mPlayer != null) {
            mPlayer.pausePlayback();
        }
    }

    @UiThread
    public synchronized void stopPlayback() {
        if (mPlayer != null) {
            mPlayer.stopPlayback();
        }
    }

    public void release() {
        if (DEBUG) {
            Log.d(LOG_TAG, "release");
        }
        synchronized (this) {
            if (mReleased) {
                // Release already called
                return;
            }
            mReleased = true;
        }

        mExecutor.execute(() -> {
            internalRelease();
            cleanSegments();
        });
        mExecutor.shutdown();
    }

    public synchronized void getRecording() {
        if (mPlayer != null) {
            mPlayer.stopPlayback();
        }
        if (!mExecutor.isShutdown()) {
            mExecutor.execute(this::internalGetRecording);
        }
    }

    public synchronized long getDuration() {
        return mRecordingTotalTime;
    }

    public synchronized boolean isRecording() {
        return mIsRecording;
    }

    public synchronized long getPlayPosition() {
        return mPlayer == null ? 0 : mPlayer.playPosition;
    }


    private void internalStart() {
        if (DEBUG) {
            Log.d(LOG_TAG, "internalStart");
        }

        synchronized (this) {
            if (mReleased || mIsRecording) {
                if (DEBUG) {
                    Log.d(LOG_TAG, "already recording or released");
                }
                return;
            }
        }

        // The MediaRecorder setup is a series of binder calls to mediaserver: keep the lock released
        // so that the main thread is never blocked on it (ANR), and publish the recorder only once started.
        //noinspection deprecation
        MediaRecorder recorder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ?
                new MediaRecorder(mContext) :
                new MediaRecorder();

        File audioSegment = null;
        boolean prepared = false;
        try {
            audioSegment = File.createTempFile("segmentId" + mSegmentId, ".mp4", mContext.getCacheDir());
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                recorder.setPrivacySensitive(true);
            }
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            recorder.setOutputFile(audioSegment.getPath());
            recorder.setAudioSamplingRate(44100);
            recorder.setAudioEncodingBitRate(32000);
            recorder.setAudioChannels(1);
            recorder.setOnErrorListener(this::onMediaRecorderError);
            recorder.prepare();
            prepared = true;
            recorder.start();

        } catch (Exception exception) {

            releaseRecorder(recorder);
            deleteSegment(audioSegment);

            if (prepared) {
                handleStartError(exception);
            } else {
                handleError(ErrorCode.MEDIA_RECORDER_ERROR, exception);
            }

            release();

            return;
        }

        boolean released;
        synchronized (this) {
            released = mReleased;
            if (!released) {
                mRecorder = recorder;
                mIsRecording = true;
            }
        }

        if (released) {
            // release() was called while the recorder was being set up.
            releaseRecorder(recorder);
            deleteSegment(audioSegment);
            return;
        }

        mSegmentId++;
        addAudioSegment(audioSegment);
        mMainThreadHandler.postDelayed(this::updateTimer, TIMER_REFRESH_RATE);

        mMainThreadHandler.post(mListener::onRecordingStarted);
    }

    private void internalStop() {
        if (DEBUG) {
            Log.d(LOG_TAG, "internalStop");
        }

        MediaRecorder recorder;
        synchronized (this) {
            if (mReleased || !mIsRecording || mRecorder == null) {
                if (DEBUG) {
                    Log.d(LOG_TAG, "not recording");
                }
                return;
            }

            // Detach the recorder under the lock, stop and release it outside: stop() and reset() are
            // blocking binder calls and must not be made while holding the lock (main thread ANR).
            recorder = mRecorder;
            mRecorder = null;
            mIsRecording = false;
        }

        boolean stopped;
        try {
            recorder.stop();
            stopped = true;
        } catch (RuntimeException exception) {
            // stop() throws when no valid audio frame was encoded yet (recording shorter than a few
            // hundred ms) or when the recorder entered the error state (reported by onMediaRecorderError).
            // In both cases the current segment is unusable: drop it and keep the previous segments.
            Log.e(LOG_TAG, "stop failed, dropping last segment", exception);
            stopped = false;
        }
        releaseRecorder(recorder);
        internalRelease();

        if (!stopped) {
            dropLastSegment();
        }

        mMainThreadHandler.post(mListener::onRecordingStopped);
    }

    private void internalGetRecording() {
        if (DEBUG) {
            Log.d(LOG_TAG, "internalGetRecording");
        }

        synchronized (this) {
            if (mReleased) {
                // A recorder error was already reported to the listener.
                return;
            }
        }

        internalStop();

        List<File> audioSegments = getAudioSegments();

        if (audioSegments.isEmpty()) {
            handleError(ErrorCode.EMPTY_FILE, new Exception("No audio segments"));
            mMainThreadHandler.post(() -> mListener.onRecordingReady(null));
            return;
        }

        if (audioSegments.size() == 1) {
            File segment = audioSegments.get(0);

            if (!segment.exists() || segment.length() == 0) {
                handleError(ErrorCode.EMPTY_FILE, new Exception("Lone segment is empty"));
                mMainThreadHandler.post(() -> mListener.onRecordingReady(null));
                return;
            }

            File output;

            try {
                output = File.createTempFile("rec", ".mp4", mContext.getCacheDir());
                mOutput = output;
                if (!segment.renameTo(output)) {
                    org.twinlife.twinlife.ErrorCode errorCode = Utils.copyFile(segment, output);
                    if (errorCode != org.twinlife.twinlife.ErrorCode.SUCCESS) {
                        handleError(ErrorCode.fromBaseServiceErrorCode(errorCode), new Exception("Utils.copyFile() failed"));
                        mMainThreadHandler.post(() -> mListener.onRecordingReady(null));
                        return;
                    }
                }
                cleanSegments();
            } catch (Exception e) {
                handleError(ErrorCode.IO_ERROR, e);
                mMainThreadHandler.post(() -> mListener.onRecordingReady(null));
                return;
            }
            mMainThreadHandler.post(() -> mListener.onRecordingReady(output));
            return;
        }

        mMainThreadHandler.post(mListener::onRecordingProcessing);

        concatenateSegments();
    }

    @OptIn(markerClass = UnstableApi.class)
    private void concatenateSegments() {
        List<File> segments = getAudioSegments();
        if (DEBUG) {
            Log.d(LOG_TAG, "concatenateSegments, " + segments.size() + " segments");
        }

        EditedMediaItemSequence.Builder builder = new EditedMediaItemSequence.Builder(Collections.singleton(C.TRACK_TYPE_AUDIO));

        for (File segment : segments) {
            builder.addItem(new EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(segment))).build());
        }

        EditedMediaItemSequence sequence = builder.build();

        Composition composition = new Composition.Builder(sequence).setTransmuxAudio(true).build();

        Transformer transformer = new Transformer.Builder(mContext)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(new TransformerListener())
                .build();

        File output;
        try {
            output = File.createTempFile("rec", ".mp4", mContext.getCacheDir());
            mOutput = output;
        } catch (IOException exception) {
            handleError(ErrorCode.IO_ERROR, exception);
            return;
        }

        // Transformer MUST be called on the main thread.
        mMainThreadHandler.post(() -> transformer.start(composition, output.getPath()));
    }

    @UiThread
    private void updateTimer() {
        if (DEBUG) {
            Log.d(LOG_TAG, "updateTimer");
        }

        MediaRecorder recorder;
        long recordingTotalTime;
        synchronized (this) {
            if (!mIsRecording || mRecorder == null) {
                return;
            }

            mRecordingTotalTime += TIMER_REFRESH_RATE;

            recorder = mRecorder;
            recordingTotalTime = mRecordingTotalTime;
        }

        int maxAmplitude = -1;
        try {
            // On some devices getMaxAmplitude() throws an IllegalStateException.
            // This should only happen if the
            maxAmplitude = recorder.getMaxAmplitude();
        } catch (Exception e) {
            Log.e(LOG_TAG, "getMaxAmplitude failed", e);
        }

        if (maxAmplitude >= 0) {
            mListener.onTimerUpdated(recordingTotalTime, maxAmplitude);
        }
        mMainThreadHandler.postDelayed(this::updateTimer, TIMER_REFRESH_RATE);
    }

    private void internalRelease() {
        if (DEBUG) {
            Log.d(LOG_TAG, "internalRelease");
        }

        MediaRecorder recorder;
        Player player;
        synchronized (this) {
            recorder = mRecorder;
            mRecorder = null;
            mIsRecording = false;
            player = mPlayer;
            mPlayer = null;
        }

        releaseRecorder(recorder);

        if (player != null) {
            player.release();
        }
    }

    /**
     * Reset and release a recorder that is no longer reachable through mRecorder.
     * Must be called without holding the lock: reset() and release() are blocking binder calls.
     */
    private void releaseRecorder(@Nullable MediaRecorder recorder) {
        if (recorder == null) {
            return;
        }

        try {
            recorder.reset();
        } catch (Exception e) {
            // Reset can fail if the recorder is in an error state.
            Log.e(LOG_TAG, "reset failed", e);
        }
        recorder.release();
    }

    private void deleteSegment(@Nullable File audioSegment) {
        if (audioSegment != null && !audioSegment.delete()) {
            if (DEBUG) {
                Log.d(LOG_TAG, "Failed to delete segment: " + audioSegment.getPath());
            }
        }
    }

    /**
     * Operate the audio decoder in synchronous mode: in asynchronous mode media3 quits the codec
     * callback thread before releasing the codec, and pending codec events are then posted to a
     * dead thread (logged as IllegalStateException warnings on each release()).
     */
    @OptIn(markerClass = UnstableApi.class)
    @NonNull
    private ExoPlayer createExoPlayer(@NonNull Context context) {
        return new ExoPlayer.Builder(context,
                new DefaultRenderersFactory(context).forceDisableMediaCodecAsynchronousQueueing()).build();
    }

    private void addAudioSegment(@NonNull File audioSegment) {
        if (DEBUG) {
            Log.d(LOG_TAG, "addAudioSegment: audioSegment=" + audioSegment);
        }

        synchronized (mAudioSegments) {
            mAudioSegments.add(audioSegment);
        }
    }

    private void dropLastSegment() {
        if (DEBUG) {
            Log.d(LOG_TAG, "dropLastSegment");
        }

        File segment;
        synchronized (mAudioSegments) {
            if (mAudioSegments.isEmpty()) {
                return;
            }
            segment = mAudioSegments.remove(mAudioSegments.size() - 1);
        }

        if (segment.exists() && !segment.delete()) {
            if (DEBUG) {
                Log.d(LOG_TAG, "Failed to delete segment: " + segment.getPath());
            }
        }
    }

    private List<File> getAudioSegments() {
        if (DEBUG) {
            Log.d(LOG_TAG, "getAudioSegments");
        }

        synchronized (mAudioSegments) {
            return new ArrayList<>(mAudioSegments);
        }
    }

    private void cleanSegments() {
        if (DEBUG) {
            Log.d(LOG_TAG, "cleanSegments");
        }

        List<File> toDelete;

        synchronized (mAudioSegments) {
            toDelete = new ArrayList<>(mAudioSegments);
            mAudioSegments.clear();
        }

        for (File segment : toDelete) {
            if (segment.exists() && !segment.delete()) {
                if (DEBUG) {
                    Log.d(LOG_TAG, "Failed to delete segment: " + segment.getPath());
                }
            }
        }
    }

    //
    // Error handling
    //

    private synchronized void onMediaRecorderError(MediaRecorder mr, int what, int extra) {
        if (DEBUG) {
            Log.d(LOG_TAG, "onMediaRecorderError, what=" + what + " extra=" + extra);
        }

        if (mReleased || mr != mRecorder) {
            // Error delivered for a recorder we already stopped or released: the failure was already handled.
            return;
        }

        handleError(ErrorCode.MEDIA_RECORDER_ERROR, new Exception("MediaRecorder error: " + what + ", " + extra),
                new AssertPoint.Values().putMarker(what).putMarker(extra));

        release();
    }

    private void handleError(@NonNull ErrorCode errorCode, @Nullable Exception exception) {
        handleError(errorCode, exception, new AssertPoint.Values());
    }

    /**
     * Report the error to the listener with the original exception (its class name and stack trace are
     * what the assertion serializer sends: a wrapper exception would hide them) and the segment state
     * as assertion values, since strings are never sent with assertions.
     */
    private void handleError(@NonNull ErrorCode errorCode, @Nullable Exception exception, @NonNull AssertPoint.Values values) {
        Log.e(LOG_TAG, "Recording error: " + errorCode + " " + buildSegmentInfo(), exception);

        values.put(errorCode);
        if (exception != null) {
            values.put(exception.getClass());
        }

        List<File> segments = getAudioSegments();
        values.putLength(segments.size());
        if (!segments.isEmpty()) {
            File lastSegment = segments.get(segments.size() - 1);
            values.putLength(lastSegment.exists() ? lastSegment.length() : -1);
        }

        mMainThreadHandler.post(() -> mListener.onRecordingError(errorCode, values, exception));
    }

    /**
     * Report a MediaRecorder.start() failure after a successful prepare().
     * <p>
     * The native status is lost: IllegalStateException means INVALID_OPERATION, which the audio policy returns
     * when another capture holds the microphone or a phone call is in progress (Android 9 and lower, input
     * profile limit on Android 10+); a plain RuntimeException is any other error (no input device, encoder
     * setup, PERMISSION_DENIED...).  The refusal is reported as MICROPHONE_BUSY when the audio state explains
     * it: a phone call (the modem capture is not listed in the active recordings) or an active recording
     * (another app or our own call).  A VoIP mode without active recording does not explain it.
     * <p>
     * The values contain the audio state, in this order:
     * - marker: the AudioManager mode (2 = IN_CALL, 3 = IN_COMMUNICATION for a VoIP call, including ours),
     *   -1 if unknown,
     * - marker: the process importance (100 = FOREGROUND, 200 = VISIBLE, higher = background),
     * - length: the number of active recordings (API 24+, -1 if unknown),
     * - marker: the input devices (see getInputDevicesMask()), -1 if unknown.
     */
    private void handleStartError(@NonNull Exception exception) {
        if (DEBUG) {
            Log.d(LOG_TAG, "handleStartError: exception=" + exception);
        }

        AssertPoint.Values values = new AssertPoint.Values();
        AudioManager audioManager = (AudioManager) mContext.getSystemService(Context.AUDIO_SERVICE);

        int mode = -1;
        int activeRecordings = -1;
        int inputDevices = -1;
        try {
            if (audioManager != null) {
                mode = audioManager.getMode();
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    activeRecordings = audioManager.getActiveRecordingConfigurations().size();
                }
                inputDevices = getInputDevicesMask(audioManager);
            }
        } catch (Exception audioStateException) {
            Log.e(LOG_TAG, "cannot get audio state", audioStateException);
        }

        ActivityManager.RunningAppProcessInfo processInfo = new ActivityManager.RunningAppProcessInfo();
        ActivityManager.getMyMemoryState(processInfo);

        values.putMarker(mode)
                .putMarker(processInfo.importance)
                .putLength(activeRecordings)
                .putMarker(inputDevices);

        boolean microphoneBusy = exception instanceof IllegalStateException
                && (mode == AudioManager.MODE_IN_CALL || activeRecordings > 0);

        handleError(microphoneBusy ? ErrorCode.MICROPHONE_BUSY : ErrorCode.MEDIA_RECORDER_START_ERROR,
                exception, values);
    }

    /**
     * Bitmask of the connected input devices: 1 = built-in mic, 2 = wired headset, 4 = Bluetooth SCO,
     * 8 = USB, 16 = other.  0 means no input device at all.
     */
    private int getInputDevicesMask(@NonNull AudioManager audioManager) {
        if (DEBUG) {
            Log.d(LOG_TAG, "getInputDevicesMask");
        }

        int mask = 0;
        for (AudioDeviceInfo device : audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            switch (device.getType()) {
                case AudioDeviceInfo.TYPE_BUILTIN_MIC:
                    mask |= 1;
                    break;

                case AudioDeviceInfo.TYPE_WIRED_HEADSET:
                    mask |= 2;
                    break;

                case AudioDeviceInfo.TYPE_BLUETOOTH_SCO:
                    mask |= 4;
                    break;

                case AudioDeviceInfo.TYPE_USB_DEVICE:
                case AudioDeviceInfo.TYPE_USB_ACCESSORY:
                case 22: // AudioDeviceInfo.TYPE_USB_HEADSET (API 26)
                    mask |= 8;
                    break;

                default:
                    mask |= 16;
                    break;
            }
        }
        return mask;
    }

    @NonNull
    private String buildSegmentInfo() {
        if (DEBUG) {
            Log.d(LOG_TAG, "buildSegmentInfo");
        }

        List<File> segments = getAudioSegments();

        if (segments.isEmpty()) {
            return "Segment info: no segment";
        }

        try {
            StringBuilder messageBuilder = new StringBuilder("Segments info: [");

            for (int i = 0; i < segments.size(); i++) {
                File segment = segments.get(i);
                messageBuilder.append(i).append(": exists=").append(segment.exists())
                        .append(" length=").append(segment.length())
                        .append(", ");
            }
            messageBuilder.delete(messageBuilder.length() - 2, messageBuilder.length());
            messageBuilder.append("]");
            return messageBuilder.toString();
        } catch (Exception e) {
            return "Could not get segments info: " + e.getMessage();
        }
    }
}
